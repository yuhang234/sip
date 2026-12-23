package ai.qiaomu.sip;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.Html;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Small native phone client. The feature inventory records the desktop parity still pending. */
public final class MainActivity extends Activity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SQLiteDatabase db;
    private LinearLayout content;
    private VideoView activePlayer;
    private BookReader activeReader;
    private String section = "阅读";
    private boolean detailOpen;
    private int bookRequest;

    @Override public void onCreate(Bundle state) {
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
                    if (!detailOpen && (section.equals("阅读") || section.equals("收藏"))) show(section);
                });
            });
        }
        show("阅读");
        receiveShare(getIntent());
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
        if (getPreferences(MODE_PRIVATE).getBoolean("content_migrated_v1", false)) return;
        try {
            JSONArray feeds = new JSONArray();
            try (Cursor c = db.rawQuery("SELECT url,title,group_name,site_url FROM feeds", null)) {
                while (c.moveToNext()) {
                    String url = c.getString(0);
                    JSONObject feed = new JSONObject();
                    feed.put("id", "feed:" + sha256Short(url.trim().toLowerCase(java.util.Locale.ROOT)));
                    feed.put("url", url); feed.put("title", c.getString(1));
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
                    article.put("sourceId", clip ? "legacy:clips" : "feed:" + sha256Short(source.trim().toLowerCase(java.util.Locale.ROOT)));
                    article.put("sourceName", clip ? "分享剪藏" : source);
                    article.put("origin", "personal"); article.put("title", c.getString(2));
                    article.put("summary", c.getString(7) == null ? "" : c.getString(7));
                    article.put("link", url); article.put("contentHtml", c.getString(3));
                    article.put("audioUrl", c.getString(8)); article.put("image", c.getString(9));
                    article.put("publishedTs", c.getLong(10));
                    article.put("isRead", c.getInt(5) != 0);
                    article.put("isBookmarked", c.getInt(4) != 0);
                    articles.put(article);
                }
            }
            JSONObject payload = new JSONObject();
            payload.put("feeds", feeds); payload.put("articles", articles);
            SipCoreBridge.importLegacy(payload.toString(), System.currentTimeMillis());
            getPreferences(MODE_PRIVATE).edit().putBoolean("content_migrated_v1", true).apply();
        } catch (Exception error) {
            android.util.Log.w("Sip", "旧数据迁移待重试", error);
        }
    }

    private static String sha256Short(String value) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (int i = 0; i < 8; i++) hex.append(String.format(java.util.Locale.ROOT, "%02x", digest[i] & 0xff));
        return hex.toString();
    }

    @Override protected void onNewIntent(Intent intent) {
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
        if (SipCoreBridge.isStoreReady()) {
            try {
                SipCoreBridge.saveClip(url, title, shared, System.currentTimeMillis());
                intent.removeExtra(Intent.EXTRA_TEXT);
                show("收藏");
                toast("已保存到共享收藏库");
                return;
            } catch (Exception ignored) {
            }
        }
        String key = url.isEmpty() ? "clip:" + java.util.UUID.randomUUID() : url;
        android.content.ContentValues entry = new android.content.ContentValues();
        entry.put("url", key); entry.put("feed", "分享剪藏");
        entry.put("title", title); entry.put("body", shared); entry.put("saved", 1);
        long inserted = db.insertWithOnConflict("entries", null, entry, SQLiteDatabase.CONFLICT_IGNORE);
        if (inserted == -1) {
            android.content.ContentValues saved = new android.content.ContentValues();
            saved.put("saved", 1);
            db.update("entries", saved, "url=?", new String[]{key});
        }
        intent.removeExtra(Intent.EXTRA_TEXT);
        show("收藏");
        toast("已保存到本机收藏");
    }

    private TextView text(String value, int size) {
        TextView v = new TextView(this); v.setText(value); v.setTextSize(size);
        v.setTextColor(Color.rgb(38, 42, 46)); v.setPadding(18, 18, 18, 18); return v;
    }
    private void row(String title, String detail, Runnable tap) {
        TextView v = text(title + (detail.isEmpty() ? "" : "\n" + detail), 17);
        v.setOnClickListener(w -> tap.run()); content.addView(v);
        View line = new View(this); line.setBackgroundColor(0xffdddddd);
        content.addView(line, new LinearLayout.LayoutParams(-1, 1));
    }
    private void show(String name) {
        bookRequest++;
        detailOpen = false;
        if (activePlayer != null) { activePlayer.stopPlayback(); activePlayer = null; }
        if (activeReader != null) { activeReader.close(); activeReader = null; }
        section = name;
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xfffaf8f3);
        TextView heading = text("细品 · " + name, 24); root.addView(heading);
        ScrollView scroll = new ScrollView(this); content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL); scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout nav = new LinearLayout(this); nav.setGravity(Gravity.CENTER);
        for (String tab : new String[]{"阅读", "书库", "音视频", "生词", "收藏", "搜索"}) {
            Button button = new Button(this); button.setText(tab); button.setTextSize(12);
            button.setOnClickListener(v -> show(tab)); nav.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        }
        root.addView(nav); setContentView(root);
        switch (name) {
            case "阅读": renderFeeds(); break;
            case "书库": renderBooks(); break;
            case "音视频": renderMedia(); break;
            case "生词": renderVocabulary(); break;
            case "收藏":
                if (SipCoreBridge.isStoreReady()) {
                    try {
                        renderCoreArticles(SipCoreBridge.listArticles("", true, 200));
                    } catch (Exception e) { toast("读取收藏失败：" + e.getMessage()); }
                    if (!getPreferences(MODE_PRIVATE).getBoolean("content_migrated_v1", false))
                        renderEntries("saved=1", new String[0]);
                } else {
                    renderEntries("saved=1", new String[0]);
                }
                break;
            case "搜索": search(); break;
            default: row("本机离线保存 · AGPL-3.0", "订阅、文章与书籍仅保存在此设备", () -> {});
        }
    }
    private void renderFeeds() {
        row("＋ 添加 RSS / Atom 订阅", "输入 HTTPS 地址", () -> promptFeed());
        row("导入 OPML 订阅列表", "通过系统文件选择器导入桌面端订阅", () -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.setType("*/*"); pick.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(pick, 43);
        });
        row("导出 OPML 订阅列表", "保存为桌面端可导入的订阅文件", () -> {
            Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            save.addCategory(Intent.CATEGORY_OPENABLE);
            save.setType("text/xml");
            save.putExtra(Intent.EXTRA_TITLE, "sip-subscriptions.opml");
            startActivityForResult(save, 45);
        });
        row("↻ 更新全部", "拉取已订阅源的新文章", () -> {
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
                for (SipCoreBridge.FeedItem f : SipCoreBridge.listFeeds()) {
                    String prefix = (f.groupName == null || f.groupName.isEmpty()) ? "" : f.groupName + " · ";
                    String detail = prefix + "未读 " + f.unreadCount + " / 共 " + f.articleCount;
                    row(f.title, detail, () -> renderCoreFeed(f));
                }
                renderCoreArticles(SipCoreBridge.listArticles("", false, 200));
                if (!getPreferences(MODE_PRIVATE).getBoolean("content_migrated_v1", false))
                    renderLegacyFeeds();
                return;
            } catch (Exception error) {
                toast("读取共享订阅失败：" + error.getMessage());
            }
        }
        renderLegacyFeeds();
        renderEntries("1=1", new String[0]);
    }
    private void renderLegacyFeeds() {
        try (Cursor c = db.rawQuery("SELECT url,title,group_name FROM feeds ORDER BY group_name,title", null)) {
            while (c.moveToNext()) {
                String url = c.getString(0), title = c.getString(1), groupName = c.getString(2);
                String detail = (groupName == null || groupName.isEmpty()) ? url : groupName + " · " + url;
                row(title, detail, () -> renderFeed(url, title));
            }
        }
    }
    private void promptFeed() {
        EditText input = new EditText(this); input.setHint("https://example.org/feed.xml");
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
        return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private void fetch(String address) {
        io.execute(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
                conn.setConnectTimeout(10000); conn.setReadTimeout(15000);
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
                                media.put("feed", address);
                                media.put("title", item.title);
                                db.insertWithOnConflict("media", null, media, SQLiteDatabase.CONFLICT_IGNORE);
                            }
                        }
                    } else if (SipCoreBridge.isNativeLoaded()) {
                        String rawXml = readStreamUtf8(stream, 8 * 1024 * 1024);
                        SipCoreBridge.ParsedFeed parsed = SipCoreBridge.parseFeedXml(
                                address, address, address, rawXml);
                        android.content.ContentValues feed = new android.content.ContentValues();
                        feed.put("url", address);
                        feed.put("title", parsed.title.isEmpty() ? address : parsed.title);
                        feed.put("site_url", parsed.siteUrl);
                        db.insertWithOnConflict("feeds", null, feed, SQLiteDatabase.CONFLICT_REPLACE);
                        for (SipCoreBridge.ParsedArticle item : parsed.articles) {
                            String key = item.link.startsWith("https://") ? item.link : item.id;
                            if (key.isEmpty()) continue;
                            android.content.ContentValues entry = new android.content.ContentValues();
                            entry.put("url", key);
                            entry.put("feed", address);
                            entry.put("title", item.title);
                            String htmlOrSummary = !item.contentHtml.isEmpty() ? item.contentHtml : item.summary;
                            entry.put("body", Html.fromHtml(htmlOrSummary, Html.FROM_HTML_MODE_COMPACT).toString());
                            entry.put("article_id", item.id);
                            entry.put("summary", item.summary);
                            entry.put("audio_url", item.audioUrl);
                            entry.put("image", item.image);
                            entry.put("published_ts", item.publishedTs);
                            db.insertWithOnConflict("entries", null, entry, SQLiteDatabase.CONFLICT_IGNORE);
                            if (item.audioUrl.startsWith("https://")) {
                                android.content.ContentValues media = new android.content.ContentValues();
                                media.put("url", item.audioUrl);
                                media.put("feed", address);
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
                        feed.put("url", address); feed.put("title", title);
                        db.insertWithOnConflict("feeds", null, feed, SQLiteDatabase.CONFLICT_REPLACE);
                        NodeList items = xml.getElementsByTagName(channel == null ? "entry" : "item");
                        for (int i = 0; i < items.getLength(); i++) {
                            Element item = (Element) items.item(i);
                            Element linkNode = first(item, "link");
                            String link = linkNode == null ? "" : linkNode.getAttribute("href");
                            if (link.isEmpty()) link = value(item, "link");
                            if (link.startsWith("https://")) {
                                android.content.ContentValues entry = new android.content.ContentValues();
                                entry.put("url", link); entry.put("feed", address);
                                entry.put("title", value(item, "title"));
                                String body = value(item, "description");
                                if (body.isEmpty()) body = value(item, "summary");
                                if (body.isEmpty()) body = value(item, "content");
                                entry.put("body", Html.fromHtml(body, Html.FROM_HTML_MODE_COMPACT).toString());
                                db.insertWithOnConflict("entries", null, entry, SQLiteDatabase.CONFLICT_IGNORE);
                            }
                            Element enclosure = first(item, "enclosure");
                            String mediaUrl = enclosure == null ? "" : enclosure.getAttribute("url");
                            if (mediaUrl.isEmpty()) {
                                NodeList links = item.getElementsByTagName("link");
                                for (int j = 0; j < links.getLength(); j++) {
                                    Element candidate = (Element) links.item(j);
                                    if ("enclosure".equals(candidate.getAttribute("rel"))) {
                                        mediaUrl = candidate.getAttribute("href"); break;
                                    }
                                }
                            }
                            if (mediaUrl.startsWith("https://")) {
                                android.content.ContentValues media = new android.content.ContentValues();
                                media.put("url", mediaUrl); media.put("feed", address);
                                media.put("title", value(item, "title"));
                                db.insertWithOnConflict("media", null, media, SQLiteDatabase.CONFLICT_IGNORE);
                            }
                        }
                    }
                } finally { conn.disconnect(); }
                runOnUiThread(() -> { toast("更新完成"); if (section.equals("阅读")) show("阅读"); });
            } catch (Exception error) { runOnUiThread(() -> toast("订阅失败：" + error.getMessage())); }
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
        content.removeAllViews();
        row("← " + feed.title, "返回全部订阅", () -> show("阅读"));
        try {
            renderCoreArticles(SipCoreBridge.listArticles(feed.id, false, 200));
        } catch (Exception error) {
            toast("读取文章失败：" + error.getMessage());
        }
        row("移除订阅", "已有文章保留在本机", () -> new AlertDialog.Builder(this)
                .setMessage("移除 “" + feed.title + "”？")
                .setPositiveButton("移除", (d, w) -> {
                    try {
                        SipCoreBridge.removeFeed(feed.id);
                    } catch (Exception error) { toast("移除失败：" + error.getMessage()); }
                    show("阅读");
                }).setNegativeButton("取消", null).show());
    }
    private void renderCoreArticles(java.util.List<SipCoreBridge.ParsedArticle> items) {
        for (SipCoreBridge.ParsedArticle item : items) {
            String prefix = item.isRead ? "" : "● ";
            String detail = (item.isBookmarked ? "★ 已收藏" : "")
                    + (item.sourceName.isEmpty() ? "" : (item.isBookmarked ? " · " : "") + item.sourceName);
            row(prefix + item.title, detail, () -> openCoreArticle(item));
        }
    }
    private void openCoreArticle(SipCoreBridge.ParsedArticle item) {
        detailOpen = true;
        try { SipCoreBridge.markRead(item.id, System.currentTimeMillis()); } catch (Exception ignored) {}
        content.removeAllViews();
        row("← 返回 " + section, "", () -> show(section));
        content.addView(text(item.title, 25));
        String htmlOrSummary = !item.contentHtml.isEmpty() ? item.contentHtml : item.summary;
        String plain = Html.fromHtml(htmlOrSummary, Html.FROM_HTML_MODE_COMPACT).toString();
        content.addView(text(plain, 17));
        row("摘录生词", "选择英文词，保存到 FSRS-5 生词本", () -> promptWord(plain));
        row(item.isBookmarked ? "★ 取消收藏" : "☆ 收藏", "", () -> {
            try {
                boolean next = !item.isBookmarked;
                SipCoreBridge.setBookmark(item.id, next, System.currentTimeMillis());
                openCoreArticle(new SipCoreBridge.ParsedArticle(
                        item.id, item.sourceId, item.sourceName, item.title, item.summary,
                        item.link, item.image, item.audioUrl, item.publishedTs,
                        item.contentHtml, true, next));
            } catch (Exception error) { toast("收藏失败：" + error.getMessage()); }
        });
        if (item.link.startsWith("https://"))
            row("在浏览器打开原文", item.link, () -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(item.link))));
    }
    private void renderFeed(String url, String title) {
        detailOpen = true;
        content.removeAllViews();
        row("← " + title, "返回全部订阅", () -> show("阅读"));
        renderEntries("feed=?", new String[]{url});
        row("移除订阅", "已有文章保留在本机", () -> new AlertDialog.Builder(this)
                .setMessage("移除 “" + title + "”？")
                .setPositiveButton("移除", (d, w) -> {
                    db.delete("feeds", "url=?", new String[]{url}); show("阅读");
                }).setNegativeButton("取消", null).show());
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
        content.addView(text(title, 25)); content.addView(text(body, 17));
        row("摘录生词", "选择英文词，保存到本机生词本", () -> promptWord(body));
        row(saved ? "★ 取消收藏" : "☆ 收藏", "", () -> {
            db.execSQL("UPDATE entries SET saved=? WHERE url=?", new Object[]{saved ? 0 : 1, url});
            article(url, title, body, !saved);
        });
        if (url.startsWith("https://"))
            row("在浏览器打开原文", url, () -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))));
    }
    private void renderBooks() {
        row("＋ 导入本地书籍", "TXT / EPUB / PDF；通过系统文件选择器", () -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.setType("*/*"); pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(pick, 42);
        });
        try (Cursor c = db.rawQuery("SELECT uri,title FROM books ORDER BY title", null)) {
            while (c.moveToNext()) {
                String uri = c.getString(0), title = c.getString(1);
                row(title, "本地书籍", () -> openBook(uri, title));
            }
        }
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        if (request == 43) { importOpml(data.getData()); return; }
        if (request == 45) { exportOpml(data.getData()); return; }
        if (request == 44) {
            Uri media = data.getData();
            getContentResolver().takePersistableUriPermission(media, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            show("音视频");
            playMedia(media);
            return;
        }
        if (request != 42) return;
        Uri uri = data.getData();
        getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        android.content.ContentValues book = new android.content.ContentValues();
        book.put("uri", uri.toString()); book.put("title", uri.getLastPathSegment());
        db.insertWithOnConflict("books", null, book, SQLiteDatabase.CONFLICT_REPLACE);
        show("书库");
    }
    private void importOpml(Uri file) {
        io.execute(() -> {
            try (InputStream input = getContentResolver().openInputStream(file)) {
                int imported = 0;
                if (SipCoreBridge.isStoreReady()) {
                    String rawXml = readStreamUtf8(input, 4 * 1024 * 1024);
                    imported = SipCoreBridge.importOpmlToStore(rawXml, System.currentTimeMillis());
                } else if (SipCoreBridge.isNativeLoaded()) {
                    String rawXml = readStreamUtf8(input, 4 * 1024 * 1024);
                    for (SipCoreBridge.OpmlEntry e : SipCoreBridge.parseOpml(rawXml)) {
                        if (!e.url.startsWith("https://")) continue;
                        android.content.ContentValues feed = new android.content.ContentValues();
                        feed.put("url", e.url);
                        feed.put("title", e.title.isEmpty() ? e.url : e.title);
                        feed.put("group_name", e.groupName);
                        feed.put("site_url", e.siteUrl);
                        db.insertWithOnConflict("feeds", null, feed, SQLiteDatabase.CONFLICT_IGNORE);
                        imported++;
                    }
                } else {
                    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                    factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
                    factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                    NodeList outlines = factory.newDocumentBuilder().parse(input).getElementsByTagName("outline");
                    for (int i = 0; i < outlines.getLength(); i++) {
                        Element outline = (Element) outlines.item(i);
                        String address = outline.getAttribute("xmlUrl");
                        if (!address.startsWith("https://")) continue;
                        android.content.ContentValues feed = new android.content.ContentValues();
                        feed.put("url", address);
                        String label = outline.getAttribute("title");
                        if (label.isEmpty()) label = outline.getAttribute("text");
                        feed.put("title", label.isEmpty() ? address : label);
                        db.insertWithOnConflict("feeds", null, feed, SQLiteDatabase.CONFLICT_IGNORE);
                        imported++;
                    }
                }
                int total = imported;
                runOnUiThread(() -> { toast("已导入 " + total + " 个 HTTPS 订阅；点更新全部获取文章"); show("阅读"); });
            } catch (Exception error) { runOnUiThread(() -> toast("OPML 导入失败：" + error.getMessage())); }
        });
    }
    private void exportOpml(Uri file) {
        io.execute(() -> {
            try {
                java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
                org.xmlpull.v1.XmlSerializer xml = android.util.Xml.newSerializer();
                xml.setOutput(buffer, "UTF-8");
                xml.startDocument("UTF-8", true);
                xml.startTag(null, "opml"); xml.attribute(null, "version", "2.0");
                xml.startTag(null, "head"); xml.startTag(null, "title");
                xml.text("Sip 订阅"); xml.endTag(null, "title"); xml.endTag(null, "head");
                xml.startTag(null, "body");
                java.util.HashSet<String> exported = new java.util.HashSet<>();
                if (SipCoreBridge.isStoreReady()) {
                    for (SipCoreBridge.FeedItem feed : SipCoreBridge.listFeeds()) {
                        writeOpmlFeed(xml, feed.title, feed.url, feed.groupName, feed.siteUrl);
                        exported.add(feed.url);
                    }
                }
                try (Cursor c = db.rawQuery("SELECT url,title,group_name,site_url FROM feeds ORDER BY group_name,title", null)) {
                    while (c.moveToNext()) {
                        if (exported.add(c.getString(0)))
                            writeOpmlFeed(xml, c.getString(1), c.getString(0), c.getString(2), c.getString(3));
                    }
                }
                xml.endTag(null, "body"); xml.endTag(null, "opml"); xml.endDocument();
                try (java.io.OutputStream output = getContentResolver().openOutputStream(file, "w")) {
                    if (output == null) throw new java.io.IOException("无法写入选定文件");
                    output.write(buffer.toByteArray());
                }
                int count = exported.size();
                runOnUiThread(() -> toast("已导出 " + count + " 个订阅"));
            } catch (Exception error) {
                runOnUiThread(() -> toast("导出 OPML 失败：" + error.getMessage()));
            }
        });
    }
    private static void writeOpmlFeed(org.xmlpull.v1.XmlSerializer xml, String title, String url,
                                      String group, String siteUrl) throws java.io.IOException {
        if (group != null && !group.isEmpty()) {
            xml.startTag(null, "outline");
            xml.attribute(null, "text", group);
            xml.attribute(null, "title", group);
        }
        xml.startTag(null, "outline");
        xml.attribute(null, "type", "rss");
        xml.attribute(null, "text", title == null ? url : title);
        xml.attribute(null, "title", title == null ? url : title);
        xml.attribute(null, "xmlUrl", url);
        if (siteUrl != null && !siteUrl.isEmpty()) xml.attribute(null, "htmlUrl", siteUrl);
        xml.endTag(null, "outline");
        if (group != null && !group.isEmpty()) xml.endTag(null, "outline");
    }
    private void openBook(String location, String title) {
        detailOpen = true;
        String lower = title.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".pdf")) {
            try {
                activeReader = new BookReader(this, content, () -> show("书库"));
                activeReader.openPdf(Uri.parse(location));
            }
            catch (Exception error) { toast("PDF 无法打开：" + error.getMessage()); }
            return;
        }
        if (lower.endsWith(".epub")) {
            io.execute(() -> {
                try {
                    BookReader.Epub epub = BookReader.loadEpub(this, Uri.parse(location));
                    runOnUiThread(() -> {
                        if (!section.equals("书库")) return;
                        activeReader = new BookReader(this, content, () -> show("书库"));
                        activeReader.openEpub(epub, location);
                    });
                } catch (Exception error) { runOnUiThread(() -> toast("EPUB 无法打开：" + error.getMessage())); }
            });
            return;
        }
        long position = getPreferences(MODE_PRIVATE).getLong(location + "#txt-position", 0);
        openTextPage(location, title, position);
    }
    private void openTextPage(String location, String title, long offset) {
        detailOpen = true;
        int request = ++bookRequest;
        content.removeAllViews();
        content.addView(text("正在载入书籍…", 17));
        io.execute(() -> {
            try (InputStream input = getContentResolver().openInputStream(Uri.parse(location));
                 java.io.Reader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                         input, java.nio.charset.StandardCharsets.UTF_8))) {
                long remaining = offset;
                while (remaining > 0) {
                    long skipped = reader.skip(remaining);
                    if (skipped <= 0) throw new java.io.IOException("阅读位置超出文件末尾");
                    remaining -= skipped;
                }
                char[] buffer = new char[4000]; int used = 0, count;
                while (used < buffer.length && (count = reader.read(buffer, used, buffer.length - used)) > 0)
                    used += count;
                boolean hasNext = reader.read() != -1;
                String page = new String(buffer, 0, used);
                int pageLength = used;
                runOnUiThread(() -> {
                    if (request != bookRequest || !section.equals("书库")) return;
                    getPreferences(MODE_PRIVATE).edit().putLong(location + "#txt-position", offset).apply();
                    content.removeAllViews();
                    row("← 书库", "", () -> show("书库"));
                    content.addView(text(title, 24));
                    content.addView(text(page.isEmpty() ? "（空文件）" : page, 17));
                    if (offset > 0) row("上一页", "", () -> openTextPage(location, title, Math.max(0, offset - 4000)));
                    if (hasNext) row("下一页", "", () -> openTextPage(location, title, offset + pageLength));
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (request == bookRequest) toast("无法打开书籍：" + error.getMessage());
                });
            }
        });
    }
    private void renderMedia() {
        row("＋ 添加播客 RSS", "从订阅页添加播客地址，更新后节目在此显示", () -> promptFeed());
        row("＋ 打开本机音视频", "系统文件选择器支持设备中的音频与视频", () -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.setType("*/*"); pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*"});
            startActivityForResult(pick, 44);
        });
        try (Cursor c = db.rawQuery("SELECT url,title FROM media ORDER BY rowid DESC LIMIT 200", null)) {
            while (c.moveToNext()) {
                String url = c.getString(0), title = c.getString(1);
                row("▶ " + title, "播客节目", () -> playMedia(Uri.parse(url)));
            }
        }
        row("播放说明", "支持 RSS 播客节目及本地音视频；离开播放页会停止。字幕与后台播放仍待接入", () -> {});
    }
    private void playMedia(Uri uri) {
        detailOpen = true;
        if (activePlayer != null) activePlayer.stopPlayback();
        VideoView player = new VideoView(this); activePlayer = player;
        content.addView(player, 0, new LinearLayout.LayoutParams(-1, (int) (240 * getResources().getDisplayMetrics().density)));
        player.setVideoURI(uri);
        android.widget.MediaController controls = new android.widget.MediaController(this);
        controls.setAnchorView(player); player.setMediaController(controls);
        player.setOnPreparedListener(mp -> { mp.setScreenOnWhilePlaying(true); player.start(); controls.show(4000); });
        player.setOnErrorListener((mp, what, extra) -> { toast("无法播放此格式"); return true; });
    }
    private void renderVocabulary() {
        row("＋ 收藏英文生词", "输入单词和语境（桌面同款 FSRS-5 记忆调度）", () -> promptWord(""));
        if (SipCoreBridge.isStoreReady()) {
            try {
                long now = System.currentTimeMillis();
                for (SipCoreBridge.VocabCard vc : SipCoreBridge.listWords()) {
                    String dueText = (vc.state == 0) ? "新词" : (vc.dueMs <= now ? "待复习" : "稍后复习");
                    String detail = dueText + " · " + vc.stateLabel() + " · 间隔 " + vc.scheduledDays + " 天\n" + vc.context;
                    row(vc.word, detail, () -> new AlertDialog.Builder(this).setTitle(vc.word)
                            .setMessage(vc.context + "\n状态：" + vc.stateLabel() + " · 已复习 " + vc.reps + " 次 · 间隔 " + vc.scheduledDays + " 天")
                            .setItems(new String[]{"重来 (Again)", "困难 (Hard)", "良好 (Good)", "简单 (Easy)", "联网查词", "删除"}, (dialog, which) -> {
                                try {
                                    if (which <= 3) {
                                        SipCoreBridge.reviewWord(vc.word, which + 1, System.currentTimeMillis());
                                        show("生词");
                                    } else if (which == 4) {
                                        Intent intent = new Intent(Intent.ACTION_WEB_SEARCH);
                                        intent.putExtra("query", "define " + vc.word);
                                        try { startActivity(intent); } catch (Exception error) { toast("未安装搜索应用"); }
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
        try (Cursor c = db.rawQuery("SELECT word,context,interval_days,due FROM vocabulary ORDER BY due ASC,created DESC", null)) {
            while (c.moveToNext()) {
                String word = c.getString(0), context = c.getString(1);
                int interval = c.getInt(2); long due = c.getLong(3);
                row(word, (due <= System.currentTimeMillis() ? "待复习 · " : "下次复习稍后 · ") + context,
                        () -> new AlertDialog.Builder(this).setTitle(word)
                        .setMessage(context + "\n已复习间隔：" + interval + " 天")
                        .setPositiveButton("记住了", (d, w) -> scheduleWord(word, Math.min(365, interval == 0 ? 1 : interval * 2)))
                        .setNeutralButton("再复习", (d, w) -> scheduleWord(word, 0))
                        .setNegativeButton("更多", (d, w) -> new AlertDialog.Builder(this).setTitle(word)
                        .setItems(new String[]{"联网查词", "删除"}, (dialog, which) -> {
                            if (which == 1) {
                                db.delete("vocabulary", "word=?", new String[]{word}); show("生词"); return;
                            }
                            Intent intent = new Intent(Intent.ACTION_WEB_SEARCH);
                            intent.putExtra("query", "define " + word);
                            try { startActivity(intent); } catch (Exception error) { toast("未安装搜索应用"); }
                        }).show()).show());
            }
        }
    }
    private void scheduleWord(String word, int days) {
        long delay = days == 0 ? 60_000L : days * 86_400_000L;
        db.execSQL("UPDATE vocabulary SET due=?,interval_days=? WHERE word=?",
                new Object[]{System.currentTimeMillis() + delay, days, word});
        show("生词");
    }
    private void promptWord(String context) {
        EditText input = new EditText(this); input.setHint("English word");
        new AlertDialog.Builder(this).setTitle("保存生词").setView(input)
                .setPositiveButton("保存", (d, w) -> {
                    String word = input.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
                    if (!word.matches("[a-z][a-z'-]{0,49}")) { toast("请输入英文单词"); return; }
                    String snippet = context.substring(0, Math.min(context.length(), 240));
                    long now = System.currentTimeMillis();
                    if (SipCoreBridge.isStoreReady()) {
                        try {
                            SipCoreBridge.upsertWord(word, snippet, "", now);
                            toast("已收藏（FSRS-5）：" + word);
                            if (section.equals("生词")) show("生词");
                            return;
                        } catch (Exception error) {
                            toast("保存失败：" + error.getMessage());
                            return;
                        }
                    }
                    android.content.ContentValues values = new android.content.ContentValues();
                    values.put("word", word); values.put("context", snippet);
                    values.put("created", now);
                    db.insertWithOnConflict("vocabulary", null, values, SQLiteDatabase.CONFLICT_REPLACE);
                    toast("已收藏：" + word);
                }).setNegativeButton("取消", null).show();
    }
    private void search() {
        EditText query = new EditText(this); query.setSingleLine(); query.setHint("搜索标题与正文（支持 FTS5 中文短词）"); content.addView(query);
        Button submit = new Button(this); submit.setText("搜索本机文章"); content.addView(submit);
        submit.setOnClickListener(v -> {
            while (content.getChildCount() > 2) content.removeViewAt(2);
            String q = query.getText().toString();
            if (SipCoreBridge.isStoreReady()) {
                try {
                    renderCoreArticles(SipCoreBridge.searchArticles(q, 100));
                } catch (Exception error) {
                    toast("搜索失败：" + error.getMessage());
                }
            }
            if (!SipCoreBridge.isStoreReady() || !getPreferences(MODE_PRIVATE).getBoolean("content_migrated_v1", false)) {
                String pattern = "%" + q.replace("%", "\\%").replace("_", "\\_") + "%";
                renderEntries("(title LIKE ? ESCAPE '\\' OR body LIKE ? ESCAPE '\\')", new String[]{pattern, pattern});
            }
        });
    }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    @Override public void onBackPressed() {
        if (detailOpen) { show(section); return; }
        if (!section.equals("阅读")) { show("阅读"); return; }
        super.onBackPressed();
    }
    @Override protected void onDestroy() {
        if (activePlayer != null) activePlayer.stopPlayback();
        if (activeReader != null) activeReader.close();
        io.shutdown(); db.close(); super.onDestroy();
    }
}
