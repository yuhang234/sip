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
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Small native phone client. The feature inventory records the desktop parity still pending. */
public final class MainActivity extends Activity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SQLiteDatabase db;
    private LinearLayout content;
    private String section = "阅读";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        db = new SQLiteOpenHelper(this, "sip-mobile.db", null, 1) {
            @Override public void onCreate(SQLiteDatabase d) {
                d.execSQL("CREATE TABLE feeds(url TEXT PRIMARY KEY, title TEXT NOT NULL)");
                d.execSQL("CREATE TABLE entries(url TEXT PRIMARY KEY, feed TEXT, title TEXT, body TEXT, saved INTEGER DEFAULT 0, read INTEGER DEFAULT 0)");
                d.execSQL("CREATE TABLE books(uri TEXT PRIMARY KEY, title TEXT NOT NULL)");
            }
            @Override public void onUpgrade(SQLiteDatabase d, int oldVersion, int newVersion) {}
        }.getWritableDatabase();
        show("阅读");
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
        section = name;
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xfffaf8f3);
        TextView heading = text("细品 · " + name, 24); root.addView(heading);
        ScrollView scroll = new ScrollView(this); content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL); scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout nav = new LinearLayout(this); nav.setGravity(Gravity.CENTER);
        for (String tab : new String[]{"阅读", "书库", "收藏", "搜索", "设置"}) {
            Button button = new Button(this); button.setText(tab); button.setTextSize(12);
            button.setOnClickListener(v -> show(tab)); nav.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        }
        root.addView(nav); setContentView(root);
        switch (name) {
            case "阅读": renderFeeds(); break;
            case "书库": renderBooks(); break;
            case "收藏": renderEntries("saved=1", new String[0]); break;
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
        row("↻ 更新全部", "拉取已订阅源的新文章", () -> {
            try (Cursor c = db.rawQuery("SELECT url FROM feeds", null)) {
                while (c.moveToNext()) fetch(c.getString(0));
            }
        });
        try (Cursor c = db.rawQuery("SELECT url,title FROM feeds ORDER BY title", null)) {
            while (c.moveToNext()) {
                String url = c.getString(0), title = c.getString(1);
                row(title, url, () -> renderFeed(url, title));
            }
        }
        renderEntries("1=1", new String[0]);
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
    private void fetch(String address) {
        io.execute(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
                conn.setConnectTimeout(10000); conn.setReadTimeout(15000);
                conn.setRequestProperty("User-Agent", "SipAndroid/0.1");
                try (InputStream stream = conn.getInputStream()) {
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
                        if (!link.startsWith("https://")) continue;
                        android.content.ContentValues entry = new android.content.ContentValues();
                        entry.put("url", link); entry.put("feed", address);
                        entry.put("title", value(item, "title"));
                        String body = value(item, "description");
                        if (body.isEmpty()) body = value(item, "summary");
                        if (body.isEmpty()) body = value(item, "content");
                        entry.put("body", Html.fromHtml(body, Html.FROM_HTML_MODE_COMPACT).toString());
                        db.insertWithOnConflict("entries", null, entry, SQLiteDatabase.CONFLICT_IGNORE);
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
    private void renderFeed(String url, String title) {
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
        db.execSQL("UPDATE entries SET read=1 WHERE url=?", new Object[]{url});
        content.removeAllViews();
        row("← 返回 " + section, "", () -> show(section));
        content.addView(text(title, 25)); content.addView(text(body, 17));
        row(saved ? "★ 取消收藏" : "☆ 收藏", "", () -> {
            db.execSQL("UPDATE entries SET saved=? WHERE url=?", new Object[]{saved ? 0 : 1, url});
            article(url, title, body, !saved);
        });
        row("在浏览器打开原文", url, () -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))));
    }
    private void renderBooks() {
        row("＋ 打开本地文本书籍", "通过系统文件选择器选择 TXT", () -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.setType("text/plain"); pick.addCategory(Intent.CATEGORY_OPENABLE);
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
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
                factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                NodeList outlines = factory.newDocumentBuilder().parse(input).getElementsByTagName("outline");
                int imported = 0;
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
                int total = imported;
                runOnUiThread(() -> { toast("已导入 " + total + " 个 HTTPS 订阅；点更新全部获取文章"); show("阅读"); });
            } catch (Exception error) { runOnUiThread(() -> toast("OPML 导入失败：" + error.getMessage())); }
        });
    }
    private void openBook(String location, String title) {
        io.execute(() -> {
            try (InputStream input = getContentResolver().openInputStream(Uri.parse(location))) {
                byte[] bytes = new byte[2_000_000]; int used = 0, n;
                while (used < bytes.length && (n = input.read(bytes, used, bytes.length - used)) > 0) used += n;
                String book = new String(bytes, 0, used, java.nio.charset.StandardCharsets.UTF_8);
                runOnUiThread(() -> { content.removeAllViews(); row("← 书库", "", () -> show("书库"));
                    content.addView(text(title, 24)); content.addView(text(book, 17));
                    if (book.length() == bytes.length) content.addView(text("已到预览上限（2 MB）", 14)); });
            } catch (Exception error) { runOnUiThread(() -> toast("无法打开书籍：" + error.getMessage())); }
        });
    }
    private void search() {
        EditText query = new EditText(this); query.setSingleLine(); query.setHint("搜索标题与正文"); content.addView(query);
        Button submit = new Button(this); submit.setText("搜索本机文章"); content.addView(submit);
        submit.setOnClickListener(v -> {
            while (content.getChildCount() > 2) content.removeViewAt(2);
            String pattern = "%" + query.getText().toString().replace("%", "\\%").replace("_", "\\_") + "%";
            renderEntries("(title LIKE ? ESCAPE '\\' OR body LIKE ? ESCAPE '\\')", new String[]{pattern, pattern});
        });
    }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    @Override protected void onDestroy() { io.shutdown(); db.close(); super.onDestroy(); }
}
