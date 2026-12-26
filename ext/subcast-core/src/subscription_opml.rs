//! Shared OPML subscription parser used by Sip desktop and the future Android bridge.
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
}
