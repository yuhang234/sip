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
