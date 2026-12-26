//! Bundled offline English-Chinese SQLite dictionary shared across Sip desktop and Android.
//! Uses `ext/sip-native/assets/dict/en.sqlite.gz` with lemma + inflected forms resolution.
use anyhow::{anyhow, Result};
use flate2::read::GzDecoder;
use rusqlite::{params, Connection, OpenFlags};
use serde::{Deserialize, Serialize};
use std::io::Read;
use std::path::{Path, PathBuf};

const DICT_SQLITE_GZ: &[u8] = include_bytes!("../../sip-native/assets/dict/en.sqlite.gz");
pub const DICT_SQLITE_NAME: &str = "sip-english-dict-v1.sqlite";

const TAG_NAMES: &[(u32, &str)] = &[
    (1 << 0, "中考"),
    (1 << 1, "高考"),
    (1 << 2, "四级"),
    (1 << 3, "六级"),
    (1 << 4, "考研"),
    (1 << 5, "托福"),
    (1 << 6, "雅思"),
    (1 << 7, "GRE"),
];

pub fn dict_tag_label(tags: u32) -> &'static str {
    for &(bit, label) in TAG_NAMES {
        if (tags & bit) != 0 {
            return label;
        }
    }
    ""
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct DictEntry {
    pub lemma: String,
    pub ipa: String,
    pub meaning: String,
    pub tags: u32,
    pub tag_label: String,
    pub rank: u32,
}

pub fn ensure_dict_sqlite_file(data_dir: &Path) -> Result<PathBuf> {
    std::fs::create_dir_all(data_dir)?;
    let path = data_dir.join(DICT_SQLITE_NAME);
    if !path.is_file() || path.metadata().is_ok_and(|m| m.len() < 100_000) {
        let mut dec = GzDecoder::new(DICT_SQLITE_GZ);
        let mut raw = Vec::with_capacity(4_100_000);
        dec.read_to_end(&mut raw)?;
        let tmp = path.with_extension(format!("{}.tmp", std::process::id()));
        std::fs::write(&tmp, &raw)?;
        std::fs::rename(&tmp, &path)?;
    }
    Ok(path)
}

pub fn open_offline_dict(data_dir: &Path) -> Result<Connection> {
    let path = ensure_dict_sqlite_file(data_dir)?;
    let conn = Connection::open_with_flags(
        &path,
        OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX,
    )
    .map_err(|e| anyhow!("打开离线词典失败：{e}"))?;
    let _ = conn.pragma_update(None, "mmap_size", 16_777_216_i64);
    let _ = conn.pragma_update(None, "query_only", "ON");
    Ok(conn)
}

pub fn normalize_lookup_token(token: &str) -> String {
    let mut w = token
        .trim()
        .to_lowercase()
        .replace(['’', '‘'], "'")
        .trim_matches(|c: char| !c.is_ascii_alphanumeric() && c != '-' && c != '\'')
        .to_string();
    if let Some(base) = w.strip_suffix("'s") {
        w = base.to_string();
    }
    w
}

pub fn lookup_dict_conn(conn: &Connection, token: &str) -> Option<DictEntry> {
    let w = normalize_lookup_token(token);
    if w.is_empty() {
        return None;
    }
    let query_word = |lemma: &str| -> Option<DictEntry> {
        let mut stmt = conn
            .prepare_cached("SELECT ipa, m, t, r FROM words WHERE w = ?1 LIMIT 1")
            .ok()?;
        stmt.query_row(params![lemma], |row| {
            let tags: u32 = row.get(2)?;
            Ok(DictEntry {
                lemma: lemma.to_string(),
                ipa: row.get(0)?,
                meaning: row.get(1)?,
                tags,
                tag_label: dict_tag_label(tags).to_string(),
                rank: row.get(3)?,
            })
        })
        .ok()
    };
    if let Some(entry) = query_word(&w) {
        return Some(entry);
    }
    let base: String = conn
        .prepare_cached("SELECT w FROM forms WHERE f = ?1 LIMIT 1")
        .ok()?
        .query_row(params![w], |row| row.get(0))
        .ok()?;
    query_word(&base)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn offline_dict_decompresses_and_resolves_lemmas_and_forms() {
        let dir = std::env::temp_dir().join(format!("sip-dict-test-{}", std::process::id()));
        let conn = open_offline_dict(&dir).expect("open offline dict");
        let direct = lookup_dict_conn(&conn, "Serendipity").expect("serendipity");
        assert_eq!(direct.lemma, "serendipity");
        assert!(!direct.meaning.is_empty());

        let inflected = lookup_dict_conn(&conn, "running").expect("running form");
        assert_eq!(inflected.lemma, "run");

        let _ = std::fs::remove_dir_all(&dir);
    }
}
