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

    public static final class FeedItem {
        public final String id;
        public final String title;
        public final String url;
        public final String groupName;
        public final String siteUrl;
        public final long unreadCount;
        public final long articleCount;

        FeedItem(String id, String title, String url, String groupName,
                 String siteUrl, long unreadCount, long articleCount) {
            this.id = id;
            this.title = title;
            this.url = url;
            this.groupName = groupName;
            this.siteUrl = siteUrl;
            this.unreadCount = unreadCount;
            this.articleCount = articleCount;
        }
    }

    public static final class ParsedArticle {
        public final String id;
        public final String sourceId;
        public final String sourceName;
        public final String title;
        public final String summary;
        public final String link;
        public final String image;
        public final String audioUrl;
        public final long publishedTs;
        public final String contentHtml;
        public final boolean isRead;
        public final boolean isBookmarked;

        ParsedArticle(String id, String sourceId, String sourceName, String title, String summary,
                      String link, String image, String audioUrl, long publishedTs,
                      String contentHtml, boolean isRead, boolean isBookmarked) {
            this.id = id;
            this.sourceId = sourceId;
            this.sourceName = sourceName;
            this.title = title;
            this.summary = summary;
            this.link = link;
            this.image = image;
            this.audioUrl = audioUrl;
            this.publishedTs = publishedTs;
            this.contentHtml = contentHtml;
            this.isRead = isRead;
            this.isBookmarked = isBookmarked;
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

    public static final class SyncResult {
        public final String feedId;
        public final String title;
        public final int added;
        public final List<ParsedArticle> audioItems;

        SyncResult(String feedId, String title, int added, List<ParsedArticle> audioItems) {
            this.feedId = feedId;
            this.title = title;
            this.added = added;
            this.audioItems = audioItems;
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
    private static native String parseFeedXmlJson(String feedId, String feedUrl, String fallbackTitle, String xml);
    private static native String initStoreJson(String dbPath);
    private static native String upsertFeedAndArticlesJson(String feedUrl, String fallbackTitle, String groupName, String xml, long nowMs);
    private static native String importOpmlToStoreJson(String xml, long nowMs);
    private static native String listFeedsJson();
    private static native String removeFeedJson(String feedId);
    private static native String listArticlesJson(String sourceId, boolean bookmarkedOnly, int limit);
    private static native String searchArticlesJson(String query, int limit);
    private static native String markReadJson(String articleId, long nowMs);
    private static native String setBookmarkJson(String articleId, boolean bookmarked, long nowMs);
    private static native String saveClipJson(String url, String title, String body, long nowMs);
    private static native String upsertWordJson(String word, String context, String meaning, long nowMs);
    private static native String reviewWordJson(String word, int grade, long nowMs);
    private static native String listWordsJson();
    private static native String deleteWordJson(String word);
    private static native String importLegacyJson(String payload, long nowMs);

    public static int importLegacy(String payload, long nowMs) throws Exception {
        JSONObject envelope = new JSONObject(importLegacyJson(payload, nowMs));
        if (!envelope.optBoolean("ok", false))
            throw new IllegalArgumentException(envelope.optString("error", "旧数据迁移失败"));
        return envelope.optInt("data", 0);
    }

    public static boolean initStore(String dbPath) {
        if (!NATIVE_LOADED) return false;
        try {
            JSONObject envelope = new JSONObject(initStoreJson(dbPath));
            storeReady = envelope.optBoolean("ok", false);
            return storeReady;
        } catch (Exception ignored) {
            storeReady = false;
            return false;
        }
    }

    private static JSONObject unwrapObject(String json, String fallbackError) throws Exception {
        JSONObject envelope = new JSONObject(json);
        if (!envelope.optBoolean("ok", false)) {
            throw new IllegalArgumentException(envelope.optString("error", fallbackError));
        }
        return envelope.getJSONObject("data");
    }

    private static JSONArray unwrapArray(String json, String fallbackError) throws Exception {
        JSONObject envelope = new JSONObject(json);
        if (!envelope.optBoolean("ok", false)) {
            throw new IllegalArgumentException(envelope.optString("error", fallbackError));
        }
        return envelope.getJSONArray("data");
    }

    private static void unwrapOk(String json, String fallbackError) throws Exception {
        JSONObject envelope = new JSONObject(json);
        if (!envelope.optBoolean("ok", false)) {
            throw new IllegalArgumentException(envelope.optString("error", fallbackError));
        }
    }

    private static ParsedArticle parseArticle(JSONObject item) {
        return new ParsedArticle(
                item.optString("id", ""),
                item.optString("sourceId", ""),
                item.optString("sourceName", ""),
                item.optString("title", ""),
                item.optString("summary", ""),
                item.optString("link", ""),
                item.isNull("image") ? "" : item.optString("image", ""),
                item.isNull("audioUrl") ? "" : item.optString("audioUrl", ""),
                item.optLong("publishedTs", 0L),
                item.isNull("contentHtml") ? "" : item.optString("contentHtml", ""),
                item.optBoolean("isRead", false),
                item.optBoolean("isBookmarked", false));
    }

    public static List<OpmlEntry> parseOpml(String xml) throws Exception {
        JSONArray arr = unwrapArray(parseOpmlJson(xml), "OPML 解析失败");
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
        JSONObject data = unwrapObject(
                parseFeedXmlJson(feedId, feedUrl, fallbackTitle, xml), "Feed 解析失败");
        String title = data.optString("title", fallbackTitle);
        String siteUrl = data.isNull("siteUrl") ? "" : data.optString("siteUrl", "");
        JSONArray arr = data.getJSONArray("articles");
        List<ParsedArticle> articles = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            articles.add(parseArticle(arr.getJSONObject(i)));
        }
        return new ParsedFeed(title, siteUrl, articles);
    }

    public static SyncResult upsertFeedAndArticles(
            String feedUrl, String fallbackTitle, String groupName, String xml, long nowMs) throws Exception {
        JSONObject data = unwrapObject(
                upsertFeedAndArticlesJson(feedUrl, fallbackTitle, groupName, xml, nowMs),
                "同步订阅失败");
        JSONArray audioArr = data.getJSONArray("audioItems");
        List<ParsedArticle> audioItems = new ArrayList<>(audioArr.length());
        for (int i = 0; i < audioArr.length(); i++) {
            audioItems.add(parseArticle(audioArr.getJSONObject(i)));
        }
        return new SyncResult(
                data.optString("feedId", ""),
                data.optString("title", fallbackTitle),
                data.optInt("added", 0),
                audioItems);
    }

    public static int importOpmlToStore(String xml, long nowMs) throws Exception {
        JSONObject envelope = new JSONObject(importOpmlToStoreJson(xml, nowMs));
        if (!envelope.optBoolean("ok", false)) {
            throw new IllegalArgumentException(envelope.optString("error", "OPML 导入失败"));
        }
        return envelope.optInt("data", 0);
    }

    public static List<FeedItem> listFeeds() throws Exception {
        JSONArray arr = unwrapArray(listFeedsJson(), "读取订阅失败");
        List<FeedItem> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.getJSONObject(i);
            out.add(new FeedItem(
                    item.optString("id", ""),
                    item.optString("title", ""),
                    item.optString("url", ""),
                    item.optString("groupName", ""),
                    item.isNull("siteUrl") ? "" : item.optString("siteUrl", ""),
                    item.optLong("unreadCount", 0L),
                    item.optLong("articleCount", 0L)));
        }
        return out;
    }

    public static void removeFeed(String feedId) throws Exception {
        unwrapOk(removeFeedJson(feedId), "移除订阅失败");
    }

    public static List<ParsedArticle> listArticles(
            String sourceId, boolean bookmarkedOnly, int limit) throws Exception {
        JSONArray arr = unwrapArray(
                listArticlesJson(sourceId == null ? "" : sourceId, bookmarkedOnly, limit),
                "读取文章失败");
        List<ParsedArticle> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            out.add(parseArticle(arr.getJSONObject(i)));
        }
        return out;
    }

    public static List<ParsedArticle> searchArticles(String query, int limit) throws Exception {
        JSONArray arr = unwrapArray(searchArticlesJson(query, limit), "搜索失败");
        List<ParsedArticle> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            out.add(parseArticle(arr.getJSONObject(i)));
        }
        return out;
    }

    public static void markRead(String articleId, long nowMs) throws Exception {
        unwrapOk(markReadJson(articleId, nowMs), "标记已读失败");
    }

    public static void setBookmark(String articleId, boolean bookmarked, long nowMs) throws Exception {
        unwrapOk(setBookmarkJson(articleId, bookmarked, nowMs), "收藏操作失败");
    }

    public static void saveClip(String url, String title, String body, long nowMs) throws Exception {
        unwrapOk(saveClipJson(url, title, body, nowMs), "保存剪藏失败");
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
        return parseVocabCard(unwrapObject(upsertWordJson(word, context, meaning, nowMs), "保存生词失败"));
    }

    public static VocabCard reviewWord(String word, int grade, long nowMs) throws Exception {
        return parseVocabCard(unwrapObject(reviewWordJson(word, grade, nowMs), "复习评分失败"));
    }

    public static List<VocabCard> listWords() throws Exception {
        JSONArray arr = unwrapArray(listWordsJson(), "读取生词本失败");
        List<VocabCard> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            out.add(parseVocabCard(arr.getJSONObject(i)));
        }
        return out;
    }

    public static void deleteWord(String word) throws Exception {
        unwrapOk(deleteWordJson(word), "删除生词失败");
    }
}
