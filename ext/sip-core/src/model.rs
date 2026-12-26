//! Cross-platform RSS/article domain models shared by Sip desktop and Android.
use serde::{Deserialize, Serialize};

pub const FEATURED_WECHAT_IDS: &[&str] = &[
    "wechat-qiaomu",
    "wechat-agentju",
    "wechat-cyberzen",
    "wechat-kazike",
    "wechat-latepost",
    "wechat-xinzhiyuan",
    "wechat-elsewhere",
    "wechat-zangai",
    "wechat-bestblogs-1c3e3571b1627d23ee9c64521a0b0a41d3fe2987",
    "wechat-bestblogs-9645a69180041ff935c458753174fa8bc2061295",
];

pub fn default_qiaomu_subscribed(id: &str, divider: &str) -> bool {
    if divider != "微信公众号" {
        return true;
    }
    FEATURED_WECHAT_IDS.contains(&id)
}

fn default_true() -> bool {
    true
}

fn default_feed_kind() -> String {
    "rss".to_string()
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct QiaomuSource {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub original_name: String,
    #[serde(default)]
    pub custom_name: String,
    #[serde(default)]
    pub group_name: String,
    pub category: String,
    #[serde(default)]
    pub description: String,
    pub site_url: Option<String>,
    pub enabled: bool,
    #[serde(default = "default_true")]
    pub subscribed: bool,
    pub divider: String,
    #[serde(default)]
    pub unread_count: i64,
    #[serde(default)]
    pub latest_published_ts: i64,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct PersonalFeed {
    pub id: String,
    pub title: String,
    pub url: String,
    pub group_name: String,
    pub site_url: Option<String>,
    pub updated_at: i64,
    pub last_error: Option<String>,
    pub unread_count: i64,
    #[serde(default = "default_feed_kind")]
    pub feed_kind: String,
    #[serde(default)]
    pub platform: String,
    #[serde(default)]
    pub handle: String,
    #[serde(default)]
    pub avatar_url: Option<String>,
    #[serde(default)]
    pub created_at: i64,
    #[serde(default)]
    pub article_count: i64,
    #[serde(default)]
    pub latest_published_ts: i64,
}

impl Default for PersonalFeed {
    fn default() -> Self {
        Self {
            id: String::new(),
            title: String::new(),
            url: String::new(),
            group_name: String::new(),
            site_url: None,
            updated_at: 0,
            last_error: None,
            unread_count: 0,
            feed_kind: default_feed_kind(),
            platform: String::new(),
            handle: String::new(),
            avatar_url: None,
            created_at: 0,
            article_count: 0,
            latest_published_ts: 0,
        }
    }
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct RssArticle {
    pub id: String,
    pub source_id: String,
    pub source_name: String,
    /// "qiaomu" | "personal" | "obsidian"
    pub origin: String,
    pub title: String,
    pub title_zh: Option<String>,
    pub summary: String,
    pub link: String,
    pub image: Option<String>,
    pub audio_url: Option<String>,
    pub video_url: Option<String>,
    pub published: Option<String>,
    pub published_ts: i64,
    pub content_html: Option<String>,
    pub rewrite_title: Option<String>,
    pub rewrite_body: Option<String>,
    pub translation_md: Option<String>,
    pub is_read: bool,
    pub is_bookmarked: bool,
    pub has_rewrite: bool,
    pub has_translation: bool,
    #[serde(default)]
    pub local_path: Option<String>,
    #[serde(default)]
    pub labels: Vec<String>,
    #[serde(default)]
    pub doc_note: Option<String>,
    #[serde(default)]
    pub triage_status: String,
    #[serde(default)]
    pub reading_minutes: i32,
    #[serde(default)]
    pub highlight_count: i64,
    #[serde(default)]
    pub social_meta_json: Option<String>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq)]
#[serde(default, rename_all = "camelCase")]
pub struct BookItem {
    pub id: String,
    pub file_path: String,
    pub file_name: String,
    pub format: String,
    pub file_size: i64,
    pub file_hash: String,
    pub title: String,
    pub author: String,
    pub language: String,
    pub cover_path: Option<String>,
    /// "unread" | "reading" | "finished"
    pub status: String,
    pub progress_fraction: f64,
    pub last_cfi: String,
    pub last_page: i64,
    pub total_pages: i64,
    pub current_chapter: String,
    pub reading_seconds: i64,
    pub is_starter: bool,
    pub starter_id: Option<String>,
    pub linked_only: bool,
    pub source_tag: String,
    pub added_at: i64,
    pub last_read_at: i64,
    #[serde(default)]
    pub highlight_count: i64,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub tags: String,
    #[serde(default)]
    pub publisher: String,
    #[serde(default)]
    pub isbn: String,
    #[serde(default)]
    pub rating: f64,
    #[serde(default)]
    pub audio_path: String,
    #[serde(default)]
    pub sync_status: String,
    #[serde(default)]
    pub remote_path: String,
    #[serde(default)]
    pub meta_updated_at: i64,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq)]
#[serde(default, rename_all = "camelCase")]
pub struct BookBookmark {
    pub id: String,
    pub book_id: String,
    pub label: String,
    pub cfi: String,
    pub page: i64,
    pub fraction: f64,
    pub chapter: String,
    pub created_at: i64,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq)]
#[serde(default, rename_all = "camelCase")]
pub struct HighlightItem {
    pub id: String,
    /// "article" | "media" | "book" | "obsidian" | "web_clip" | "weread"
    pub source_kind: String,
    pub source_id: String,
    pub source_title: String,
    pub source_author: String,
    pub source_url: String,
    pub quote_orig: String,
    pub quote_zh: String,
    pub note: String,
    pub time_label: String,
    pub timestamp_sec: Option<f64>,
    pub created_at: i64,
    #[serde(default)]
    pub color: String,
    #[serde(default)]
    pub tags: Vec<String>,
    #[serde(default)]
    pub anchor_json: String,
    #[serde(default)]
    pub position_order: f64,
    #[serde(default)]
    pub external_id: String,
}

pub fn supported_book_format(ext: &str) -> Option<&'static str> {
    match ext.trim().trim_start_matches('.').to_ascii_lowercase().as_str() {
        "epub" => Some("epub"),
        "pdf" => Some("pdf"),
        "mobi" => Some("mobi"),
        "azw" => Some("azw"),
        "azw3" => Some("azw3"),
        "fb2" => Some("fb2"),
        "fbz" => Some("fbz"),
        "cbz" => Some("cbz"),
        "md" | "markdown" => Some("md"),
        "txt" => Some("txt"),
        "html" | "htm" => Some("html"),
        _ => None,
    }
}

pub fn normalize_highlight_color(raw: &str) -> &'static str {
    match raw.trim().to_ascii_lowercase().as_str() {
        "rose" | "red" | "pink" | "coral" | "crimson" | "柔红" | "柔粉" | "红色" | "红" => "rose",
        "violet" | "purple" | "lavender" | "plum" | "淡紫" | "紫色" | "紫" => "violet",
        "sky" | "blue" | "cyan" | "indigo" | "晴蓝" | "蓝色" | "蓝" => "sky",
        "emerald" | "green" | "olive" | "sage" | "mint" | "浅翠" | "绿色" | "绿" => "emerald",
        _ => "amber",
    }
}

fn parse_note_color_prefix(s: &str) -> Option<(&'static str, &str)> {
    let trimmed = s.trim_start();
    if !trimmed.starts_with('[') {
        return None;
    }
    let end = trimmed.find(']')?;
    let inner = trimmed[1..end].trim();
    let rest = trimmed[end + 1..].trim_start();
    if let Some(code) = inner.strip_prefix("color:") {
        return Some((normalize_highlight_color(code), rest));
    }
    match inner {
        "暖黄" | "黄色" | "黄" => Some(("amber", rest)),
        "柔红" | "柔粉" | "红色" | "红" => Some(("rose", rest)),
        "淡紫" | "紫色" | "紫" => Some(("violet", rest)),
        "晴蓝" | "蓝色" | "蓝" => Some(("sky", rest)),
        "浅翠" | "绿色" | "绿" => Some(("emerald", rest)),
        _ => None,
    }
}

pub fn clean_highlight_color_and_note(raw_color: &str, raw_note: &str) -> (&'static str, String) {
    let mut rest = raw_note.trim();
    let mut inferred: Option<&'static str> = None;
    while let Some((col, next)) = parse_note_color_prefix(rest) {
        if inferred.is_none() {
            inferred = Some(col);
        }
        rest = next;
    }
    let explicit = raw_color.trim();
    let final_color = if !explicit.is_empty()
        && !(explicit.eq_ignore_ascii_case("amber") && inferred.is_some())
    {
        normalize_highlight_color(explicit)
    } else if let Some(col) = inferred {
        col
    } else {
        normalize_highlight_color(explicit)
    };
    (final_color, rest.trim().to_string())
}
