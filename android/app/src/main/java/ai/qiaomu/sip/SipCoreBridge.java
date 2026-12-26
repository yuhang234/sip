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
        public final long highlightCount;

        ParsedArticle(String id, String sourceId, String sourceName, String title, String summary,
                      String link, String image, String audioUrl, long publishedTs,
                      String contentHtml, boolean isRead, boolean isBookmarked, long highlightCount) {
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
            this.highlightCount = highlightCount;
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

    public static final class DictResult {
        public final String lemma;
        public final String ipa;
        public final String meaning;
        public final String tagLabel;

        DictResult(String lemma, String ipa, String meaning, String tagLabel) {
            this.lemma = lemma;
            this.ipa = ipa;
            this.meaning = meaning;
            this.tagLabel = tagLabel;
        }
    }

    public static final class VocabCard {
        public final String word;
        public final String context;
        public final String meaning;
        public final String ipa;
        public final String tag;
        public final long dueMs;
        public final int scheduledDays;
        public final int reps;
        public final int state;

        VocabCard(String word, String context, String meaning, String ipa, String tag,
                  long dueMs, int scheduledDays, int reps, int state) {
            this.word = word;
            this.context = context;
            this.meaning = meaning;
            this.ipa = ipa;
            this.tag = tag;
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

    public static final class BookEntry {
        public final String id;
        public final String uri;
        public final String title;
        public final String format;
        public final String status;
        public final double progressFraction;
        public final long lastPage;
        public final long totalPages;
        public final String currentChapter;
        public final long readingSeconds;
        public final long highlightCount;

        BookEntry(String id, String uri, String title, String format, String status,
                  double progressFraction, long lastPage, long totalPages,
                  String currentChapter, long readingSeconds, long highlightCount) {
            this.id = id;
            this.uri = uri;
            this.title = title;
            this.format = format;
            this.status = status;
            this.progressFraction = progressFraction;
            this.lastPage = lastPage;
            this.totalPages = totalPages;
            this.currentChapter = currentChapter;
            this.readingSeconds = readingSeconds;
            this.highlightCount = highlightCount;
        }
    }

    public static final class HighlightEntry {
        public final String id;
        public final String sourceKind;
        public final String sourceId;
        public final String sourceTitle;
        public final String sourceUrl;
        public final String quoteOrig;
        public final String note;
        public final String color;
        public final String timeLabel;
        public final long createdAt;

        HighlightEntry(String id, String sourceKind, String sourceId, String sourceTitle,
                       String sourceUrl, String quoteOrig, String note, String color,
                       String timeLabel, long createdAt) {
            this.id = id;
            this.sourceKind = sourceKind;
            this.sourceId = sourceId;
            this.sourceTitle = sourceTitle;
            this.sourceUrl = sourceUrl;
            this.quoteOrig = quoteOrig;
            this.note = note;
            this.color = color;
            this.timeLabel = timeLabel;
            this.createdAt = createdAt;
        }
    }

    public static final class ExtractedClip {
        public final String articleId;
        public final String title;
        public final String engine;
        public final String obsidianMarkdown;

        ExtractedClip(String articleId, String title, String engine, String obsidianMarkdown) {
            this.articleId = articleId;
            this.title = title;
            this.engine = engine;
            this.obsidianMarkdown = obsidianMarkdown;
        }
    }

    public static final class StatsSummary {
        public final double totalSeconds;
        public final double articleSeconds;
        public final double bookSeconds;
        public final double mediaSeconds;
        public final double vocabSeconds;
        public final long currentStreakDays;
        public final long bestStreakDays;
        public final int activeDaysCount;
        public final long articlesReadCount;
        public final long bookmarksCount;
        public final long booksTotalCount;
        public final long booksFinishedCount;
        public final long highlightsCount;
        public final long vocabTotalCount;
        public final long vocabDueCount;
        public final long vocabMasteredCount;

        StatsSummary(double totalSeconds, double articleSeconds, double bookSeconds,
                     double mediaSeconds, double vocabSeconds, long currentStreakDays,
                     long bestStreakDays, int activeDaysCount, long articlesReadCount,
                     long bookmarksCount, long booksTotalCount, long booksFinishedCount,
                     long highlightsCount, long vocabTotalCount, long vocabDueCount,
                     long vocabMasteredCount) {
            this.totalSeconds = totalSeconds;
            this.articleSeconds = articleSeconds;
            this.bookSeconds = bookSeconds;
            this.mediaSeconds = mediaSeconds;
            this.vocabSeconds = vocabSeconds;
            this.currentStreakDays = currentStreakDays;
            this.bestStreakDays = bestStreakDays;
            this.activeDaysCount = activeDaysCount;
            this.articlesReadCount = articlesReadCount;
            this.bookmarksCount = bookmarksCount;
            this.booksTotalCount = booksTotalCount;
            this.booksFinishedCount = booksFinishedCount;
            this.highlightsCount = highlightsCount;
            this.vocabTotalCount = vocabTotalCount;
            this.vocabDueCount = vocabDueCount;
            this.vocabMasteredCount = vocabMasteredCount;
        }
    }

    public static final class SyncMergeOutcome {
        public final int subscriptionsSynced;
        public final int readingStateSynced;
        public final int highlightsSynced;
        public final int vocabSynced;
        public final boolean settingsSynced;
        public final JSONObject mergedBundle;

        SyncMergeOutcome(int subscriptionsSynced, int readingStateSynced, int highlightsSynced,
                         int vocabSynced, boolean settingsSynced, JSONObject mergedBundle) {
            this.subscriptionsSynced = subscriptionsSynced;
            this.readingStateSynced = readingStateSynced;
            this.highlightsSynced = highlightsSynced;
            this.vocabSynced = vocabSynced;
            this.settingsSynced = settingsSynced;
            this.mergedBundle = mergedBundle;
        }
    }

    private static native String parseOpmlJson(String xml);
    private static native String exportOpmlJson();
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
    private static native String extractAndSaveWebClipJson(String url, String rawHtml, long nowMs);
    private static native String lookupDictJson(String word);
    private static native String upsertWordJson(String word, String context, String meaning, long nowMs);
    private static native String reviewWordJson(String word, int grade, long nowMs);
    private static native String listWordsJson();
    private static native String deleteWordJson(String word);
    private static native String exportWordsCsvJson();
    private static native String upsertBookJson(String uri, String title, String format, long nowMs);
    private static native String updateBookProgressJson(String bookId, double fraction, long page, long totalPages, String chapter, long addSeconds, long nowMs);
    private static native String listBooksJson();
    private static native String removeBookJson(String bookId);
    private static native String addHighlightJson(String sourceKind, String sourceId, String sourceTitle, String sourceUrl, String quoteOrig, String note, String color, String timeLabel, long nowMs);
    private static native String listHighlightsJson(String sourceKind, String sourceId);
    private static native String deleteHighlightJson(String highlightId, long nowMs);
    private static native String exportHighlightsMarkdownJson();
    private static native String recordHeartbeatJson(String modality, String itemId, String sourceId, String sourceTitle, String itemTitle, double seconds, long nowMs);
    private static native String getStatsOverviewJson(String range, long nowMs);
    private static native String exportSyncBundleJson(long nowMs);
    private static native String mergeRemoteSyncBundleJson(String remoteBundleJson, long nowMs);
    private static native String importLegacyJson(String payload, long nowMs);

    public static int importLegacy(String payload, long nowMs) throws Exception {
        JSONObject envelope = new JSONObject(importLegacyJson(payload, nowMs));
        if (!envelope.optBoolean("ok", false))
            throw new IllegalArgumentException(envelope.optString("error", "旧数据迁移失败"));
        return envelope.optInt("data", 0);
    }

    public static boolean initStore(String dbPath) {
        if (!NATIVE_LOADED) return false;
        if (storeReady) return true;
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

    private static String unwrapString(String json, String fallbackError) throws Exception {
        JSONObject envelope = new JSONObject(json);
        if (!envelope.optBoolean("ok", false)) {
            throw new IllegalArgumentException(envelope.optString("error", fallbackError));
        }
        return envelope.optString("data", "");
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
                item.optBoolean("isBookmarked", false),
                item.optLong("highlightCount", 0L));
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

    public static String exportOpmlFromStore() throws Exception {
        return unwrapString(exportOpmlJson(), "OPML 导出失败");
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

    public static ExtractedClip extractAndSaveWebClip(String url, String rawHtml, long nowMs) throws Exception {
        JSONObject data = unwrapObject(
                extractAndSaveWebClipJson(url, rawHtml, nowMs), "网页正文抽取失败");
        JSONObject ext = data.getJSONObject("extracted");
        return new ExtractedClip(
                data.optString("articleId", ""),
                ext.optString("title", url),
                ext.optString("engine", "dom-smoothie"),
                data.optString("obsidianMarkdown", ""));
    }

    public static DictResult lookupDict(String word) {
        if (!NATIVE_LOADED) return null;
        try {
            JSONObject envelope = new JSONObject(lookupDictJson(word));
            if (!envelope.optBoolean("ok", false) || envelope.isNull("data")) return null;
            JSONObject d = envelope.getJSONObject("data");
            return new DictResult(
                    d.optString("lemma", word),
                    d.optString("ipa", ""),
                    d.optString("meaning", ""),
                    d.optString("tagLabel", ""));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static VocabCard parseVocabCard(JSONObject row) throws Exception {
        JSONObject card = row.getJSONObject("card");
        return new VocabCard(
                row.optString("word", ""),
                row.optString("context", ""),
                row.optString("meaning", ""),
                row.optString("ipa", ""),
                row.optString("tag", ""),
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

    public static String exportWordsCsv() throws Exception {
        return unwrapString(exportWordsCsvJson(), "导出生词 CSV 失败");
    }

    private static BookEntry parseBook(JSONObject item) {
        return new BookEntry(
                item.optString("id", ""),
                item.optString("filePath", ""),
                item.optString("title", ""),
                item.optString("format", "txt"),
                item.optString("status", "unread"),
                item.optDouble("progressFraction", 0.0),
                item.optLong("lastPage", 1L),
                item.optLong("totalPages", 0L),
                item.optString("currentChapter", ""),
                item.optLong("readingSeconds", 0L),
                item.optLong("highlightCount", 0L));
    }

    public static BookEntry upsertBook(String uri, String title, String format, long nowMs) throws Exception {
        return parseBook(unwrapObject(upsertBookJson(uri, title, format, nowMs), "保存书籍失败"));
    }

    public static void updateBookProgress(String bookId, double fraction, long page,
                                          long totalPages, String chapter, long addSeconds, long nowMs) throws Exception {
        unwrapOk(updateBookProgressJson(bookId, fraction, page, totalPages, chapter == null ? "" : chapter, addSeconds, nowMs),
                "更新阅读进度失败");
    }

    public static List<BookEntry> listBooks() throws Exception {
        JSONArray arr = unwrapArray(listBooksJson(), "读取书架失败");
        List<BookEntry> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            out.add(parseBook(arr.getJSONObject(i)));
        }
        return out;
    }

    public static void removeBook(String bookId) throws Exception {
        unwrapOk(removeBookJson(bookId), "移除书籍失败");
    }

    private static HighlightEntry parseHighlight(JSONObject item) {
        return new HighlightEntry(
                item.optString("id", ""),
                item.optString("sourceKind", "article"),
                item.optString("sourceId", ""),
                item.optString("sourceTitle", ""),
                item.optString("sourceUrl", ""),
                item.optString("quoteOrig", ""),
                item.optString("note", ""),
                item.optString("color", "amber"),
                item.optString("timeLabel", ""),
                item.optLong("createdAt", 0L));
    }

    public static HighlightEntry addHighlight(String sourceKind, String sourceId, String sourceTitle,
                                              String sourceUrl, String quoteOrig, String note,
                                              String color, String timeLabel, long nowMs) throws Exception {
        return parseHighlight(unwrapObject(
                addHighlightJson(sourceKind, sourceId, sourceTitle, sourceUrl, quoteOrig, note, color, timeLabel, nowMs),
                "保存金句失败"));
    }

    public static List<HighlightEntry> listHighlights(String sourceKind, String sourceId) throws Exception {
        JSONArray arr = unwrapArray(
                listHighlightsJson(sourceKind == null ? "" : sourceKind, sourceId == null ? "" : sourceId),
                "读取金句失败");
        List<HighlightEntry> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            out.add(parseHighlight(arr.getJSONObject(i)));
        }
        return out;
    }

    public static void deleteHighlight(String highlightId, long nowMs) throws Exception {
        unwrapOk(deleteHighlightJson(highlightId, nowMs), "删除金句失败");
    }

    public static String exportHighlightsMarkdown() throws Exception {
        return unwrapString(exportHighlightsMarkdownJson(), "导出金句 Markdown 失败");
    }

    public static void recordHeartbeat(String modality, String itemId, String sourceId,
                                       String sourceTitle, String itemTitle, double seconds, long nowMs) {
        if (!isStoreReady()) return;
        try {
            recordHeartbeatJson(modality, itemId, sourceId == null ? "" : sourceId,
                    sourceTitle == null ? "" : sourceTitle, itemTitle == null ? "" : itemTitle, seconds, nowMs);
        } catch (Exception ignored) {
        }
    }

    public static StatsSummary getStatsOverview(String range, long nowMs) throws Exception {
        JSONObject d = unwrapObject(getStatsOverviewJson(range, nowMs), "读取学习统计失败");
        return new StatsSummary(
                d.optDouble("totalSeconds", 0.0),
                d.optDouble("articleSeconds", 0.0),
                d.optDouble("bookSeconds", 0.0),
                d.optDouble("mediaSeconds", 0.0),
                d.optDouble("vocabSeconds", 0.0),
                d.optLong("currentStreakDays", 0L),
                d.optLong("bestStreakDays", 0L),
                d.optInt("activeDaysCount", 0),
                d.optLong("articlesReadCount", 0L),
                d.optLong("bookmarksCount", 0L),
                d.optLong("booksTotalCount", 0L),
                d.optLong("booksFinishedCount", 0L),
                d.optLong("highlightsCount", 0L),
                d.optLong("vocabTotalCount", 0L),
                d.optLong("vocabDueCount", 0L),
                d.optLong("vocabMasteredCount", 0L));
    }

    public static JSONObject exportSyncBundle(long nowMs) throws Exception {
        return unwrapObject(exportSyncBundleJson(nowMs), "导出同步包失败");
    }

    public static SyncMergeOutcome mergeRemoteSyncBundle(String remoteBundleJson, long nowMs) throws Exception {
        JSONObject d = unwrapObject(mergeRemoteSyncBundleJson(remoteBundleJson, nowMs), "合并远端同步包失败");
        return new SyncMergeOutcome(
                d.optInt("subscriptionsSynced", 0),
                d.optInt("readingStateSynced", 0),
                d.optInt("highlightsSynced", 0),
                d.optInt("vocabSynced", 0),
                d.optBoolean("settingsSynced", false),
                d.getJSONObject("mergedBundle"));
    }
}
