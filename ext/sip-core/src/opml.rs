//! Shared OPML 2.0 subscription parser and exporter.
use crate::model::PersonalFeed;
use anyhow::{anyhow, Result};
use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OpmlEntry {
    pub title: String,
    pub url: String,
    pub group_name: String,
    pub site_url: Option<String>,
}

pub fn parse_opml(xml: &str) -> Result<Vec<OpmlEntry>> {
    let doc = roxmltree::Document::parse(xml).map_err(|e| anyhow!("OPML 解析失败：{e}"))?;
    let mut out = Vec::new();
    fn walk(node: roxmltree::Node, group_path: &[String], out: &mut Vec<OpmlEntry>) {
        for child in node.children().filter(|c| c.is_element()) {
            if child.tag_name().name().eq_ignore_ascii_case("outline") {
                if let Some(url) = child
                    .attribute("xmlUrl")
                    .or_else(|| child.attribute("xmlurl"))
                    .map(str::trim)
                    .filter(|s| s.starts_with("http"))
                {
                    let title = child
                        .attribute("title")
                        .or_else(|| child.attribute("text"))
                        .unwrap_or(url)
                        .trim()
                        .to_string();
                    let site_url = child
                        .attribute("htmlUrl")
                        .or_else(|| child.attribute("htmlurl"))
                        .map(String::from);
                    out.push(OpmlEntry {
                        title,
                        url: url.to_string(),
                        group_name: group_path.join(" / "),
                        site_url,
                    });
                } else {
                    let label = child
                        .attribute("title")
                        .or_else(|| child.attribute("text"))
                        .unwrap_or("")
                        .trim();
                    let mut next = group_path.to_vec();
                    if !label.is_empty() {
                        next.push(label.to_string());
                    }
                    walk(child, &next, out);
                }
            } else {
                walk(child, group_path, out);
            }
        }
    }
    walk(doc.root_element(), &[], &mut out);
    Ok(out)
}

pub fn export_opml(feeds: &[PersonalFeed]) -> String {
    let esc = |s: &str| {
        s.replace('&', "&amp;")
            .replace('<', "&lt;")
            .replace('>', "&gt;")
            .replace('"', "&quot;")
    };
    let mut xml = String::from(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<opml version=\"2.0\">\n  <head><title>Sip · 细品 RSS 订阅</title></head>\n  <body>\n",
    );
    for f in feeds {
        let html_attr = f
            .site_url
            .as_deref()
            .map(|u| format!(" htmlUrl=\"{}\"", esc(u)))
            .unwrap_or_default();
        if !f.group_name.is_empty() {
            xml.push_str(&format!(
                "    <outline text=\"{}\" title=\"{}\">\n      <outline type=\"rss\" text=\"{}\" title=\"{}\" xmlUrl=\"{}\"{}/>\n    </outline>\n",
                esc(&f.group_name),
                esc(&f.group_name),
                esc(&f.title),
                esc(&f.title),
                esc(&f.url),
                html_attr
            ));
        } else {
            xml.push_str(&format!(
                "    <outline type=\"rss\" text=\"{}\" title=\"{}\" xmlUrl=\"{}\"{}/>\n",
                esc(&f.title),
                esc(&f.title),
                esc(&f.url),
                html_attr
            ));
        }
    }
    xml.push_str("  </body>\n</opml>\n");
    xml
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn imports_nested_groups_and_site_url() {
        let xml = r#"<opml><body><outline text="技术"><outline title="Rust" xmlUrl="https://example.org/rss" htmlUrl="https://example.org"/></outline></body></opml>"#;
        let entries = parse_opml(xml).unwrap();
        assert_eq!(entries.len(), 1);
        assert_eq!(entries[0].group_name, "技术");
        assert_eq!(entries[0].site_url.as_deref(), Some("https://example.org"));
    }

    #[test]
    fn exports_grouped_and_ungrouped_feeds() {
        let feeds = vec![
            PersonalFeed {
                title: "Rust Blog".into(),
                url: "https://blog.rust-lang.org/feed.xml".into(),
                group_name: "技术".into(),
                site_url: Some("https://blog.rust-lang.org".into()),
                ..Default::default()
            },
            PersonalFeed {
                title: "Plain".into(),
                url: "https://example.com/rss".into(),
                ..Default::default()
            },
        ];
        let xml = export_opml(&feeds);
        let parsed = parse_opml(&xml).unwrap();
        assert_eq!(parsed.len(), 2);
        assert_eq!(parsed[0].group_name, "技术");
        assert_eq!(parsed[1].group_name, "");
    }
}
