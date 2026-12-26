package ai.qiaomu.sip;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.os.Bundle;
import android.text.Html;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.xml.parsers.DocumentBuilderFactory;
import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Sip Android client powered by the shared Rust `sip-core` engine (`SipStore`),
 * supporting subscriptions, books, highlights, offline dictionary + FSRS-5, learning analytics,
 * background MediaSession audio service, WorkManager periodic sync, Keystore WebDAV sync,
 * and 5 desktop themes / 4 UI languages.
 */
public final class MainActivity extends Activity {
    private static final int REQ_PICK_BOOK = 42;
    private static final int REQ_IMPORT_OPML = 43;
    private static final int REQ_PICK_MEDIA = 44;
    private static final int REQ_EXPORT_OPML = 45;
    private static final int REQ_EXPORT_HIGHLIGHTS_MD = 46;
    private static final int REQ_EXPORT_VOCAB_CSV = 47;
    private static final int REQ_EXPORT_CLIP_MD = 48;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SQLiteDatabase db;
    private LinearLayout content;
    private VideoView activePlayer;
    private BookReader activeReader;
    private SipAppearance.Palette palette;
    private String section = "阅读";
    private boolean detailOpen;
    private int bookRequest;
    private long articleOpenedAtMs;
    private String pendingMarkdownExport = "";

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        db = new SQLiteOpenHelper(this, "sip-mobile.db", null, 5) {
            @Override public void onCreate(SQLiteDatabase d) {
                d.execSQL("CREATE TABLE feeds(url TEXT PRIMARY KEY, title TEXT NOT NULL, group_name TEXT DEFAULT '', site_url TEXT DEFAULT '')");
                d.execSQL("CREATE TABLE entries(url TEXT PRIMARY KEY, feed TEXT, title TEXT, body TEXT, saved INTEGER DEFAULT 0, read INTEGER DEFAULT 0, article_id TEXT DEFAULT '', summary TEXT DEFAULT '', audio_url TEXT DEFAULT '', image TEXT DEFAULT '', published_ts INTEGER DEFAULT 0)");
                d.execSQL("CREATE TABLE books(uri TEXT PRIMARY KEY, title TEXT NOT NULL)");
                d.execSQL("CREATE TABLE vocabulary(word TEXT PRIMARY KEY, context TEXT, created INTEGER NOT NULL, due INTEGER DEFAULT 0, interval_days INTEGER DEFAULT 0)");
                d.execSQL("CREATE TABLE media(url TEXT PRIMARY KEY, title TEXT, feed TEXT)");
            }
            @Override public void onUpgrade(SQLiteDatabase d, int oldVersion, int newVersion) {
                if (oldVersion < 2) d.execSQL("CREATE TABLE vocabulary(word TEXT PRIMARY KEY, context TEXT, created INTEGER NOT NULL)");
                if (oldVersion < 3) d.execSQL("CREATE TABLE media(url TEXT PRIMARY KEY, title TEXT, feed TEXT)");
                if (oldVersion < 4) {
                    d.execSQL("ALTER TABLE vocabulary ADD COLUMN due INTEGER DEFAULT 0");
                    d.execSQL("ALTER TABLE vocabulary ADD COLUMN interval_days INTEGER DEFAULT 0");
                }
                if (oldVersion < 5) {
                    d.execSQL("ALTER TABLE feeds ADD COLUMN group_name TEXT DEFAULT ''");
                    d.execSQL("ALTER TABLE feeds ADD COLUMN site_url TEXT DEFAULT ''");
                    d.execSQL("ALTER TABLE entries ADD COLUMN article_id TEXT DEFAULT ''");
                    d.execSQL("ALTER TABLE entries ADD COLUMN summary TEXT DEFAULT ''");
                    d.execSQL("ALTER TABLE entries ADD COLUMN audio_url TEXT DEFAULT ''");
                    d.execSQL("ALTER TABLE entries ADD COLUMN image TEXT DEFAULT ''");
                    d.execSQL("ALTER TABLE entries ADD COLUMN published_ts INTEGER DEFAULT 0");
                }
            }
        }.getWritableDatabase();

        String coreDbPath = new java.io.File(getFilesDir(), "sip-core.db").getAbsolutePath();
        if (SipCoreBridge.initStore(coreDbPath)) {
            migrateLegacyVocabulary();
            io.execute(() -> {
                migrateLegacyContent();
                runOnUiThread(() -> {
                    if (!detailOpen && (section.equals("阅读") || section.equals("收藏") || section.equals("书库"))) {
                        show(section);
                    }
                });
            });
        }
        if (getPreferences(MODE_PRIVATE).getBoolean("bg_sync_enabled", true)) {
            try { SipSyncWorker.schedulePeriodic(this, true); } catch (Exception ignored) {}
        }
        show("阅读");
        receiveShare(getIntent());
    }

    private String prefThemeId() {
        return getPreferences(MODE_PRIVATE).getString("theme_id", "frost-amber");
    }

    private String prefColorMode() {
        return getPreferences(MODE_PRIVATE).getString("color_mode", "system");
    }

    private String prefUiLanguage() {
        return getPreferences(MODE_PRIVATE).getString("ui_language", "system");
    }

    private void refreshPalette() {
        palette = SipAppearance.resolvePalette(this, prefThemeId(), prefColorMode());
    }

    private void migrateLegacyVocabulary() {
        if (getPreferences(MODE_PRIVATE).getBoolean("vocab_migrated_v1", false)) return;
        try (Cursor c = db.rawQuery("SELECT word,context,created FROM vocabulary", null)) {
            while (c.moveToNext()) {
                String word = c.getString(0);
                String ctx = c.getString(1);
                long created = c.getLong(2);
                SipCoreBridge.upsertWord(word, ctx == null ? "" : ctx, "", created);
            }
            getPreferences(MODE_PRIVATE).edit().putBoolean("vocab_migrated_v1", true).apply();
        } catch (Exception ignored) {
        }
    }

    private void migrateLegacyContent() {
        if (getPreferences(MODE_PRIVATE).getBoolean("content_migrated_v2", false)) return;
        try {
            JSONArray feeds = new JSONArray();
            try (Cursor c = db.rawQuery("SELECT url,title,group_name,site_url FROM feeds", null)) {
                while (c.moveToNext()) {
                    String url = c.getString(0);
                    JSONObject feed = new JSONObject();
                    feed.put("id", "feed:" + sha256Short(url.trim().toLowerCase(Locale.ROOT)));
                    feed.put("url", url);
                    feed.put("title", c.getString(1));
                    feed.put("groupName", c.getString(2) == null ? "" : c.getString(2));
                    feed.put("siteUrl", c.getString(3));
                    feeds.put(feed);
                }
            }
            JSONArray articles = new JSONArray();
            try (Cursor c = db.rawQuery("SELECT url,feed,title,body,saved,read,article_id,summary,audio_url,image,published_ts FROM entries", null)) {
                while (c.moveToNext()) {
                    String url = c.getString(0), source = c.getString(1);
                    boolean clip = source == null || source.equals("分享剪藏");
                    JSONObject article = new JSONObject();
                    String id = c.getString(6);
                    if (id == null || id.isEmpty()) id = "legacy:" + sha256Short(url);
                    article.put("id", id);
                    article.put("sourceId", clip ? "legacy:clips" : "feed:" + sha256Short(source.trim().toLowerCase(Locale.ROOT)));
                    article.put("sourceName", clip ? "分享剪藏" : source);
                    article.put("origin", "personal");
                    article.put("title", c.getString(2));
                    article.put("summary", c.getString(7) == null ? "" : c.getString(7));
                    article.put("link", url);
                    article.put("contentHtml", c.getString(3));
                    article.put("audioUrl", c.getString(8));
                    article.put("image", c.getString(9));
                    article.put("publishedTs", c.getLong(10));
                    article.put("isRead", c.getInt(5) != 0);
                    article.put("isBookmarked", c.getInt(4) != 0);
                    articles.put(article);
                }
            }
            JSONArray books = new JSONArray();
            try (Cursor c = db.rawQuery("SELECT uri,title FROM books", null)) {
                while (c.moveToNext()) {
                    String uri = c.getString(0), title = c.getString(1);
                    String fmt = detectBookFormat(title);
                    JSONObject b = new JSONObject();
                    b.put("id", "book:" + sha256Short(uri));
                    b.put("filePath", uri);
                    b.put("fileName", title);
                    b.put("format", fmt);
                    b.put("title", title);
                    b.put("status", "unread");
                    b.put("sourceTag", "saf");
                    books.put(b);
                }
            }
            JSONObject payload = new JSONObject();
            payload.put("feeds", feeds);
            payload.put("articles", articles);
            payload.put("books", books);
            SipCoreBridge.importLegacy(payload.toString(), System.currentTimeMillis());
            getPreferences(MODE_PRIVATE).edit()
                    .putBoolean("content_migrated_v1", true)
                    .putBoolean("content_migrated_v2", true)
                    .apply();
        } catch (Exception error) {
            android.util.Log.w("Sip", "旧数据迁移待重试", error);
        }
    }

    private static String detectBookFormat(String name) {
        if (name == null) return "txt";
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".epub")) return "epub";
        if (lower.endsWith(".pdf")) return "pdf";
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) return "md";
        return "txt";
    }

    private static String sha256Short(String value) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (int i = 0; i < 8; i++) hex.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xff));
        return hex.toString();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        receiveShare(intent);
    }

    private void receiveShare(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction()) ||
                !"text/plain".equals(intent.getType())) return;
        String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (shared == null || shared.trim().isEmpty()) return;
        shared = shared.trim();
        if (shared.length() > 100_000) shared = shared.substring(0, 100_000);
        java.util.regex.Matcher link = java.util.regex.Pattern.compile("https://[^\\s<>]+")
                .matcher(shared);
        String url = link.find() ? link.group().replaceAll("[.,;!?)]+$", "") : "";
        String title = intent.getStringExtra(Intent.EXTRA_SUBJECT);
        if (title == null || title.trim().isEmpty()) title = shared.split("\\R", 2)[0];
        if (title.length() > 160) title = title.substring(0, 160);
        intent.removeExtra(Intent.EXTRA_TEXT);

        if (SipCoreBridge.isStoreReady() && !url.isEmpty()) {
            String fallbackBody = shared;
            String fallbackTitle = title;
            toast("正在抽取网页正文并保存剪藏…");
            io.execute(() -> {
                try {
                    String html = downloadHttpsText(url, 4 * 1024 * 1024);
                    SipCoreBridge.ExtractedClip clip =
                            SipCoreBridge.extractAndSaveWebClip(url, html, System.currentTimeMillis());
                    pendingMarkdownExport = clip.obsidianMarkdown;
                    runOnUiThread(() -> {
                        show("收藏");
                        toast("已抽取正文（" + clip.engine + "）：" + clip.title);
                    });
                    return;
                } catch (Exception ignored) {
                }
                try {
                    SipCoreBridge.saveClip(url, fallbackTitle, fallbackBody, System.currentTimeMillis());
                    runOnUiThread(() -> {
                        show("收藏");
                        toast("已保存分享链接至收藏库");
                    });
                } catch (Exception ignored) {
                }
            });
            return;
        }
        if (SipCoreBridge.isStoreReady()) {
            try {
                SipCoreBridge.saveClip(url, title, shared, System.currentTimeMillis());
                show("收藏");
                toast("已保存到共享收藏库");
                return;
            } catch (Exception ignored) {
            }
        }
        String key = url.isEmpty() ? "clip:" + java.util.UUID.randomUUID() : url;
        android.content.ContentValues entry = new android.content.ContentValues();
        entry.put("url", key);
        entry.put("feed", "分享剪藏");
        entry.put("title", title);
        entry.put("body", shared);
        entry.put("saved", 1);
        db.insertWithOnConflict("entries", null, entry, SQLiteDatabase.CONFLICT_REPLACE);
        show("收藏");
        toast("已保存到本机收藏");
    }

    private static String downloadHttpsText(String url, int maxBytes) throws Exception {
        if (!url.startsWith("https://")) throw new IllegalArgumentException("仅支持 HTTPS 地址");
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Sip/0.1");
            try (InputStream in = conn.getInputStream()) {
                return readStreamUtf8(in, maxBytes);
            }
        } finally {
            conn.disconnect();
        }
    }

    private TextView text(String value, int size) {
        return styledText(value, size, palette.ink);
    }

    private TextView styledText(String value, int size, int color) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setPadding(20, 16, 20, 16);
        return v;
    }

    private void row(String title, String detail, Runnable tap) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(palette.paper);
        box.setPadding(20, 16, 20, 16);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(16.5f);
        t.setTextColor(palette.ink);
        box.addView(t);

        if (detail != null && !detail.isEmpty()) {
            TextView d = new TextView(this);
            d.setText(detail);
            d.setTextSize(13.5f);
            d.setTextColor(palette.muted);
            d.setPadding(0, 4, 0, 0);
            box.addView(d);
        }
        box.setOnClickListener(w -> tap.run());
        content.addView(box);

        View line = new View(this);
        line.setBackgroundColor(palette.border);
        content.addView(line, new LinearLayout.LayoutParams(-1, 1));
    }

    private void sectionHeader(String label) {
        TextView h = styledText(label, 13, palette.accentText);
        h.setBackgroundColor(palette.list);
        h.setPadding(20, 12, 20, 12);
        content.addView(h);
    }

    private void show(String name) {
        refreshPalette();
        bookRequest++;
        detailOpen = false;
        if (activePlayer != null) { activePlayer.stopPlayback(); activePlayer = null; }
        if (activeReader != null) { activeReader.close(); activeReader = null; }
        section = name;

        String locale = SipAppearance.resolveLocale(prefUiLanguage());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(palette.paper);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(palette.list);
        TextView heading = styledText(SipAppearance.appTitle(locale) + " · " + SipAppearance.navLabel(name, locale), 21, palette.ink);
        topBar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));

        if (!SipPlaybackService.getCurrentTitle().isEmpty()) {
            Button miniAudio = new Button(this);
            miniAudio.setText(SipPlaybackService.isPlaying() ? "⏸ 后台播放中" : "▶ 已暂停");
            miniAudio.setTextSize(11);
            miniAudio.setOnClickListener(v -> show("音视频"));
            topBar.addView(miniAudio);
        }
        root.addView(topBar);

        View topDivider = new View(this);
        topDivider.setBackgroundColor(palette.border);
        root.addView(topDivider, new LinearLayout.LayoutParams(-1, 1));

        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        View navDivider = new View(this);
        navDivider.setBackgroundColor(palette.border);
        root.addView(navDivider, new LinearLayout.LayoutParams(-1, 1));

        LinearLayout nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER);
        nav.setBackgroundColor(palette.list);
        for (String tab : new String[]{"阅读", "书库", "音视频", "生词", "金句", "设置"}) {
            Button button = new Button(this);
            button.setText(SipAppearance.navLabel(tab, locale));
            button.setTextSize(11.5f);
            button.setTextColor(tab.equals(name) ? palette.accentText : palette.ink);
            button.setOnClickListener(v -> show(tab));
            nav.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        }
        root.addView(nav);
        setContentView(root);

        switch (name) {
            case "阅读": renderFeeds(); break;
            case "书库": renderBooks(); break;
            case "音视频": renderMedia(); break;
            case "生词": renderVocabulary(); break;
            case "金句": renderHighlights(); break;
            case "收藏": renderBookmarks(); break;
            case "搜索": search(); break;
            case "统计": renderStats("month"); break;
            case "设置": renderMoreAndSettings(); break;
            default: renderFeeds();
        }
    }

    // ── 1. Subscriptions, Web Clipper & Articles ─────────────────────────────

    private void renderFeeds() {
        row("＋ 添加 RSS / Atom 订阅", "输入 HTTPS 订阅源地址", this::promptFeed);
        row("✂ 网页正文抽取与剪藏", "输入任意 HTTPS 文章网址，Rust Readability 提取干净正文并支持导出 Markdown", this::promptWebClipUrl);
        row("★ 收藏夹与全文搜索", "查看收藏剪藏 · FTS5 中文短词搜索", () -> new AlertDialog.Builder(this)
                .setTitle("收藏与搜索")
                .setItems(new String[]{"打开收藏与剪藏库", "全文搜索本机文章", "导入 OPML 订阅列表", "导出分组 OPML (SAF)"}, (d, w) -> {
                    if (w == 0) show("收藏");
                    else if (w == 1) show("搜索");
                    else if (w == 2) {
                        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        pick.setType("*/*");
                        pick.addCategory(Intent.CATEGORY_OPENABLE);
                        startActivityForResult(pick, REQ_IMPORT_OPML);
                    } else {
                        Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                        save.addCategory(Intent.CATEGORY_OPENABLE);
                        save.setType("text/xml");
                        save.putExtra(Intent.EXTRA_TITLE, "sip-subscriptions.opml");
                        startActivityForResult(save, REQ_EXPORT_OPML);
                    }
                }).show());
        row("↻ 更新全部订阅", "并发拉取已订阅源的新文章与播客音频", () -> {
            if (SipCoreBridge.isStoreReady()) {
                try {
                    for (SipCoreBridge.FeedItem f : SipCoreBridge.listFeeds()) fetch(f.url);
                    return;
                } catch (Exception ignored) {}
            }
            try (Cursor c = db.rawQuery("SELECT url FROM feeds", null)) {
                while (c.moveToNext()) fetch(c.getString(0));
            }
        });

        if (SipCoreBridge.isStoreReady()) {
            try {
                List<SipCoreBridge.FeedItem> feeds = SipCoreBridge.listFeeds();
                if (!feeds.isEmpty()) {
                    sectionHeader("订阅源 (" + feeds.size() + ")");
                    for (SipCoreBridge.FeedItem f : feeds) {
                        String prefix = (f.groupName == null || f.groupName.isEmpty()) ? "" : f.groupName + " · ";
                        String detail = prefix + "未读 " + f.unreadCount + " / 共 " + f.articleCount;
                        row(f.title, detail, () -> renderCoreFeed(f));
                    }
                }
                sectionHeader("最新文章流");
                renderCoreArticles(SipCoreBridge.listArticles("", false, 200));
                return;
            } catch (Exception error) {
                toast("读取共享订阅失败：" + error.getMessage());
            }
        }
        renderEntries("1=1", new String[0]);
    }

    private void promptWebClipUrl() {
        EditText input = new EditText(this);
        input.setHint("https://example.com/article");
        new AlertDialog.Builder(this)
                .setTitle("网页正文抽取 (Readability)")
                .setView(input)
                .setPositiveButton("抽取并保存", (d, w) -> {
                    String url = input.getText().toString().trim();
                    if (!url.startsWith("https://")) {
                        toast("请输入以 https:// 开头的网页链接");
                        return;
                    }
                    toast("正在下载并提取正文…");
                    io.execute(() -> {
                        try {
                            String html = downloadHttpsText(url, 4 * 1024 * 1024);
                            SipCoreBridge.ExtractedClip clip =
                                    SipCoreBridge.extractAndSaveWebClip(url, html, System.currentTimeMillis());
                            pendingMarkdownExport = clip.obsidianMarkdown;
                            runOnUiThread(() -> new AlertDialog.Builder(this)
                                    .setTitle("抽取成功 · " + clip.engine)
                                    .setMessage(clip.title + "\n\n已存入收藏夹，是否同时通过 SAF 导出为 Obsidian Markdown 归档文件？")
                                    .setPositiveButton("导出 .md", (d2, w2) -> {
                                        Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                                        save.addCategory(Intent.CATEGORY_OPENABLE);
                                        save.setType("text/markdown");
                                        String safeName = clip.title.replaceAll("[\\\\/:*?\"<>|]", "_");
                                        if (safeName.length() > 60) safeName = safeName.substring(0, 60);
                                        save.putExtra(Intent.EXTRA_TITLE, safeName + ".md");
                                        startActivityForResult(save, REQ_EXPORT_CLIP_MD);
                                    })
                                    .setNegativeButton("前往收藏夹", (d2, w2) -> show("收藏"))
                                    .show());
                        } catch (Exception e) {
                            runOnUiThread(() -> toast("抽取失败：" + e.getMessage()));
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void renderBookmarks() {
        detailOpen = true;
        row("← 返回阅读首页", "", () -> show("阅读"));
        sectionHeader("收藏与网页剪藏");
        if (SipCoreBridge.isStoreReady()) {
            try {
                renderCoreArticles(SipCoreBridge.listArticles("", true, 200));
                return;
            } catch (Exception e) {
                toast("读取收藏失败：" + e.getMessage());
            }
        }
        renderEntries("saved=1", new String[0]);
    }

    private void promptFeed() {
        EditText input = new EditText(this);
        input.setHint("https://example.org/feed.xml");
        new AlertDialog.Builder(this).setTitle("添加订阅").setView(input)
                .setPositiveButton("添加", (d, w) -> {
                    String url = input.getText().toString().trim();
                    if (!url.startsWith("https://")) { toast("仅支持 HTTPS 订阅地址"); return; }
                    fetch(url);
                }).setNegativeButton("取消", null).show();
    }

    private static String readStreamUtf8(InputStream stream, int maxBytes) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0, n;
        while (total < maxBytes && (n = stream.read(buf, 0, Math.min(buf.length, maxBytes - total))) > 0) {
            out.write(buf, 0, n);
            total += n;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private void fetch(String address) {
        io.execute(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("User-Agent", "SipAndroid/0.1");
                try (InputStream stream = conn.getInputStream()) {
                    if (SipCoreBridge.isStoreReady()) {
                        String rawXml = readStreamUtf8(stream, 8 * 1024 * 1024);
                        SipCoreBridge.SyncResult synced = SipCoreBridge.upsertFeedAndArticles(
                                address, address, "", rawXml, System.currentTimeMillis());
                        for (SipCoreBridge.ParsedArticle item : synced.audioItems) {
                            if (item.audioUrl.startsWith("https://")) {
                                android.content.ContentValues media = new android.content.ContentValues();
                                media.put("url", item.audioUrl);
                                media.put("feed", synced.title);
                                media.put("title", item.title);
                                db.insertWithOnConflict("media", null, media, SQLiteDatabase.CONFLICT_IGNORE);
                            }
                        }
                    } else {
                        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
                        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                        Document xml = factory.newDocumentBuilder().parse(stream);
                        Element root = xml.getDocumentElement();
                        Element channel = first(root, "channel");
                        String title = channel == null ? value(root, "title") : value(channel, "title");
                        if (title.isEmpty()) title = address;
                        android.content.ContentValues feed = new android.content.ContentValues();
                        feed.put("url", address);
                        feed.put("title", title);
                        db.insertWithOnConflict("feeds", null, feed, SQLiteDatabase.CONFLICT_REPLACE);
                    }
                } finally {
                    conn.disconnect();
                }
                runOnUiThread(() -> {
                    toast("更新完成");
                    if (!detailOpen && section.equals("阅读")) show("阅读");
                });
            } catch (Exception error) {
                runOnUiThread(() -> toast("订阅失败：" + error.getMessage()));
            }
        });
    }

    private static Element first(Element parent, String name) {
        NodeList nodes = parent.getElementsByTagName(name);
        return nodes.getLength() == 0 ? null : (Element) nodes.item(0);
    }

    private static String value(Element parent, String name) {
        Element child = first(parent, name);
        return child == null ? "" : child.getTextContent().trim();
    }

    private void renderCoreFeed(SipCoreBridge.FeedItem feed) {
        detailOpen = true;
        content.removeAllViews();
        row("← " + feed.title, "返回全部订阅", () -> show("阅读"));
        try {
            renderCoreArticles(SipCoreBridge.listArticles(feed.id, false, 200));
        } catch (Exception error) {
            toast("读取文章失败：" + error.getMessage());
        }
        row("移除订阅", "已有文章保留在本机并记录同步墓碑", () -> new AlertDialog.Builder(this)
                .setMessage("移除 “" + feed.title + "”？")
                .setPositiveButton("移除", (d, w) -> {
                    try { SipCoreBridge.removeFeed(feed.id); }
                    catch (Exception error) { toast("移除失败：" + error.getMessage()); }
                    show("阅读");
                }).setNegativeButton("取消", null).show());
    }

    private void renderCoreArticles(List<SipCoreBridge.ParsedArticle> items) {
        for (SipCoreBridge.ParsedArticle item : items) {
            String prefix = item.isRead ? "" : "● ";
            StringBuilder detail = new StringBuilder();
            if (item.isBookmarked) detail.append("★ 已收藏");
            if (item.highlightCount > 0) {
                if (detail.length() > 0) detail.append(" · ");
                detail.append("✎ ").append(item.highlightCount).append(" 条金句");
            }
            if (!item.sourceName.isEmpty()) {
                if (detail.length() > 0) detail.append(" · ");
                detail.append(item.sourceName);
            }
            row(prefix + item.title, detail.toString(), () -> openCoreArticle(item));
        }
    }

    private void openCoreArticle(SipCoreBridge.ParsedArticle item) {
        detailOpen = true;
        articleOpenedAtMs = System.currentTimeMillis();
        try { SipCoreBridge.markRead(item.id, articleOpenedAtMs); } catch (Exception ignored) {}
        content.removeAllViews();
        row("← 返回 " + section, "", () -> {
            recordArticleReadingTime(item);
            show(section);
        });
        content.addView(text(item.title, 23));
        if (!item.sourceName.isEmpty()) {
            content.addView(styledText(item.sourceName, 13, palette.muted));
        }
        if (!item.audioUrl.isEmpty() && item.audioUrl.startsWith("https://")) {
            row("🎧 后台收听本期播客音频", "通过前台 MediaSession 持续播放，锁屏与切页不中断", () -> {
                SipPlaybackService.startPlay(this, Uri.parse(item.audioUrl), item.title, item.sourceName);
                toast("已开启后台收听：" + item.title);
            });
        }
        String htmlOrSummary = !item.contentHtml.isEmpty() ? item.contentHtml : item.summary;
        String plain = Html.fromHtml(htmlOrSummary, Html.FROM_HTML_MODE_COMPACT).toString();
        TextView bodyView = text(plain, 17);
        bodyView.setTextIsSelectable(true);
        content.addView(bodyView);

        sectionHeader("精读与知识动作");
        row("📖 离线词典查词 / 加入 FSRS-5 生词本", "内置桌面同款离线英汉 SQLite 词典（支持词形还原、音标与考纲标签）", () -> promptWord(plain));
        row("✎ 摘录金句与批注", "保存到跨模态金句库并支持 WebDAV 同步与 Markdown 导出", () -> promptArticleHighlight(item, plain));
        row(item.isBookmarked ? "★ 取消收藏" : "☆ 加入收藏", "", () -> {
            try {
                boolean next = !item.isBookmarked;
                SipCoreBridge.setBookmark(item.id, next, System.currentTimeMillis());
                openCoreArticle(new SipCoreBridge.ParsedArticle(
                        item.id, item.sourceId, item.sourceName, item.title, item.summary,
                        item.link, item.image, item.audioUrl, item.publishedTs,
                        item.contentHtml, true, next, item.highlightCount));
            } catch (Exception error) { toast("收藏失败：" + error.getMessage()); }
        });
        if (item.link.startsWith("https://")) {
            row("在浏览器打开原文", item.link, () -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(item.link))));
        }
    }

    private void recordArticleReadingTime(SipCoreBridge.ParsedArticle item) {
        if (articleOpenedAtMs <= 0) return;
        double secs = Math.max(0.0, Math.min(600.0, (System.currentTimeMillis() - articleOpenedAtMs) / 1000.0));
        articleOpenedAtMs = 0;
        if (secs >= 2.0) {
            SipCoreBridge.recordHeartbeat("article", item.id, item.sourceId, item.sourceName, item.title, secs, System.currentTimeMillis());
        }
    }

    private void promptArticleHighlight(SipCoreBridge.ParsedArticle item, String bodyText) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(24, 16, 24, 16);
        EditText quoteInput = new EditText(this);
        quoteInput.setHint("摘录原文句子");
        if (bodyText != null && !bodyText.isEmpty()) {
            quoteInput.setText(bodyText.substring(0, Math.min(bodyText.length(), 140)).trim());
        }
        EditText noteInput = new EditText(this);
        noteInput.setHint("批注或思考（可选）");
        form.addView(quoteInput);
        form.addView(noteInput);

        new AlertDialog.Builder(this)
                .setTitle("摘录金句")
                .setView(form)
                .setPositiveButton("保存", (d, w) -> {
                    try {
                        SipCoreBridge.addHighlight(
                                "article",
                                item.id,
                                item.title,
                                item.link,
                                quoteInput.getText().toString(),
                                noteInput.getText().toString(),
                                "amber",
                                "",
                                System.currentTimeMillis());
                        toast("已保存至金句笔记库");
                    } catch (Exception e) {
                        toast("保存失败：" + e.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void renderEntries(String where, String[] args) {
        try (Cursor c = db.rawQuery("SELECT url,title,body,saved,read FROM entries WHERE " + where + " ORDER BY rowid DESC LIMIT 200", args)) {
            while (c.moveToNext()) {
                String url = c.getString(0), title = c.getString(1), body = c.getString(2);
                boolean saved = c.getInt(3) != 0, read = c.getInt(4) != 0;
                row((read ? "" : "● ") + title, saved ? "★ 已收藏" : "", () -> article(url, title, body, saved));
            }
        }
    }

    private void article(String url, String title, String body, boolean saved) {
        detailOpen = true;
        db.execSQL("UPDATE entries SET read=1 WHERE url=?", new Object[]{url});
        content.removeAllViews();
        row("← 返回 " + section, "", () -> show(section));
        content.addView(text(title, 23));
        content.addView(text(body, 17));
        row("摘录生词", "选择英文词，保存到生词本", () -> promptWord(body));
    }

    // ── 2. Bookshelf (Shared SipStore Books + SAF Reader) ────────────────────

    private void renderBooks() {
        row("＋ 导入本地书籍", "TXT / EPUB / PDF；SAF 持久授权并同步到共享书架模型", () -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.setType("*/*");
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(pick, REQ_PICK_BOOK);
        });
        if (SipCoreBridge.isStoreReady()) {
            try {
                List<SipCoreBridge.BookEntry> books = SipCoreBridge.listBooks();
                sectionHeader("我的书架 (" + books.size() + ")");
                for (SipCoreBridge.BookEntry b : books) {
                    int pct = (int) Math.round(b.progressFraction * 100.0);
                    long mins = b.readingSeconds / 60L;
                    String detail = b.format.toUpperCase(Locale.ROOT)
                            + " · 进度 " + pct + "%"
                            + (b.currentChapter.isEmpty() ? "" : " · " + b.currentChapter)
                            + (mins > 0 ? " · 已读 " + mins + " 分钟" : "")
                            + (b.highlightCount > 0 ? " · ✎ " + b.highlightCount : "");
                    row(b.title, detail, () -> openBook(b.id, b.uri, b.title));
                }
                return;
            } catch (Exception e) {
                toast("读取书架失败：" + e.getMessage());
            }
        }
        try (Cursor c = db.rawQuery("SELECT uri,title FROM books ORDER BY title", null)) {
            while (c.moveToNext()) {
                String uri = c.getString(0), title = c.getString(1);
                row(title, "本地书籍", () -> openBook("", uri, title));
            }
        }
    }

    private void openBook(String bookId, String location, String title) {
        detailOpen = true;
        String lower = title.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".pdf")) {
            try {
                activeReader = new BookReader(this, content, () -> show("书库"), palette, bookId, title);
                activeReader.openPdf(Uri.parse(location));
            } catch (Exception error) {
                toast("PDF 无法打开：" + error.getMessage());
            }
            return;
        }
        if (lower.endsWith(".epub")) {
            io.execute(() -> {
                try {
                    BookReader.Epub epub = BookReader.loadEpub(this, Uri.parse(location));
                    runOnUiThread(() -> {
                        if (!section.equals("书库")) return;
                        activeReader = new BookReader(this, content, () -> show("书库"), palette, bookId, title);
                        activeReader.openEpub(epub, location);
                    });
                } catch (Exception error) {
                    runOnUiThread(() -> toast("EPUB 无法打开：" + error.getMessage()));
                }
            });
            return;
        }
        long position = getPreferences(MODE_PRIVATE).getLong(location + "#txt-position", 0);
        openTextPage(bookId, location, title, position, System.currentTimeMillis());
    }

    private void openTextPage(String bookId, String location, String title, long offset, long startedMs) {
        detailOpen = true;
        int request = ++bookRequest;
        content.removeAllViews();
        content.addView(text("正在载入书籍…", 17));
        io.execute(() -> {
            try (InputStream input = getContentResolver().openInputStream(Uri.parse(location));
                 java.io.Reader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                         input, StandardCharsets.UTF_8))) {
                long remaining = offset;
                while (remaining > 0) {
                    long skipped = reader.skip(remaining);
                    if (skipped <= 0) throw new java.io.IOException("阅读位置超出文件末尾");
                    remaining -= skipped;
                }
                char[] buffer = new char[4000];
                int used = 0, count;
                while (used < buffer.length && (count = reader.read(buffer, used, buffer.length - used)) > 0)
                    used += count;
                boolean hasNext = reader.read() != -1;
                String page = new String(buffer, 0, used);
                int pageLength = used;
                runOnUiThread(() -> {
                    if (request != bookRequest || !section.equals("书库")) return;
                    getPreferences(MODE_PRIVATE).edit().putLong(location + "#txt-position", offset).apply();
                    long elapsedSecs = Math.max(0L, Math.min(300L, (System.currentTimeMillis() - startedMs) / 1000L));
                    long pageNo = (offset / 4000L) + 1L;
                    if (SipCoreBridge.isStoreReady() && !bookId.isEmpty()) {
                        try {
                            SipCoreBridge.updateBookProgress(
                                    bookId, hasNext ? 0.5 : 1.0, pageNo, 0L,
                                    "第 " + pageNo + " 页", elapsedSecs, System.currentTimeMillis());
                        } catch (Exception ignored) {}
                    }
                    long nextStart = System.currentTimeMillis();
                    content.removeAllViews();
                    row("← 书库", "", () -> show("书库"));
                    content.addView(text(title + " · 第 " + pageNo + " 页", 22));
                    TextView tv = text(page.isEmpty() ? "（空文件）" : page, 17);
                    tv.setTextIsSelectable(true);
                    content.addView(tv);
                    if (offset > 0) row("上一页", "", () -> openTextPage(bookId, location, title, Math.max(0, offset - 4000), nextStart));
                    if (hasNext) row("下一页", "", () -> openTextPage(bookId, location, title, offset + pageLength, nextStart));
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (request == bookRequest) toast("无法打开书籍：" + error.getMessage());
                });
            }
        });
    }

    // ── 3. Media & Foreground MediaSession Audio Playback ────────────────────

    private void renderMedia() {
        String activeTitle = SipPlaybackService.getCurrentTitle();
        if (!activeTitle.isEmpty()) {
            sectionHeader("前台媒体服务 · 正在后台运行");
            row((SipPlaybackService.isPlaying() ? "⏸ 正在播放：" : "▶ 已暂停：") + activeTitle,
                    "点击暂停/继续 · 锁屏通知栏与耳机按键均可控制",
                    () -> {
                        SipPlaybackService.toggle(this);
                        content.postDelayed(() -> { if (section.equals("音视频")) show("音视频"); }, 250);
                    });
            row("⏹ 停止后台播放服务", "关闭前台通知并释放音频焦点", () -> {
                SipPlaybackService.stop(this);
                content.postDelayed(() -> { if (section.equals("音视频")) show("音视频"); }, 250);
            });
        }
        sectionHeader("播客与本机媒体");
        row("＋ 添加播客 RSS", "从订阅源自动抽取音频单集", this::promptFeed);
        row("＋ 打开本机音频或视频", "音频走后台 MediaSession 持续播放；视频走页内播放器", () -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.setType("*/*");
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*"});
            startActivityForResult(pick, REQ_PICK_MEDIA);
        });
        try (Cursor c = db.rawQuery("SELECT url,title,feed FROM media ORDER BY rowid DESC LIMIT 200", null)) {
            while (c.moveToNext()) {
                String url = c.getString(0), title = c.getString(1), feed = c.getString(2);
                row("🎧 " + title, (feed == null || feed.isEmpty() ? "播客单集" : feed) + " · 后台收听", () -> {
                    SipPlaybackService.startPlay(this, Uri.parse(url), title, feed);
                    toast("已在后台服务开始播放");
                    content.postDelayed(() -> { if (section.equals("音视频")) show("音视频"); }, 350);
                });
            }
        }
    }

    private void playLocalMedia(Uri uri) {
        String mime = getContentResolver().getType(uri);
        String name = uri.getLastPathSegment();
        if (mime != null && mime.startsWith("audio/")) {
            SipPlaybackService.startPlay(this, uri, name == null ? "本机音频" : name, "本机音频");
            toast("已通过后台媒体服务播放本机音频");
            content.postDelayed(() -> { if (section.equals("音视频")) show("音视频"); }, 350);
            return;
        }
        detailOpen = true;
        if (activePlayer != null) activePlayer.stopPlayback();
        VideoView player = new VideoView(this);
        activePlayer = player;
        content.addView(player, 0, new LinearLayout.LayoutParams(-1, (int) (240 * getResources().getDisplayMetrics().density)));
        player.setVideoURI(uri);
        android.widget.MediaController controls = new android.widget.MediaController(this);
        controls.setAnchorView(player);
        player.setMediaController(controls);
        player.setOnPreparedListener(mp -> { mp.setScreenOnWhilePlaying(true); player.start(); controls.show(4000); });
        player.setOnErrorListener((mp, what, extra) -> { toast("无法播放此格式"); return true; });
    }

    // ── 4. Offline Dictionary & FSRS-5 Vocabulary ────────────────────────────

    private void renderVocabulary() {
        row("🔍 离线英汉词典查词 / 添加生词", "内置 ECDICT 离线词库（词形还原 + 音标 + 考纲标签）与 FSRS-5 记忆调度", () -> promptWord(""));
        row("📤 导出 Anki / CSV 词表", "通过 SAF 导出桌面兼容 UTF-8 CSV 供 Anki 导入", () -> {
            Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            save.addCategory(Intent.CATEGORY_OPENABLE);
            save.setType("text/csv");
            save.putExtra(Intent.EXTRA_TITLE, "sip-vocab.csv");
            startActivityForResult(save, REQ_EXPORT_VOCAB_CSV);
        });
        if (SipCoreBridge.isStoreReady()) {
            try {
                long now = System.currentTimeMillis();
                List<SipCoreBridge.VocabCard> words = SipCoreBridge.listWords();
                sectionHeader("生词本 (" + words.size() + ")");
                for (SipCoreBridge.VocabCard vc : words) {
                    String dueText = (vc.state == 0) ? "新词" : (vc.dueMs <= now ? "● 待复习" : "稍后复习");
                    String ipaPart = vc.ipa.isEmpty() ? "" : " /" + vc.ipa + "/";
                    String tagPart = vc.tag.isEmpty() ? "" : " [" + vc.tag + "]";
                    StringBuilder detail = new StringBuilder();
                    detail.append(dueText).append(" · ").append(vc.stateLabel())
                            .append(" · 间隔 ").append(vc.scheduledDays).append(" 天");
                    if (!vc.meaning.isEmpty()) detail.append("\n释义：").append(vc.meaning);
                    if (!vc.context.isEmpty()) detail.append("\n语境：").append(vc.context);

                    row(vc.word + ipaPart + tagPart, detail.toString(), () -> new AlertDialog.Builder(this)
                            .setTitle(vc.word + ipaPart)
                            .setMessage((vc.meaning.isEmpty() ? "（暂无释义）" : vc.meaning)
                                    + (vc.context.isEmpty() ? "" : "\n\n语境：" + vc.context)
                                    + "\n\n状态：" + vc.stateLabel() + " · 已复习 " + vc.reps + " 次")
                            .setItems(new String[]{"重来 (Again)", "困难 (Hard)", "良好 (Good)", "简单 (Easy)", "删除"}, (dialog, which) -> {
                                try {
                                    if (which <= 3) {
                                        SipCoreBridge.reviewWord(vc.word, which + 1, System.currentTimeMillis());
                                        show("生词");
                                    } else {
                                        SipCoreBridge.deleteWord(vc.word);
                                        show("生词");
                                    }
                                } catch (Exception error) { toast("操作失败：" + error.getMessage()); }
                            }).show());
                }
                return;
            } catch (Exception error) {
                toast("读取共享生词库失败：" + error.getMessage());
            }
        }
    }

    private void promptWord(String context) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(24, 16, 24, 16);

        EditText wordInput = new EditText(this);
        wordInput.setHint("输入英文单词（如 running / serendipity）");
        EditText meaningInput = new EditText(this);
        meaningInput.setHint("中文释义（留空则自动从离线词典填充）");
        TextView preview = new TextView(this);
        preview.setPadding(4, 12, 4, 4);
        preview.setTextColor(palette.accentText);

        Button lookupBtn = new Button(this);
        lookupBtn.setText("离线词典即时查词");
        lookupBtn.setOnClickListener(v -> {
            String raw = wordInput.getText().toString().trim();
            SipCoreBridge.DictResult hit = SipCoreBridge.lookupDict(raw);
            if (hit != null) {
                preview.setText(hit.lemma
                        + (hit.ipa.isEmpty() ? "" : "  /" + hit.ipa + "/")
                        + (hit.tagLabel.isEmpty() ? "" : "  [" + hit.tagLabel + "]")
                        + "\n" + hit.meaning);
                if (meaningInput.getText().toString().trim().isEmpty()) {
                    meaningInput.setText(hit.meaning);
                }
            } else {
                preview.setText("离线词库未命中该词，可手动输入释义保存");
            }
        });

        box.addView(wordInput);
        box.addView(lookupBtn);
        box.addView(preview);
        box.addView(meaningInput);

        new AlertDialog.Builder(this)
                .setTitle("离线查词与生词收藏")
                .setView(box)
                .setPositiveButton("加入生词本", (d, w) -> {
                    String word = wordInput.getText().toString().trim().toLowerCase(Locale.ROOT);
                    if (!word.matches("[a-z][a-z' -]{0,49}")) {
                        toast("请输入有效的英文单词");
                        return;
                    }
                    String snippet = context == null ? "" : context.substring(0, Math.min(context.length(), 240));
                    String customMeaning = meaningInput.getText().toString().trim();
                    if (SipCoreBridge.isStoreReady()) {
                        try {
                            SipCoreBridge.VocabCard saved = SipCoreBridge.upsertWord(
                                    word, snippet, customMeaning, System.currentTimeMillis());
                            toast("已加入生词本：" + saved.word + (saved.meaning.isEmpty() ? "" : " · " + saved.meaning));
                            if (section.equals("生词")) show("生词");
                        } catch (Exception error) {
                            toast("保存失败：" + error.getMessage());
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ── 5. Cross-Modal Highlights & Markdown Export ──────────────────────────

    private void renderHighlights() {
        row("＋ 手动记录金句想法", "随时记录阅读摘录与灵感笔记", () -> {
            LinearLayout form = new LinearLayout(this);
            form.setOrientation(LinearLayout.VERTICAL);
            form.setPadding(24, 16, 24, 16);
            EditText titleIn = new EditText(this);
            titleIn.setHint("来源标题（如书名或文章名）");
            EditText quoteIn = new EditText(this);
            quoteIn.setHint("金句原文");
            EditText noteIn = new EditText(this);
            noteIn.setHint("思考批注");
            form.addView(titleIn);
            form.addView(quoteIn);
            form.addView(noteIn);
            new AlertDialog.Builder(this).setTitle("新建金句笔记").setView(form)
                    .setPositiveButton("保存", (d, w) -> {
                        try {
                            SipCoreBridge.addHighlight("article", "manual",
                                    titleIn.getText().toString(), "",
                                    quoteIn.getText().toString(), noteIn.getText().toString(),
                                    "amber", "", System.currentTimeMillis());
                            show("金句");
                        } catch (Exception e) { toast(e.getMessage()); }
                    }).setNegativeButton("取消", null).show();
        });
        row("📤 导出全部金句为 Markdown", "通过 SAF 保存桌面同款格式 Markdown 笔记库", () -> {
            Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            save.addCategory(Intent.CATEGORY_OPENABLE);
            save.setType("text/markdown");
            save.putExtra(Intent.EXTRA_TITLE, "sip-highlights.md");
            startActivityForResult(save, REQ_EXPORT_HIGHLIGHTS_MD);
        });
        if (!SipCoreBridge.isStoreReady()) return;
        try {
            List<SipCoreBridge.HighlightEntry> list = SipCoreBridge.listHighlights("", "");
            sectionHeader("金句与批注 (" + list.size() + ")");
            for (SipCoreBridge.HighlightEntry h : list) {
                String title = h.quoteOrig.isEmpty() ? h.note : "“" + h.quoteOrig + "”";
                String detail = h.sourceTitle
                        + (h.timeLabel.isEmpty() ? "" : " · " + h.timeLabel)
                        + (!h.quoteOrig.isEmpty() && !h.note.isEmpty() ? "\n批注：" + h.note : "");
                row(title, detail, () -> new AlertDialog.Builder(this)
                        .setTitle(h.sourceTitle)
                        .setMessage(h.quoteOrig + (h.note.isEmpty() ? "" : "\n\n批注：" + h.note))
                        .setPositiveButton("删除", (d, w) -> {
                            try {
                                SipCoreBridge.deleteHighlight(h.id, System.currentTimeMillis());
                                show("金句");
                            } catch (Exception e) { toast(e.getMessage()); }
                        })
                        .setNegativeButton("关闭", null)
                        .show());
            }
        } catch (Exception e) {
            toast("读取金句失败：" + e.getMessage());
        }
    }

    // ── 6. Learning Analytics, WebDAV Keystore Sync, 5 Themes & 4 Languages ──

    private void renderMoreAndSettings() {
        SipAppearance.ThemePreset curTheme = SipAppearance.findTheme(prefThemeId());
        String curMode = prefColorMode();
        String curLang = prefUiLanguage();
        String webdavUrl = SipCredentialStore.getWebDavUrl(this);
        boolean bgSync = getPreferences(MODE_PRIVATE).getBoolean("bg_sync_enabled", true);

        sectionHeader("知识空间与学习统计");
        row("📊 学习统计总览", "跨模态时长（文章/书籍/播客/生词）、连续学习天数与掌握度", () -> renderStats("month"));
        row("★ 收藏与剪藏夹", "查看所有已收藏文章与网页剪藏", () -> show("收藏"));
        row("🔍 全文搜索", "桌面同款 FTS5 trigram + 中文短词搜索", () -> show("搜索"));

        sectionHeader("多设备 WebDAV 同步（Keystore 硬件加密凭据）");
        row("☁ 配置 WebDAV 云同步",
                webdavUrl.isEmpty() ? "支持坚果云 / Nextcloud 等 HTTPS WebDAV，密码由 Android Keystore AES-256-GCM 保护"
                        : "已配置：" + webdavUrl + " (" + SipCredentialStore.getWebDavDir(this) + ")",
                this::promptWebDavConfig);
        row("🔄 立即与桌面端双向同步", "无冲突合并 `_sip/sync/` 下的订阅、阅读状态、收藏、金句、生词与可移植设置", this::triggerManualWebDavSync);
        row("⏱ 后台定期抓取与同步 (WorkManager)",
                bgSync ? "已开启：连接网络且电量充足时每 6 小时自动同步" : "已关闭：点击开启后台定期更新",
                () -> {
                    boolean next = !bgSync;
                    getPreferences(MODE_PRIVATE).edit().putBoolean("bg_sync_enabled", next).apply();
                    try { SipSyncWorker.schedulePeriodic(this, next); } catch (Exception ignored) {}
                    show("设置");
                });

        sectionHeader("外观与多语言（桌面同款五套四字主题 · 四语言）");
        row("🎨 主题配色：" + curTheme.name, curTheme.description, this::promptThemePicker);
        row("🌓 明暗模式：" + ("dark".equals(curMode) ? "深色" : "light".equals(curMode) ? "浅色" : "跟随系统"),
                "即时切换浅色 / 深色 / 跟随系统", this::promptColorModePicker);
        row("🌐 界面语言：" + curLang, "支持 简体中文 / English / 繁體中文 / 日本語 / 跟随系统", this::promptLanguagePicker);

        sectionHeader("开源许可");
        row("本机优先 · AGPL-3.0-only", "所有阅读记录、数据库与密钥均保存在你的设备或自选 WebDAV 中", () -> {});
    }

    private void renderStats(String range) {
        detailOpen = true;
        content.removeAllViews();
        row("← 返回更多设置", "", () -> show("设置"));
        row("切换统计周期：当前为 " + ("week".equals(range) ? "近 7 天" : "year".equals(range) ? "近 1 年" : "近 30 天"),
                "点击切换 7 天 / 30 天 / 365 天", () -> {
                    String next = "week".equals(range) ? "month" : ("month".equals(range) ? "year" : "week");
                    renderStats(next);
                });
        if (!SipCoreBridge.isStoreReady()) return;
        try {
            SipCoreBridge.StatsSummary s = SipCoreBridge.getStatsOverview(range, System.currentTimeMillis());
            sectionHeader("学习投入与连续习惯");
            row(String.format(Locale.ROOT, "累计专注 %.1f 分钟", s.totalSeconds / 60.0),
                    String.format(Locale.ROOT, "文章 %.1f 分 · 书籍 %.1f 分 · 播客 %.1f 分 · 生词 %.1f 分",
                            s.articleSeconds / 60.0, s.bookSeconds / 60.0, s.mediaSeconds / 60.0, s.vocabSeconds / 60.0),
                    () -> {});
            row("连续学习 " + s.currentStreakDays + " 天",
                    "历史最长连续 " + s.bestStreakDays + " 天 · 累计活跃 " + s.activeDaysCount + " 天",
                    () -> {});
            sectionHeader("知识沉淀资产");
            row("已读文章 " + s.articlesReadCount + " 篇 · 收藏 " + s.bookmarksCount + " 篇",
                    "跨模态金句与批注 " + s.highlightsCount + " 条", () -> show("收藏"));
            row("书架藏书 " + s.booksTotalCount + " 本 · 已读完 " + s.booksFinishedCount + " 本",
                    "点击前往书库", () -> show("书库"));
            row("FSRS-5 生词 " + s.vocabTotalCount + " 个",
                    "今日待复习 " + s.vocabDueCount + " 个 · 已掌握 " + s.vocabMasteredCount + " 个",
                    () -> show("生词"));
        } catch (Exception e) {
            toast("读取统计失败：" + e.getMessage());
        }
    }

    private void promptThemePicker() {
        String[] labels = new String[SipAppearance.THEMES.length];
        for (int i = 0; i < SipAppearance.THEMES.length; i++) {
            SipAppearance.ThemePreset t = SipAppearance.THEMES[i];
            labels[i] = t.name + " · " + t.description;
        }
        new AlertDialog.Builder(this)
                .setTitle("选择五款桌面主题")
                .setItems(labels, (d, w) -> {
                    getPreferences(MODE_PRIVATE).edit()
                            .putString("theme_id", SipAppearance.THEMES[w].id).apply();
                    show("设置");
                })
                .show();
    }

    private void promptColorModePicker() {
        String[] modes = {"system", "light", "dark"};
        String[] labels = {"跟随系统 (System)", "浅色模式 (Light)", "深色模式 (Dark)"};
        new AlertDialog.Builder(this)
                .setTitle("明暗外观")
                .setItems(labels, (d, w) -> {
                    getPreferences(MODE_PRIVATE).edit().putString("color_mode", modes[w]).apply();
                    show("设置");
                })
                .show();
    }

    private void promptLanguagePicker() {
        String[] labels = new String[SipAppearance.LANGUAGES.length];
        for (int i = 0; i < SipAppearance.LANGUAGES.length; i++) {
            labels[i] = SipAppearance.LANGUAGES[i][1];
        }
        new AlertDialog.Builder(this)
                .setTitle("界面语言 / UI Language")
                .setItems(labels, (d, w) -> {
                    getPreferences(MODE_PRIVATE).edit()
                            .putString("ui_language", SipAppearance.LANGUAGES[w][0]).apply();
                    show("设置");
                })
                .show();
    }

    private void promptWebDavConfig() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(24, 16, 24, 16);

        EditText urlIn = new EditText(this);
        urlIn.setHint("WebDAV HTTPS 地址（如 https://dav.jianguoyun.com/dav）");
        urlIn.setText(SipCredentialStore.getWebDavUrl(this));

        EditText dirIn = new EditText(this);
        dirIn.setHint("同步目录（默认 /SipBooks，与桌面端一致）");
        dirIn.setText(SipCredentialStore.getWebDavDir(this));

        EditText userIn = new EditText(this);
        userIn.setHint("用户名 / 邮箱");
        userIn.setText(SipCredentialStore.getWebDavUser(this));

        EditText passIn = new EditText(this);
        passIn.setHint("应用专用密码（留空则保持原 Keystore 密码）");
        passIn.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        form.addView(urlIn);
        form.addView(dirIn);
        form.addView(userIn);
        form.addView(passIn);

        new AlertDialog.Builder(this)
                .setTitle("配置 WebDAV 同步")
                .setView(form)
                .setPositiveButton("加密保存", (d, w) -> {
                    try {
                        SipCredentialStore.saveWebDavConfig(
                                this,
                                urlIn.getText().toString(),
                                dirIn.getText().toString(),
                                userIn.getText().toString(),
                                passIn.getText().toString());
                        toast("WebDAV 凭据已通过 Android Keystore 加密保存");
                        show("设置");
                    } catch (Exception e) {
                        toast("保存失败：" + e.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void triggerManualWebDavSync() {
        if (SipCredentialStore.getWebDavUrl(this).isEmpty()) {
            toast("请先配置 WebDAV 地址与凭据");
            promptWebDavConfig();
            return;
        }
        toast("正在与 WebDAV 云端合并同步…");
        io.execute(() -> {
            try {
                SipCoreBridge.SyncMergeOutcome r = SipWebDavSync.syncNow(this);
                runOnUiThread(() -> {
                    toast("同步完成：订阅 " + r.subscriptionsSynced
                            + " · 状态 " + r.readingStateSynced
                            + " · 金句 " + r.highlightsSynced
                            + " · 生词 " + r.vocabSynced);
                    if (section.equals("设置")) show("设置");
                });
            } catch (Exception e) {
                runOnUiThread(() -> toast("WebDAV 同步失败：" + e.getMessage()));
            }
        });
    }

    private void search() {
        detailOpen = true;
        row("← 返回阅读首页", "", () -> show("阅读"));
        EditText query = new EditText(this);
        query.setSingleLine();
        query.setTextColor(palette.ink);
        query.setHintTextColor(palette.muted);
        query.setHint("搜索标题与正文（支持 FTS5 + 中文短词）");
        content.addView(query);
        Button submit = new Button(this);
        submit.setText("搜索本机文章");
        content.addView(submit);
        submit.setOnClickListener(v -> {
            while (content.getChildCount() > 3) content.removeViewAt(3);
            String q = query.getText().toString();
            if (SipCoreBridge.isStoreReady()) {
                try {
                    renderCoreArticles(SipCoreBridge.searchArticles(q, 100));
                    return;
                } catch (Exception error) {
                    toast("搜索失败：" + error.getMessage());
                }
            }
            String pattern = "%" + q.replace("%", "\\%").replace("_", "\\_") + "%";
            renderEntries("(title LIKE ? ESCAPE '\\' OR body LIKE ? ESCAPE '\\')", new String[]{pattern, pattern});
        });
    }

    // ── SAF File Picker Results ──────────────────────────────────────────────

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        switch (request) {
            case REQ_IMPORT_OPML:
                importOpml(uri);
                return;
            case REQ_EXPORT_OPML:
                exportOpml(uri);
                return;
            case REQ_EXPORT_HIGHLIGHTS_MD:
                exportTextViaSaf(uri, () -> SipCoreBridge.exportHighlightsMarkdown(), "已导出金句 Markdown");
                return;
            case REQ_EXPORT_VOCAB_CSV:
                exportTextViaSaf(uri, () -> SipCoreBridge.exportWordsCsv(), "已导出生词 CSV");
                return;
            case REQ_EXPORT_CLIP_MD:
                String md = pendingMarkdownExport;
                exportTextViaSaf(uri, () -> md, "已导出网页剪藏 Markdown");
                return;
            case REQ_PICK_MEDIA:
                try {
                    getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {}
                show("音视频");
                playLocalMedia(uri);
                return;
            case REQ_PICK_BOOK:
                try {
                    getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {}
                String title = uri.getLastPathSegment();
                if (title == null || title.isEmpty()) title = "本地书籍";
                if (SipCoreBridge.isStoreReady()) {
                    try {
                        SipCoreBridge.upsertBook(uri.toString(), title, detectBookFormat(title), System.currentTimeMillis());
                    } catch (Exception ignored) {}
                }
                android.content.ContentValues book = new android.content.ContentValues();
                book.put("uri", uri.toString());
                book.put("title", title);
                db.insertWithOnConflict("books", null, book, SQLiteDatabase.CONFLICT_REPLACE);
                show("书库");
                break;
        }
    }

    private interface TextSupplier {
        String get() throws Exception;
    }

    private void exportTextViaSaf(Uri target, TextSupplier supplier, String okMsg) {
        io.execute(() -> {
            try {
                byte[] bytes = supplier.get().getBytes(StandardCharsets.UTF_8);
                try (java.io.OutputStream out = getContentResolver().openOutputStream(target, "w")) {
                    if (out == null) throw new java.io.IOException("无法写入目标文件");
                    out.write(bytes);
                }
                runOnUiThread(() -> toast(okMsg));
            } catch (Exception e) {
                runOnUiThread(() -> toast("导出失败：" + e.getMessage()));
            }
        });
    }

    private void importOpml(Uri file) {
        io.execute(() -> {
            try (InputStream input = getContentResolver().openInputStream(file)) {
                int imported = 0;
                if (SipCoreBridge.isStoreReady()) {
                    String rawXml = readStreamUtf8(input, 4 * 1024 * 1024);
                    imported = SipCoreBridge.importOpmlToStore(rawXml, System.currentTimeMillis());
                }
                int total = imported;
                runOnUiThread(() -> {
                    toast("已导入 " + total + " 个 HTTPS 订阅；点更新全部获取文章");
                    show("阅读");
                });
            } catch (Exception error) {
                runOnUiThread(() -> toast("OPML 导入失败：" + error.getMessage()));
            }
        });
    }

    private void exportOpml(Uri file) {
        exportTextViaSaf(file, SipCoreBridge::exportOpmlFromStore, "已导出分组 OPML 订阅文件");
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onBackPressed() {
        if (detailOpen) {
            if ("统计".equals(section)) show("设置");
            else if ("收藏".equals(section) || "搜索".equals(section)) show("阅读");
            else show(section);
            return;
        }
        if (!section.equals("阅读")) {
            show("阅读");
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (activePlayer != null) activePlayer.stopPlayback();
        if (activeReader != null) activeReader.close();
        io.shutdown();
        db.close();
        super.onDestroy();
    }
}
