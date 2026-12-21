package ai.qiaomu.sip;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** JNI bridge to the shared Rust `sip-core` library. */
public final class SipCoreBridge {
    private static final boolean NATIVE_LOADED;
    private static volatile boolean storeReady;

    static {
        boolean loaded = false;
        try {
            System.loadLibrary("sip_core");
            loaded = true;
        } catch (UnsatisfiedLinkError ignored) {
        }
        NATIVE_LOADED = loaded;
    }

    public static boolean isNativeLoaded() {
        return NATIVE_LOADED;
    }

    public static boolean isStoreReady() {
        return NATIVE_LOADED && storeReady;
    }

    public static final class OpmlEntry {
        public final String title;
        public final String url;
        public final String groupName;
        public final String siteUrl;

        OpmlEntry(String title, String url, String groupName, String siteUrl) {
            this.title = title;
            this.url = url;
            this.groupName = groupName;
            this.siteUrl = siteUrl;
        }
    }

    public static final class ParsedArticle {
        public final String id;
        public final String title;
        public final String summary;
        public final String link;
        public final String image;
        public final String audioUrl;
        public final long publishedTs;
        public final String contentHtml;

        ParsedArticle(String id, String title, String summary, String link,
                      String image, String audioUrl, long publishedTs, String contentHtml) {
            this.id = id;
            this.title = title;
            this.summary = summary;
            this.link = link;
            this.image = image;
            this.audioUrl = audioUrl;
            this.publishedTs = publishedTs;
            this.contentHtml = contentHtml;
        }
    }

    public static final class ParsedFeed {
        public final String title;
        public final String siteUrl;
        public final List<ParsedArticle> articles;

        ParsedFeed(String title, String siteUrl, List<ParsedArticle> articles) {
            this.title = title;
            this.siteUrl = siteUrl;
            this.articles = articles;
        }
    }

    public static final class VocabCard {
        public final String word;
        public final String context;
        public final String meaning;
        public final long dueMs;
        public final int scheduledDays;
        public final int reps;
        public final int state;

        VocabCard(String word, String context, String meaning, long dueMs,
                  int scheduledDays, int reps, int state) {
            this.word = word;
            this.context = context;
            this.meaning = meaning;
            this.dueMs = dueMs;
            this.scheduledDays = scheduledDays;
            this.reps = reps;
            this.state = state;
        }

        public String stateLabel() {
            switch (state) {
                case 0: return "新词";
                case 1: return "学习中";
                case 2: return scheduledDays >= 21 ? "已掌握" : "复习中";
                case 3: return "重学中";
                default: return "待复习";
            }
        }
    }

    private static native String parseOpmlJson(String xml);

    private static native String parseFeedXmlJson(
            String feedId, String feedUrl, String fallbackTitle, String xml);

    private static native String initStoreJson(String dbPath);

    private static native String upsertWordJson(
            String word, String context, String meaning, long nowMs);

    private static native String reviewWordJson(String word, int grade, long nowMs);

    private static native String listWordsJson();

    private static native String deleteWordJson(String word);

    public static boolean initStore(String dbPath) {
        if (!NATIVE_LOADED) return false;
        try {
            JSONObject envelope = new JSONObject(initStoreJson(dbPath));
            storeReady = envelope.optBoolean("ok", false);
            return storeReady;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static List<OpmlEntry> parseOpml(String xml) throws Exception {
        if (!NATIVE_LOADED) {
            throw new IllegalStateException("sip_core 原生共享库未加载");
        }
        JSONObject envelope = new JSONObject(parseOpmlJson(xml));
        if (!envelope.optBoolean("ok", false)) {
            throw new IllegalArgumentException(envelope.optString("error", "OPML 解析失败"));
        }
        JSONArray arr = envelope.getJSONArray("data");
        List<OpmlEntry> entries = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.getJSONObject(i);
            entries.add(new OpmlEntry(
                    item.optString("title", ""),
                    item.optString("url", ""),
                    item.optString("groupName", ""),
                    item.isNull("siteUrl") ? "" : item.optString("siteUrl", "")));
        }
        return entries;
    }

    public static ParsedFeed parseFeedXml(
            String feedId, String feedUrl, String fallbackTitle, String xml) throws Exception {
        if (!NATIVE_LOADED) {
            throw new IllegalStateException("sip_core 原生共享库未加载");
        }
        JSONObject envelope = new JSONObject(
                parseFeedXmlJson(feedId, feedUrl, fallbackTitle, xml));
        if (!envelope.optBoolean("ok", false)) {
            throw new IllegalArgumentException(envelope.optString("error", "Feed 解析失败"));
        }
        JSONObject data = envelope.getJSONObject("data");
        String title = data.optString("title", fallbackTitle);
        String siteUrl = data.isNull("siteUrl") ? "" : data.optString("siteUrl", "");
        JSONArray arr = data.getJSONArray("articles");
        List<ParsedArticle> articles = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.getJSONObject(i);
            articles.add(new ParsedArticle(
                    item.optString("id", ""),
                    item.optString("title", ""),
                    item.optString("summary", ""),
                    item.optString("link", ""),
                    item.isNull("image") ? "" : item.optString("image", ""),
                    item.isNull("audioUrl") ? "" : item.optString("audioUrl", ""),
                    item.optLong("publishedTs", 0L),
                    item.isNull("contentHtml") ? "" : item.optString("contentHtml", "")));
        }
        return new ParsedFeed(title, siteUrl, articles);
    }

    private static VocabCard parseVocabCard(JSONObject row) throws Exception {
        JSONObject card = row.getJSONObject("card");
        return new VocabCard(
                row.optString("word", ""),
                row.optString("context", ""),
                row.optString("meaning", ""),
                card.optLong("due", 0L),
                card.optInt("scheduled_days", 0),
                card.optInt("reps", 0),
                card.optInt("state", 0));
    }

    public static VocabCard upsertWord(String word, String context, String meaning, long nowMs) throws Exception {
        JSONObject envelope = new JSONObject(upsertWordJson(word, context, meaning, nowMs));
        if (!envelope.optBoolean("ok", false)) {
            throw new IllegalArgumentException(envelope.optString("error", "保存生词失败"));
        }
        return parseVocabCard(envelope.getJSONObject("data"));
    }

    public static VocabCard reviewWord(String word, int grade, long nowMs) throws Exception {
        JSONObject envelope = new JSONObject(reviewWordJson(word, grade, nowMs));
        if (!envelope.optBoolean("ok", false)) {
            throw new IllegalArgumentException(envelope.optString("error", "复习评分失败"));
        }
        return parseVocabCard(envelope.getJSONObject("data"));
    }

    public static List<VocabCard> listWords() throws Exception {
        JSONObject envelope = new JSONObject(listWordsJson());
        if (!envelope.optBoolean("ok", false)) {
            throw new IllegalArgumentException(envelope.optString("error", "读取生词本失败"));
        }
        JSONArray arr = envelope.getJSONArray("data");
        List<VocabCard> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            out.add(parseVocabCard(arr.getJSONObject(i)));
        }
        return out;
    }

    public static void deleteWord(String word) throws Exception {
        JSONObject envelope = new JSONObject(deleteWordJson(word));
        if (!envelope.optBoolean("ok", false)) {
            throw new IllegalArgumentException(envelope.optString("error", "删除生词失败"));
        }
    }
}
