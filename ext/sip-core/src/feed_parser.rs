//! Shared RSS 2.0, Atom 1.0, and RSS 1.0/RDF XML parser for Sip desktop and Android.
use crate::model::RssArticle;
use anyhow::{anyhow, Result};
use once_cell::sync::Lazy;
use regex::Regex;
use sha2::{Digest, Sha256};

pub fn sha256_short(input: &str) -> String {
    let mut hasher = Sha256::new();
    hasher.update(input.as_bytes());
    let out = hex::encode(hasher.finalize());
    out[..16].to_string()
}

pub fn parse_timestamp_ms(s: Option<&str>) -> i64 {
    let Some(raw) = s.map(str::trim).filter(|v| !v.is_empty()) else {
        return 0;
    };
    if let Ok(dt) = chrono::DateTime::parse_from_rfc3339(raw) {
        return dt.timestamp_millis();
    }
    if let Ok(dt) = chrono::DateTime::parse_from_rfc2822(raw) {
        return dt.timestamp_millis();
    }
    if let Ok(nd) = chrono::NaiveDateTime::parse_from_str(raw, "%Y-%m-%d %H:%M:%S") {
        return nd.and_utc().timestamp_millis();
    }
    if let Ok(d) = chrono::NaiveDate::parse_from_str(raw, "%Y-%m-%d") {
        if let Some(dt) = d.and_hms_opt(0, 0, 0) {
            return dt.and_utc().timestamp_millis();
        }
    }
    0
}

pub fn strip_html_summary(html: &str, max_chars: usize) -> String {
    static SCRIPT_RE: Lazy<Regex> =
        Lazy::new(|| Regex::new(r"(?is)<script[^>]*>.*?</script>").unwrap());
    static STYLE_RE: Lazy<Regex> =
        Lazy::new(|| Regex::new(r"(?is)<style[^>]*>.*?</style>").unwrap());
    static TAG_RE: Lazy<Regex> = Lazy::new(|| Regex::new(r"<[^>]+>").unwrap());

    let no_script = SCRIPT_RE.replace_all(html, " ");
    let no_style = STYLE_RE.replace_all(&no_script, " ");
    let stripped = TAG_RE.replace_all(&no_style, " ");
    let decoded = stripped
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'");
    let collapsed = decoded.split_whitespace().collect::<Vec<_>>().join(" ");
    collapsed.chars().take(max_chars).collect()
}

fn extract_first_image(html: &str) -> Option<String> {
    let re = Regex::new(r#"(?i)<img[^>]+src=["'](https?://[^"']+)["']"#).ok()?;
    re.captures(html)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().to_string())
}

fn plain_text_to_paragraphs_html(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.contains("<p")
        || trimmed.contains("<div")
        || trimmed.contains("<br")
        || trimmed.contains("<ul")
        || trimmed.contains("<ol")
        || trimmed.contains("<figure")
    {
        return trimmed.to_string();
    }
    trimmed
        .split('\n')
        .map(str::trim)
        .filter(|line| !line.is_empty())
        .map(|line| {
            let escaped = line
                .replace('&', "&amp;")
                .replace('<', "&lt;")
                .replace('>', "&gt;");
            format!("<p>{escaped}</p>")
        })
        .collect::<Vec<_>>()
        .join("\n")
}

/// Merges `<content:encoded>` / `<content>` with `<description>` / `<summary>` so media-only
/// feeds (e.g., Abduzeedo's `<p><img .../></p>` in `content:encoded` with prose in `description`)
/// never discard their readable text.
fn merge_feed_content_and_description(
    primary: Option<String>,
    fallback: Option<String>,
) -> Option<String> {
    match (primary, fallback) {
        (None, f) => f,
        (p, None) => p,
        (Some(p), Some(f)) => {
            let p_text_len = strip_html_summary(&p, 200).chars().count();
            let f_text_len = strip_html_summary(&f, 200).chars().count();
            if p_text_len < 24 && f_text_len >= 24 {
                let f_html = plain_text_to_paragraphs_html(&f);
                if let Some(img_url) = extract_first_image(&p) {
                    if !f_html.contains(&img_url) {
                        return Some(format!("{}\n{}", p.trim(), f_html));
                    }
                }
                return Some(f_html);
            }
            Some(p)
        }
    }
}

fn looks_like_audio_url(u: &str) -> bool {
    let base = u.split('?').next().unwrap_or(u).to_ascii_lowercase();
    [".mp3", ".m4a", ".aac", ".ogg", ".opus", ".wav", ".flac"]
        .iter()
        .any(|ext| base.ends_with(ext))
}

/// Parses RSS 2.0, Atom 1.0, or RSS 1.0/RDF XML into feed metadata and normalized articles.
pub fn parse_feed_xml(
    feed_id: &str,
    feed_url: &str,
    fallback_title: &str,
    xml_text: &str,
) -> Result<(String, Option<String>, Vec<RssArticle>)> {
    let trimmed_xml = xml_text.trim_start_matches('\u{feff}').trim_start();
    let cleaned = if trimmed_xml.contains("<!DOCTYPE") || trimmed_xml.contains("<!ENTITY") {
        let re = Regex::new(r"(?is)<!DOCTYPE[^>]*>").unwrap();
        re.replace_all(trimmed_xml, "").into_owned()
    } else {
        trimmed_xml.to_string()
    };

    let doc = roxmltree::Document::parse(&cleaned)
        .map_err(|e| anyhow!("RSS/Atom XML 解析失败：{e}"))?;
    let root = doc.root_element();
    let root_name = root.tag_name().name().to_lowercase();

    let child_text = |node: roxmltree::Node, names: &[&str]| -> Option<String> {
        for &target in names {
            if let Some(el) = node
                .children()
                .find(|c| c.is_element() && c.tag_name().name().eq_ignore_ascii_case(target))
            {
                let joined: String = el
                    .children()
                    .filter(|n| n.is_text())
                    .filter_map(|n| n.text())
                    .collect();
                let trimmed = joined.trim();
                if !trimmed.is_empty() {
                    return Some(trimmed.to_string());
                }
                let range = el.range();
                if let Some(raw_el) = cleaned.get(range) {
                    if let (Some(open_end), Some(close_start)) = (raw_el.find('>'), raw_el.rfind("</")) {
                        if open_end + 1 < close_start {
                            let inner = raw_el[open_end + 1..close_start].trim();
                            if !inner.is_empty() {
                                return Some(inner.to_string());
                            }
                        }
                    }
                }
            }
        }
        None
    };

    let mut feed_title = fallback_title.to_string();
    let site_url: Option<String>;
    let mut articles = Vec::new();

    if root_name == "feed" {
        if let Some(t) = child_text(root, &["title"]) {
            feed_title = t;
        }
        site_url = root
            .children()
            .find(|c| {
                c.is_element()
                    && c.tag_name().name().eq_ignore_ascii_case("link")
                    && c.attribute("rel").unwrap_or("alternate") == "alternate"
            })
            .and_then(|c| c.attribute("href"))
            .map(String::from);

        for entry in root
            .children()
            .filter(|c| c.is_element() && c.tag_name().name().eq_ignore_ascii_case("entry"))
            .take(50)
        {
            let title = child_text(entry, &["title"]).unwrap_or_else(|| "无标题".to_string());
            let link = entry
                .children()
                .find(|c| {
                    c.is_element()
                        && c.tag_name().name().eq_ignore_ascii_case("link")
                        && c.attribute("rel").unwrap_or("alternate") == "alternate"
                })
                .or_else(|| {
                    entry
                        .children()
                        .find(|c| c.is_element() && c.tag_name().name().eq_ignore_ascii_case("link"))
                })
                .and_then(|c| c.attribute("href"))
                .unwrap_or("")
                .to_string();
            let audio_url = entry
                .children()
                .find(|c| {
                    c.is_element()
                        && c.tag_name().name().eq_ignore_ascii_case("link")
                        && c.attribute("rel").is_some_and(|r| r.eq_ignore_ascii_case("enclosure"))
                        && (c.attribute("type").unwrap_or("").to_ascii_lowercase().starts_with("audio/")
                            || c.attribute("href").is_some_and(looks_like_audio_url))
                })
                .and_then(|c| c.attribute("href"))
                .map(String::from);
            let guid = child_text(entry, &["id"])
                .unwrap_or_else(|| if !link.is_empty() { link.clone() } else { title.clone() });
            let published = child_text(entry, &["published", "updated"]);
            let published_ts = parse_timestamp_ms(published.as_deref());
            let content_raw = child_text(entry, &["content"]);
            let summary_raw = child_text(entry, &["summary"]);
            let merged_content = merge_feed_content_and_description(content_raw, summary_raw.clone());
            let content_html = merged_content.map(|s| s.chars().take(100_000).collect::<String>());
            let summary = summary_raw
                .as_deref()
                .or(content_html.as_deref())
                .map(|s| strip_html_summary(s, 220))
                .unwrap_or_default();
            let image = content_html.as_deref().and_then(extract_first_image);
            let id = format!("local:{}", sha256_short(&format!("{feed_url}|{guid}")));
            articles.push(RssArticle {
                id,
                source_id: feed_id.to_string(),
                source_name: feed_title.clone(),
                origin: "personal".to_string(),
                title,
                title_zh: None,
                summary,
                link: link.clone(),
                image,
                audio_url,
                video_url: if link.contains("youtube.com/watch") || link.contains("youtu.be/") {
                    Some(link)
                } else {
                    None
                },
                published,
                published_ts,
                content_html,
                rewrite_title: None,
                rewrite_body: None,
                translation_md: None,
                is_read: false,
                is_bookmarked: false,
                has_rewrite: false,
                has_translation: false,
                local_path: None,
                labels: Vec::new(),
                doc_note: None,
                triage_status: String::new(),
                reading_minutes: 0,
                highlight_count: 0,
                social_meta_json: None,
            });
        }
    } else {
        let channel = root
            .children()
            .find(|c| c.is_element() && c.tag_name().name().eq_ignore_ascii_case("channel"))
            .unwrap_or(root);
        if let Some(t) = child_text(channel, &["title"]) {
            feed_title = t;
        }
        site_url = child_text(channel, &["link"]);

        let items: Vec<roxmltree::Node> = channel
            .children()
            .filter(|c| c.is_element() && c.tag_name().name().eq_ignore_ascii_case("item"))
            .chain(
                root.children()
                    .filter(|c| c.is_element() && c.tag_name().name().eq_ignore_ascii_case("item")),
            )
            .take(50)
            .collect();

        for item in items {
            let title = child_text(item, &["title"]).unwrap_or_else(|| "无标题".to_string());
            let link = child_text(item, &["link"]).unwrap_or_default();
            let guid = child_text(item, &["guid"])
                .unwrap_or_else(|| if !link.is_empty() { link.clone() } else { title.clone() });
            let published = child_text(item, &["pubDate", "date", "published"]);
            let published_ts = parse_timestamp_ms(published.as_deref());
            let content_encoded = child_text(item, &["encoded", "content"]);
            let description = child_text(item, &["description", "summary"]);
            let content_html = merge_feed_content_and_description(content_encoded, description.clone())
                .map(|s| s.chars().take(100_000).collect::<String>());
            let summary = description
                .as_deref()
                .or(content_html.as_deref())
                .map(|s| strip_html_summary(s, 220))
                .unwrap_or_default();

            let mut audio_url = None;
            let mut image = None;
            for c in item.children().filter(|n| n.is_element()) {
                let name = c.tag_name().name().to_lowercase();
                if name == "enclosure" {
                    let typ = c.attribute("type").unwrap_or("").to_ascii_lowercase();
                    if let Some(u) = c.attribute("url") {
                        if typ.starts_with("audio/") || looks_like_audio_url(u) {
                            audio_url = Some(u.to_string());
                        } else if typ.starts_with("image/") && image.is_none() {
                            image = Some(u.to_string());
                        }
                    }
                } else if (name == "thumbnail" || name == "content") && image.is_none() {
                    if let Some(u) = c.attribute("url") {
                        if u.starts_with("http") {
                            image = Some(u.to_string());
                        }
                    }
                }
            }
            if image.is_none() {
                image = content_html.as_deref().and_then(extract_first_image);
            }

            let id = format!("local:{}", sha256_short(&format!("{feed_url}|{guid}")));
            articles.push(RssArticle {
                id,
                source_id: feed_id.to_string(),
                source_name: feed_title.clone(),
                origin: "personal".to_string(),
                title,
                title_zh: None,
                summary,
                link: link.clone(),
                image,
                audio_url,
                video_url: if link.contains("youtube.com/watch") || link.contains("youtu.be/") {
                    Some(link)
                } else {
                    None
                },
                published,
                published_ts,
                content_html,
                rewrite_title: None,
                rewrite_body: None,
                translation_md: None,
                is_read: false,
                is_bookmarked: false,
                has_rewrite: false,
                has_translation: false,
                local_path: None,
                labels: Vec::new(),
                doc_note: None,
                triage_status: String::new(),
                reading_minutes: 0,
                highlight_count: 0,
                social_meta_json: None,
            });
        }
    }

    Ok((feed_title, site_url, articles))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rss_merges_image_only_content_encoded_with_description() {
        let xml = r#"<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/">
  <channel>
    <title>Abduzeedo</title>
    <link>https://abduzeedo.com</link>
    <item>
      <title>Duo Kitchen: Playful Packaging Design by Aupe Design</title>
      <link>https://abduzeedo.com/duo-kitchen-playful-packaging-design-aupe-design/</link>
      <description>Aupe Design gives Duo Kitchen's packaging design a wraparound rounded wordmark, bright colorways, and hand-drawn characters.
Convenience food rarely invites a second look once it leaves the freezer aisle.</description>
      <content:encoded><![CDATA[<p><img src="https://cms.abduzeedo.com/sites/default/files/originals/hero_duo-kitchen-packaging-world.jpg" alt="Duo Kitchen" /></p>]]></content:encoded>
    </item>
  </channel>
</rss>"#;
        let (_title, _site, items) =
            parse_feed_xml("nl:abduzeedo", "https://abduzeedo.com/rss.xml", "Abduzeedo", xml)
                .expect("should parse rss");
        assert_eq!(items.len(), 1);
        let html = items[0].content_html.as_deref().unwrap_or("");
        assert!(html.contains("hero_duo-kitchen-packaging-world.jpg"));
        assert!(html.contains("Aupe Design gives Duo Kitchen"));
        assert!(html.contains("Convenience food rarely invites"));
    }

    #[test]
    fn rss_keeps_rich_content_encoded_without_duplicating_description() {
        let xml = r#"<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/">
  <channel>
    <title>Test Blog</title>
    <item>
      <title>Full Post</title>
      <link>https://example.com/post</link>
      <description>Short excerpt only.</description>
      <content:encoded><![CDATA[<p>This is a full-length article body with plenty of prose paragraphs that should remain untouched.</p>]]></content:encoded>
    </item>
  </channel>
</rss>"#;
        let (_t, _s, items) = parse_feed_xml("feed:1", "https://example.com/rss.xml", "Test", xml)
            .expect("should parse rss");
        let html = items[0].content_html.as_deref().unwrap_or("");
        assert!(html.contains("full-length article body"));
        assert!(!html.contains("Short excerpt only."));
    }
}
