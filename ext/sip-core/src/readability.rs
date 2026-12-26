//! Pure-Rust web content extraction & Obsidian Clipper-compatible Markdown archiving
//! shared across Sip desktop and Android.
use anyhow::{anyhow, Result};
use dom_query::Document;
use dom_smoothie::{Config, Readability};
use once_cell::sync::Lazy;
use regex::Regex;
use serde::{Deserialize, Serialize};
use url::Url;

const MATH_PLACEHOLDER: &str = "\u{E000}";
const SIP_ANCHOR_PREFIX: &str = "#sip-anchor:";

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ExtractedArticle {
    pub url: String,
    pub title: String,
    pub byline: Option<String>,
    pub site_name: Option<String>,
    pub excerpt: Option<String>,
    pub published_time: Option<String>,
    pub lead_image: Option<String>,
    pub content_html: String,
    pub content_markdown: String,
    pub text_content: String,
    pub engine: String,
}

fn resolve_url(base: Option<&Url>, raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty()
        || trimmed.starts_with("http://")
        || trimmed.starts_with("https://")
        || trimmed.starts_with("data:")
        || trimmed.starts_with("mailto:")
        || trimmed.starts_with('#')
    {
        return trimmed.to_string();
    }
    if trimmed.starts_with("//") {
        let scheme = base.map(|u| u.scheme()).unwrap_or("https");
        return format!("{scheme}:{trimmed}");
    }
    if let Some(b) = base {
        if let Ok(joined) = b.join(trimmed) {
            return joined.to_string();
        }
    }
    trimmed.to_string()
}

fn first_srcset_url(srcset: &str) -> Option<String> {
    srcset
        .split(',')
        .filter_map(|part| part.split_whitespace().next())
        .map(str::trim)
        .find(|u| !u.is_empty() && !u.starts_with("data:image/"))
        .map(ToString::to_string)
}

fn is_placeholder_src(src: &str) -> bool {
    let s = src.trim().to_ascii_lowercase();
    s.is_empty()
        || s.starts_with("data:image/")
        || s.contains("placeholder")
        || s.contains("blank.gif")
        || s.contains("spacer.gif")
        || s.ends_with("/pixel.png")
}

pub fn plain_text_from_html(html: &str) -> String {
    let doc = Document::from(html);
    doc.select("script, style, noscript").remove();
    let raw = doc.text().to_string();
    static WS_RE: Lazy<Regex> = Lazy::new(|| Regex::new(r"\s+").unwrap());
    WS_RE.replace_all(raw.trim(), " ").into_owned()
}

fn meta_content(doc: &Document, selectors: &[&str]) -> Option<String> {
    for sel in selectors {
        let el = doc.select(sel);
        if let Some(val) = el.attr("content") {
            let t = val.trim();
            if !t.is_empty() {
                return Some(t.to_string());
            }
        }
    }
    None
}

fn preprocess_document(doc: &Document, base: Option<&Url>) {
    static CHROME_IMG_RE: Lazy<Regex> = Lazy::new(|| {
        Regex::new(r"(?i)\b(icon|logo|avatar|emoji|badge|toggle|share|social|sprite)\b").unwrap()
    });

    for node in doc.select("img, picture").iter() {
        if node.ancestors(None).is("figure") {
            continue;
        }
        let cls = node.attr("class").map(|v| v.to_string()).unwrap_or_default();
        let parent_cls = node
            .parent()
            .attr("class")
            .map(|v| v.to_string())
            .unwrap_or_default();
        let alt = node.attr("alt").map(|v| v.to_string()).unwrap_or_default();
        if CHROME_IMG_RE.is_match(&format!("{cls} {parent_cls} {alt}")) {
            node.remove();
        }
    }

    for a in doc.select("a[name]:not([href])").iter() {
        if let Some(name) = a.attr("name") {
            let trimmed = name.trim();
            if !trimmed.is_empty() {
                a.set_attr("href", &format!("{SIP_ANCHOR_PREFIX}{trimmed}"));
            }
        }
    }

    for cell in doc
        .select("table thead.header, table tr.header, table th.header, table td.header")
        .iter()
    {
        cell.remove_class("header");
    }

    for el in doc.select("math *").iter() {
        if el.ancestors(None).is("annotation, annotation-xml") {
            continue;
        }
        if el.children().is_empty() && el.text().trim().is_empty() {
            el.set_text(MATH_PLACEHOLDER);
        }
    }

    for img in doc.select("img").iter() {
        let current = img.attr("src").map(|v| v.to_string()).unwrap_or_default();
        if is_placeholder_src(&current) {
            let candidate = ["data-src", "data-original", "data-lazy-src", "data-actualsrc", "data-url"]
                .iter()
                .find_map(|attr| {
                    img.attr(attr)
                        .map(|v| v.trim().to_string())
                        .filter(|s| !is_placeholder_src(s))
                })
                .or_else(|| {
                    img.attr("data-srcset")
                        .or_else(|| img.attr("srcset"))
                        .and_then(|v| first_srcset_url(&v))
                });
            if let Some(best) = candidate {
                img.set_attr("src", &resolve_url(base, &best));
            }
        } else {
            img.set_attr("src", &resolve_url(base, &current));
        }
        img.remove_attr("srcset");
        img.remove_attr("data-srcset");
        img.remove_attr("loading");
    }

    for a in doc.select("a[href]").iter() {
        if let Some(href) = a.attr("href") {
            let raw = href.to_string();
            if raw.starts_with(SIP_ANCHOR_PREFIX) {
                continue;
            }
            let resolved = resolve_url(base, &raw);
            if !resolved.is_empty() {
                a.set_attr("href", &resolved);
            }
        }
    }

    for sel in [
        "script",
        "style",
        "noscript",
        "template",
        "svg",
        "[aria-hidden=\"true\"]",
        "[hidden]",
        ".uni-breadcrumb",
        "[class*=\"breadcrumb\"]",
        "[class*=\"cookie-banner\"]",
        "[id*=\"cookie-banner\"]",
        "[class*=\"share-buttons\"]",
    ] {
        doc.select(sel).remove();
    }
}

fn postprocess_fragment_html(fragment: &str, base: Option<&Url>) -> String {
    let cleaned_placeholder = fragment.replace(MATH_PLACEHOLDER, "");
    let doc = Document::from(cleaned_placeholder.as_str());

    for a in doc.select("a[href^=\"#sip-anchor:\"]").iter() {
        if let Some(href) = a.attr("href") {
            if let Some(anchor_name) = href.strip_prefix(SIP_ANCHOR_PREFIX) {
                let clean = anchor_name.trim();
                if !clean.is_empty() {
                    a.set_attr("id", clean);
                    a.remove_attr("href");
                }
            }
        }
    }

    for img in doc.select("img").iter() {
        if let Some(src) = img.attr("src") {
            let resolved = resolve_url(base, &src);
            if is_placeholder_src(&resolved) {
                img.remove();
            } else {
                img.set_attr("src", &resolved);
            }
        } else {
            img.remove();
        }
    }
    for a in doc.select("a[href]").iter() {
        if let Some(href) = a.attr("href") {
            let resolved = resolve_url(base, &href);
            a.set_attr("href", &resolved);
        }
    }
    doc.select("script, style, noscript, iframe, form, button").remove();
    let body = doc.select("body");
    if body.exists() {
        body.inner_html().to_string().trim().to_string()
    } else {
        doc.html().to_string().trim().to_string()
    }
}

fn try_site_specific_extractor(doc: &Document, url: &str, base: Option<&Url>) -> Option<ExtractedArticle> {
    let host = base
        .and_then(|u| u.host_str())
        .unwrap_or("")
        .to_ascii_lowercase();

    let (selector, title_sel, author_sel): (&str, Option<&str>, Option<&str>) =
        if host.contains("mp.weixin.qq.com") {
            ("#js_content", Some("#activity-name"), Some("#js_name"))
        } else if host == "github.com" || host.ends_with(".github.com") {
            ("article.markdown-body, .comment-body.markdown-body", Some("h1, title"), None)
        } else if host.ends_with(".substack.com") || host == "substack.com" {
            (".available-content .body.markup, .body.markup", Some("h1.post-title"), None)
        } else if host == "arxiv.org" {
            ("article.ltx_document, blockquote.abstract", Some("h1.title"), Some(".authors"))
        } else {
            return None;
        };

    let node = doc.select(selector);
    if !node.exists() {
        return None;
    }
    let content_html = postprocess_fragment_html(&node.inner_html(), base);
    let text_content = plain_text_from_html(&content_html);
    if text_content.chars().count() < 80 {
        return None;
    }

    let title = title_sel
        .and_then(|s| {
            let clean = doc.select(s).text().trim().to_string();
            if clean.is_empty() { None } else { Some(clean) }
        })
        .or_else(|| meta_content(doc, &["meta[property=\"og:title\"]", "meta[name=\"twitter:title\"]"]))
        .or_else(|| {
            let clean = doc.select("title").text().trim().to_string();
            if clean.is_empty() { None } else { Some(clean) }
        })
        .unwrap_or_else(|| url.to_string());

    let byline = author_sel
        .and_then(|s| {
            let clean = doc.select(s).text().trim().to_string();
            if clean.is_empty() { None } else { Some(clean) }
        })
        .or_else(|| meta_content(doc, &["meta[name=\"author\"]", "meta[property=\"article:author\"]"]));

    let excerpt = meta_content(doc, &["meta[property=\"og:description\"]", "meta[name=\"description\"]"]);
    let lead_image = meta_content(doc, &["meta[property=\"og:image\"]", "meta[name=\"twitter:image\"]"])
        .map(|u| resolve_url(base, &u));
    let site_name = meta_content(doc, &["meta[property=\"og:site_name\"]"])
        .or_else(|| if !host.is_empty() { Some(host) } else { None });
    let published_time = meta_content(
        doc,
        &[
            "meta[property=\"article:published_time\"]",
            "meta[name=\"pubdate\"]",
            "meta[name=\"date\"]",
        ],
    );
    let content_markdown = html_to_markdown(&content_html);

    Some(ExtractedArticle {
        url: url.to_string(),
        title,
        byline,
        site_name,
        excerpt,
        published_time,
        lead_image,
        content_html,
        content_markdown,
        text_content,
        engine: "site-extractor".to_string(),
    })
}

pub fn html_to_markdown(html: &str) -> String {
    static CONVERTER: Lazy<htmd::HtmlToMarkdown> = Lazy::new(|| {
        htmd::HtmlToMarkdown::builder()
            .skip_tags(vec!["script", "style", "noscript", "svg", "iframe", "form", "button"])
            .build()
    });
    let md = CONVERTER
        .convert(html)
        .unwrap_or_else(|_| plain_text_from_html(html));
    static MULTI_NL: Lazy<Regex> = Lazy::new(|| Regex::new(r"\n{3,}").unwrap());
    MULTI_NL.replace_all(md.trim(), "\n\n").into_owned()
}

pub fn extract_article_html(raw_html: &str, url: &str) -> Result<ExtractedArticle> {
    if raw_html.contains("kix-appview") {
        return Err(anyhow!(
            "检测到 Google Docs 画布编辑壳，请改用 /mobilebasic 公开链接提取正文"
        ));
    }
    let base = Url::parse(url).ok();
    let doc = Document::from(raw_html);
    preprocess_document(&doc, base.as_ref());

    if url.contains("docs.google.com/document/") && raw_html.contains("doc-content") {
        let node = doc.select(".doc-content, #contents");
        if node.exists() {
            let content_html = postprocess_fragment_html(&node.inner_html(), base.as_ref());
            let text_content = plain_text_from_html(&content_html);
            if text_content.chars().count() >= 10 {
                let raw_title = doc.select("title").text().to_string();
                let title = raw_title
                    .trim()
                    .strip_suffix(" - Google Docs")
                    .unwrap_or(raw_title.trim())
                    .to_string();
                let content_markdown = html_to_markdown(&content_html);
                return Ok(ExtractedArticle {
                    url: url.to_string(),
                    title: if title.is_empty() { url.to_string() } else { title },
                    byline: None,
                    site_name: Some("Google Docs".to_string()),
                    excerpt: None,
                    published_time: None,
                    lead_image: None,
                    content_html,
                    content_markdown,
                    text_content,
                    engine: "google-doc".to_string(),
                });
            }
        }
    }

    if let Some(extracted) = try_site_specific_extractor(&doc, url, base.as_ref()) {
        return Ok(extracted);
    }

    let og_image = meta_content(&doc, &["meta[property=\"og:image\"]", "meta[name=\"twitter:image\"]"])
        .map(|u| resolve_url(base.as_ref(), &u));
    let normalized_html = doc.html().to_string();
    let cfg = Config {
        strict_visibility: true,
        ..Default::default()
    };
    let mut readability = Readability::new(normalized_html.as_str(), Some(url), Some(cfg))
        .map_err(|e| anyhow!("DOM 解析失败：{e}"))?;
    let article = readability
        .parse()
        .map_err(|e| anyhow!("未能提取正文：{e}"))?;

    let content_html = postprocess_fragment_html(article.content.as_ref(), base.as_ref());
    let text_content = plain_text_from_html(&content_html);
    if text_content.chars().count() < 30 {
        return Err(anyhow!("未能从原文页提取到有效正文"));
    }

    let content_markdown = html_to_markdown(&content_html);
    let title = if article.title.trim().is_empty() {
        url.to_string()
    } else {
        article.title.trim().to_string()
    };

    Ok(ExtractedArticle {
        url: article.url.unwrap_or_else(|| url.to_string()),
        title,
        byline: article.byline.filter(|s| !s.trim().is_empty()),
        site_name: article.site_name.filter(|s| !s.trim().is_empty()),
        excerpt: article.excerpt.filter(|s| !s.trim().is_empty()),
        published_time: article.published_time.filter(|s| !s.trim().is_empty()),
        lead_image: article.image.filter(|s| !s.trim().is_empty()).or(og_image),
        content_html,
        content_markdown,
        text_content,
        engine: "dom-smoothie".to_string(),
    })
}

fn yaml_escape(s: &str) -> String {
    let clean = s.replace(['\r', '\n'], " ").trim().to_string();
    format!("\"{}\"", clean.replace('\\', "\\\\").replace('"', "\\\""))
}

pub fn build_obsidian_clipper_markdown(
    article: &ExtractedArticle,
    body_md: &str,
    extra_tags: &[&str],
) -> String {
    let created = chrono::Local::now().format("%Y-%m-%d").to_string();
    let mut fm = String::from("---\n");
    fm.push_str(&format!("title: {}\n", yaml_escape(&article.title)));
    fm.push_str(&format!("source: {}\n", yaml_escape(&article.url)));
    if let Some(ref author) = article.byline {
        fm.push_str(&format!("author:\n  - {}\n", yaml_escape(author)));
    }
    if let Some(ref published) = article.published_time {
        fm.push_str(&format!("published: {}\n", yaml_escape(published)));
    }
    fm.push_str(&format!("created: {created}\n"));
    if let Some(ref desc) = article.excerpt {
        let short: String = desc.chars().take(240).collect();
        fm.push_str(&format!("description: {}\n", yaml_escape(&short)));
    }
    if let Some(ref site) = article.site_name {
        fm.push_str(&format!("site: {}\n", yaml_escape(site)));
    }
    fm.push_str("tags:\n");
    if extra_tags.is_empty() {
        fm.push_str("  - clippings\n");
    } else {
        for tag in extra_tags {
            let t = tag.trim().trim_start_matches('#');
            if !t.is_empty() {
                fm.push_str(&format!("  - {t}\n"));
            }
        }
    }
    fm.push_str("---\n\n");
    format!("{fm}{}\n", body_md.trim())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracts_wechat_and_generic_articles_and_formats_obsidian_markdown() {
        let wechat_html = r#"<!doctype html><html><body>
            <h1 id="activity-name">细品跨端阅读架构实测</h1>
            <a id="js_name">向阳乔木</a>
            <div id="js_content">
              <p>这是一篇来自微信公众号的完整长文，测试跨平台共享内核能否精准抽取出正文并还原懒加载图片地址。</p>
              <p>第二段补充更多实现细节，确保正文长度满足提取器要求并转换为整洁的 Markdown 归档文本。</p>
              <img data-src="https://mmbiz.qpic.cn/mmbiz_png/example/640?wx_fmt=png" alt="示意图" />
            </div>
        </body></html>"#;
        let extracted = extract_article_html(wechat_html, "https://mp.weixin.qq.com/s/test123").unwrap();
        assert_eq!(extracted.engine, "site-extractor");
        assert_eq!(extracted.title, "细品跨端阅读架构实测");
        assert_eq!(extracted.byline.as_deref(), Some("向阳乔木"));
        assert!(extracted.content_html.contains("https://mmbiz.qpic.cn/mmbiz_png/example/640?wx_fmt=png"));

        let md = build_obsidian_clipper_markdown(&extracted, &extracted.content_markdown, &["sip", "android"]);
        assert!(md.starts_with("---\ntitle: \"细品跨端阅读架构实测\""));
        assert!(md.contains("  - sip\n  - android\n"));
    }
}
