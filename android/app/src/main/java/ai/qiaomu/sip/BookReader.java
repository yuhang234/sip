package ai.qiaomu.sip;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.text.Html;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** Local PDF raster pages and EPUB chapter text, synced with shared `sip-core` book progress and highlights. */
final class BookReader {
    private final Activity activity;
    private final LinearLayout view;
    private final Runnable back;
    private final SipAppearance.Palette palette;
    private PdfRenderer pdf;
    private ParcelFileDescriptor descriptor;
    private String bookId;
    private String bookTitle;
    private String pdfKey;
    private String epubKey;
    private WebView chapterView;
    private long openedAtMs;

    BookReader(Activity activity, LinearLayout view, Runnable back,
               SipAppearance.Palette palette, String bookId, String bookTitle) {
        this.activity = activity;
        this.view = view;
        this.back = back;
        this.palette = palette;
        this.bookId = bookId == null ? "" : bookId;
        this.bookTitle = bookTitle == null ? "本地书籍" : bookTitle;
        this.openedAtMs = System.currentTimeMillis();
    }

    private void button(String label, Runnable action) {
        Button button = new Button(activity);
        button.setText(label);
        button.setOnClickListener(v -> action.run());
        view.addView(button);
    }

    private void caption(String label) {
        TextView text = new TextView(activity);
        text.setText(label);
        text.setTextSize(18);
        text.setTextColor(palette.ink);
        text.setPadding(18, 18, 18, 18);
        text.setTextIsSelectable(true);
        view.addView(text);
    }

    private long flushElapsedSeconds() {
        long now = System.currentTimeMillis();
        long secs = Math.max(0L, Math.min(600L, (now - openedAtMs) / 1000L));
        openedAtMs = now;
        return secs;
    }

    private void syncCoreProgress(double fraction, long page, long totalPages, String chapter) {
        if (!SipCoreBridge.isStoreReady() || bookId.isEmpty()) return;
        long addSecs = flushElapsedSeconds();
        try {
            SipCoreBridge.updateBookProgress(
                    bookId, fraction, page, totalPages, chapter, addSecs, System.currentTimeMillis());
        } catch (Exception ignored) {
        }
    }

    void openPdf(Uri uri) throws Exception {
        pdfKey = uri.toString();
        descriptor = activity.getContentResolver().openFileDescriptor(uri, "r");
        if (descriptor == null) throw new IllegalArgumentException("文件不存在");
        pdf = new PdfRenderer(descriptor);
        int saved = activity.getPreferences(Activity.MODE_PRIVATE).getInt(pdfKey + "#position", 0);
        page(Math.max(0, Math.min(saved, pdf.getPageCount() - 1)));
    }

    void close() {
        if (chapterView != null) {
            chapterView.destroy();
            chapterView = null;
        }
        try { if (pdf != null) pdf.close(); } catch (Exception ignored) {}
        try { if (descriptor != null) descriptor.close(); } catch (Exception ignored) {}
    }

    private void page(int number) {
        activity.getPreferences(Activity.MODE_PRIVATE).edit().putInt(pdfKey + "#position", number).apply();
        int total = pdf.getPageCount();
        double frac = total > 0 ? (double) (number + 1) / (double) total : 0.0;
        syncCoreProgress(frac, number + 1L, total, "第 " + (number + 1) + " 页");

        view.removeAllViews();
        button("← 书库", () -> { close(); back.run(); });
        caption(bookTitle + " · 第 " + (number + 1) + " / " + total + " 页");
        try (PdfRenderer.Page page = pdf.openPage(number)) {
            int width = Math.min(1600, Math.max(480, activity.getResources().getDisplayMetrics().widthPixels));
            int height = Math.max(1, width * page.getHeight() / page.getWidth());
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(Color.WHITE);
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            ImageView image = new ImageView(activity);
            image.setImageBitmap(bitmap);
            image.setAdjustViewBounds(true);
            view.addView(image, new LinearLayout.LayoutParams(-1, -2));
        }
        if (number > 0) button("上一页", () -> page(number - 1));
        if (number + 1 < total) button("下一页", () -> page(number + 1));

        String key = pdfKey + "#page=" + number;
        String note = activity.getPreferences(Activity.MODE_PRIVATE).getString(key, "");
        if (!note.isEmpty()) caption("页注：" + note);
        button("记录页注与金句", () -> promptBookHighlight("第 " + (number + 1) + " 页", note, savedNote -> {
            activity.getPreferences(Activity.MODE_PRIVATE).edit().putString(key, savedNote).apply();
            page(number);
        }));
    }

    private interface NoteSavedCallback {
        void onSaved(String note);
    }

    private void promptBookHighlight(String posLabel, String defaultNote, NoteSavedCallback cb) {
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(24, 16, 24, 16);
        EditText quoteInput = new EditText(activity);
        quoteInput.setHint("摘录原文金句（可选）");
        EditText noteInput = new EditText(activity);
        noteInput.setHint("思考批注");
        noteInput.setText(defaultNote);
        form.addView(quoteInput);
        form.addView(noteInput);

        new AlertDialog.Builder(activity)
                .setTitle(bookTitle + " · " + posLabel)
                .setView(form)
                .setPositiveButton("保存", (dialog, which) -> {
                    String q = quoteInput.getText().toString().trim();
                    String n = noteInput.getText().toString().trim();
                    if (SipCoreBridge.isStoreReady() && (!q.isEmpty() || !n.isEmpty())) {
                        try {
                            SipCoreBridge.addHighlight(
                                    "book",
                                    bookId.isEmpty() ? pdfKey : bookId,
                                    bookTitle,
                                    "",
                                    q,
                                    n,
                                    "amber",
                                    posLabel,
                                    System.currentTimeMillis());
                            Toast.makeText(activity, "已同步至共享金句笔记库", Toast.LENGTH_SHORT).show();
                        } catch (Exception ignored) {
                        }
                    }
                    if (cb != null) cb.onSaved(n);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    static final class Epub {
        final ArrayList<String> names = new ArrayList<>();
        final ArrayList<String> bodies = new ArrayList<>();
    }

    static Epub loadEpub(Activity activity, Uri uri) throws Exception {
        Map<String, byte[]> files = new HashMap<>();
        long total = 0;
        try (InputStream source = activity.getContentResolver().openInputStream(uri);
             ZipInputStream zip = new ZipInputStream(source)) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                if (entry.getSize() > 4_000_000) throw new IllegalArgumentException("章节过大");
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                int n;
                while ((n = zip.read(buffer)) != -1) {
                    total += n;
                    if (total > 30_000_000 || output.size() + n > 4_000_000)
                        throw new IllegalArgumentException("EPUB 超出 30 MB 解压上限");
                    output.write(buffer, 0, n);
                }
                files.put(entry.getName(), output.toByteArray());
            }
        }
        Document container = xml(files.get("META-INF/container.xml"));
        Element rootfile = (Element) container.getElementsByTagName("rootfile").item(0);
        if (rootfile == null) throw new IllegalArgumentException("缺少 EPUB 目录");
        String opf = rootfile.getAttribute("full-path");
        Document packageXml = xml(files.get(opf));
        Map<String, String> hrefs = new HashMap<>();
        NodeList items = packageXml.getElementsByTagName("item");
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            hrefs.put(item.getAttribute("id"), item.getAttribute("href"));
        }
        String base = opf.contains("/") ? opf.substring(0, opf.lastIndexOf('/') + 1) : "";
        Epub book = new Epub();
        NodeList spine = packageXml.getElementsByTagName("itemref");
        for (int i = 0; i < spine.getLength(); i++) {
            Element item = (Element) spine.item(i);
            String href = hrefs.get(item.getAttribute("idref"));
            if (href == null || !href.toLowerCase(Locale.ROOT).matches(".*\\.(xhtml|html|htm)(#.*)?")) continue;
            String path = java.net.URLDecoder.decode(href.split("#", 2)[0], "UTF-8");
            String joined = java.nio.file.Paths.get(base, path).normalize().toString().replace('\\', '/');
            byte[] chapter = files.get(joined);
            if (chapter == null) continue;
            String markup = new String(chapter, java.nio.charset.StandardCharsets.UTF_8);
            markup = markup.replaceAll("(?is)<(script|style|svg|iframe)\\b[^>]*>.*?</\\1>", "");
            String plain = Html.fromHtml(markup, Html.FROM_HTML_MODE_COMPACT).toString().trim();
            if (!plain.isEmpty()) {
                java.util.regex.Matcher images = java.util.regex.Pattern.compile("(?i)(<img\\b[^>]*?src\\s*=\\s*['\"])([^'\"]+)(['\"])").matcher(markup);
                StringBuffer html = new StringBuffer();
                while (images.find()) {
                    String src = images.group(2).split("#", 2)[0];
                    String folder = joined.contains("/") ? joined.substring(0, joined.lastIndexOf('/') + 1) : "";
                    String imagePath = java.nio.file.Paths.get(folder, src).normalize().toString().replace('\\', '/');
                    byte[] bytes = files.get(imagePath);
                    String replacement = images.group();
                    if (bytes != null && bytes.length < 2_000_000 && imagePath.matches("(?i).*\\.(png|jpg|jpeg|gif|webp)")) {
                        String mime = imagePath.toLowerCase(Locale.ROOT).endsWith(".png") ? "image/png" :
                                imagePath.toLowerCase(Locale.ROOT).endsWith(".gif") ? "image/gif" :
                                imagePath.toLowerCase(Locale.ROOT).endsWith(".webp") ? "image/webp" : "image/jpeg";
                        replacement = images.group(1) + "data:" + mime + ";base64," +
                                android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP) + images.group(3);
                    }
                    images.appendReplacement(html, java.util.regex.Matcher.quoteReplacement(replacement));
                }
                images.appendTail(html);
                book.names.add("第 " + (book.names.size() + 1) + " 章");
                book.bodies.add(html.toString());
            }
        }
        if (book.bodies.isEmpty()) throw new IllegalArgumentException("未找到可阅读的章节");
        return book;
    }

    private static Document xml(byte[] bytes) throws Exception {
        if (bytes == null) throw new IllegalArgumentException("EPUB 缺少必要文件");
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        return factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(bytes));
    }

    void openEpub(Epub book, String key) {
        epubKey = key;
        int saved = activity.getPreferences(Activity.MODE_PRIVATE).getInt(key + "#position", 0);
        showEpub(book, Math.max(0, Math.min(saved, book.bodies.size() - 1)));
    }

    private void showEpub(Epub book, int index) {
        activity.getPreferences(Activity.MODE_PRIVATE).edit().putInt(epubKey + "#position", index).apply();
        int total = book.bodies.size();
        String chapterLabel = book.names.get(index);
        double frac = total > 0 ? (double) (index + 1) / (double) total : 0.0;
        syncCoreProgress(frac, index + 1L, total, chapterLabel);

        if (chapterView != null) chapterView.destroy();
        view.removeAllViews();
        button("← 书库", () -> { close(); back.run(); });
        caption(bookTitle + " · " + chapterLabel + " / " + total);

        String bgHex = String.format(Locale.ROOT, "#%06X", (0xFFFFFF & palette.paper));
        String fgHex = String.format(Locale.ROOT, "#%06X", (0xFFFFFF & palette.ink));

        WebView chapter = new WebView(activity);
        chapterView = chapter;
        chapter.getSettings().setJavaScriptEnabled(false);
        chapter.getSettings().setBlockNetworkLoads(true);
        chapter.getSettings().setAllowFileAccess(false);
        chapter.getSettings().setAllowContentAccess(false);
        String html = "<meta name='viewport' content='width=device-width,initial-scale=1'>" +
                "<style>body{font:18px/1.8 sans-serif;color:" + fgHex + ";background:" + bgHex + ";padding:12px}img,svg{max-width:100%;height:auto}</style>" +
                book.bodies.get(index);
        chapter.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
        view.addView(chapter, new LinearLayout.LayoutParams(-1, (int) (500 * activity.getResources().getDisplayMetrics().density)));
        button("摘录本章金句与批注", () -> promptBookHighlight(chapterLabel, "", null));
        if (index > 0) button("上一章", () -> showEpub(book, index - 1));
        if (index + 1 < total) button("下一章", () -> showEpub(book, index + 1));
    }
}
