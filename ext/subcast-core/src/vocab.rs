//! Word book, FSRS scheduling, ECDICT lookup, CSV & Anki export — 100% schema-compatible
//! with `src/lib/words.ts` (`learn/words` JSON blob).
use crate::{anki, ctx::CoreCtx, db, ops};
use anyhow::{anyhow, Result};
use chrono::Local;
use once_cell::sync::Lazy;
use regex::Regex;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::path::{Path, PathBuf};

pub use sip_core::fsrs::{
    create_empty_card, day_of_ms, is_due, is_mastered, review_queue, schedule_next, today_str,
    Book, DayLog, SavedCard, Word,
};

pub fn load_book(ctx: &CoreCtx) -> Result<Book> {
    let raw = db::get_blob(&ctx.db.lock(), "learn", "words")?;
    Ok(raw.and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default())
}

pub fn mutate_book<F, R>(ctx: &CoreCtx, f: F) -> Result<R>
where
    F: FnOnce(&mut Book) -> Result<R>,
{
    let mut conn = ctx.db.lock();
    let mut out: Option<R> = None;
    db::update_blob(&mut conn, "learn", "words", |cur| {
        let mut book: Book = cur.and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default();
        out = Some(f(&mut book)?);
        Ok(serde_json::to_string(&book)?)
    })?;
    Ok(out.unwrap())
}

pub fn rate_word(ctx: &CoreCtx, id: &str, grade: u8, now_ms: i64) -> Result<Word> {
    let key = id.trim().to_lowercase();
    mutate_book(ctx, |book| {
        let d = today_str();
        let w = book.words.get_mut(&key).ok_or_else(|| anyhow!("生词本里没有：{id}"))?; // i18n-ignore
        let was_new = w.card.state == 0;
        w.card = schedule_next(&w.card, now_ms, grade);
        let updated = w.clone();
        let prev_day = std::mem::replace(&mut book.day, d.clone());
        if prev_day != d {
            book.new_today = 0;
        }
        if was_new {
            book.new_today += 1;
        }
        let log = book.log.entry(d).or_default();
        log.r += 1;
        if grade == 1 {
            log.a += 1;
        }
        if !log.ids.contains(&key) {
            log.ids.push(key);
        }
        Ok(updated)
    })
}

pub fn parse_rating(s: &str) -> Option<u8> {
    match s.trim().to_ascii_lowercase().as_str() {
        "1" | "again" | "forgot" => Some(1),
        "2" | "hard" => Some(2),
        "3" | "good" | "ok" => Some(3),
        "4" | "easy" => Some(4),
        _ => None,
    }
}

pub fn to_csv(words: &[Word]) -> String {
    let cell = |s: &str| {
        if s.contains([',', '"', '\n']) {
            format!("\"{}\"", s.replace('"', "\"\""))
        } else {
            s.to_string()
        }
    };
    let mut rows = vec!["Word,IPA,Meaning,Context,Sentence,Translation,Show,Episode,Time,Added".to_string()];
    for w in words {
        let sec = w.start.max(0.0).floor() as u64;
        let at = format!("{}:{:02}", sec / 60, sec % 60);
        let added = day_of_ms(w.added);
        rows.push(
            [
                &w.word,
                &w.ipa,
                &w.meaning.replace('\n', " "),
                w.ctx.as_deref().unwrap_or(""),
                &w.sentence,
                w.sentence_zh.as_deref().unwrap_or(""),
                w.show_title.as_deref().unwrap_or(""),
                &w.episode_title,
                &at,
                &added,
            ]
            .into_iter()
            .map(cell)
            .collect::<Vec<_>>()
            .join(","),
        );
    }
    format!("\u{FEFF}{}\n", rows.join("\n"))
}

// ---- ECDICT offline dictionary lookup ------------------------------------------------------------

#[derive(Deserialize)]
struct DictFile {
    #[serde(default)]
    words: HashMap<String, (String, String, u32, u32)>,
    #[serde(default)]
    forms: HashMap<String, String>,
}

pub struct Dict(DictFile);

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct DictEntry {
    pub lemma: String,
    pub ipa: String,
    pub meaning: String,
    pub tags: u32,
    pub tag_label: String,
    pub rank: u32,
}

const TAG_NAMES: &[(u32, &str)] = &[
    (1 << 0, "中考"), // i18n-ignore
    (1 << 1, "高考"), // i18n-ignore
    (1 << 2, "四级"), // i18n-ignore
    (1 << 3, "六级"), // i18n-ignore
    (1 << 4, "考研"), // i18n-ignore
    (1 << 5, "托福"), // i18n-ignore
    (1 << 6, "雅思"), // i18n-ignore
    (1 << 7, "GRE"),
];

pub fn tag_label(tags: u32) -> &'static str {
    for &(bit, label) in TAG_NAMES {
        if (tags & bit) != 0 {
            return label;
        }
    }
    ""
}

impl Dict {
    pub fn find_path(data: &Path, explicit: Option<&Path>) -> Option<PathBuf> {
        if let Some(p) = explicit.filter(|p| p.is_file()) {
            return Some(p.to_path_buf());
        }
        let mut candidates = vec![data.join("dict/en.json"), PathBuf::from("public/dict/en.json")];
        if let Ok(exe) = std::env::current_exe() {
            if let Some(dir) = exe.parent() {
                candidates.push(dir.join("dict/en.json"));
                candidates.push(dir.join("../Resources/dict/en.json"));
            }
        }
        candidates.into_iter().find(|p| p.is_file())
    }

    pub fn load(path: &Path) -> Result<Self> {
        let bytes = std::fs::read(path)?;
        Ok(Self(serde_json::from_slice(&bytes)?))
    }

    pub fn lemma_of(&self, token: &str) -> Option<String> {
        let mut w = token.to_lowercase().replace(['’', '‘'], "'").trim_matches('\'').to_string();
        if let Some(base) = w.strip_suffix("'s") {
            w = base.to_string();
        }
        if self.0.words.contains_key(&w) {
            return Some(w);
        }
        if let Some(f) = self.0.forms.get(&w) {
            if self.0.words.contains_key(f) {
                return Some(f.clone());
            }
        }
        None
    }

    pub fn lookup(&self, token: &str) -> Option<DictEntry> {
        let lemma = self.lemma_of(token)?;
        let (ipa, meaning, tags, rank) = self.0.words.get(&lemma)?;
        Some(DictEntry {
            lemma,
            ipa: ipa.clone(),
            meaning: meaning.clone(),
            tags: *tags,
            tag_label: tag_label(*tags).to_string(),
            rank: *rank,
        })
    }
}

fn html_escape(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;")
}

static WORD_BOUNDARY_RE: Lazy<Regex> = Lazy::new(|| Regex::new(r"[A-Za-z'’-]+").unwrap());

fn highlight_word_html(sentence: &str, target: &str) -> String {
    let mut out = String::new();
    let mut last = 0usize;
    let tl = target.to_lowercase();
    for m in WORD_BOUNDARY_RE.find_iter(sentence) {
        out.push_str(&html_escape(&sentence[last..m.start()]));
        let w = m.as_str();
        if w.to_lowercase() == tl {
            out.push_str(&format!("<b>{}</b>", html_escape(w)));
        } else {
            out.push_str(&html_escape(w));
        }
        last = m.end();
    }
    out.push_str(&html_escape(&sentence[last..]));
    out
}

pub async fn export_anki_from_book(ctx: &CoreCtx, out_path: &Path, deck: &str, model: &str, with_audio: bool) -> Result<usize> {
    let book = load_book(ctx)?;
    let mut words: Vec<Word> = book.words.into_values().collect();
    words.sort_by_key(|w| w.added);
    let mut notes = Vec::with_capacity(words.len());
    for w in words {
        let clip = if with_audio && !w.episode_id.is_empty() && w.end > w.start {
            ops::learn_clip(ctx, &w.episode_id, w.start, w.end).await.ok()
        } else {
            None
        };
        notes.push(anki::Note {
            id: w.id.clone(),
            word: html_escape(&w.word),
            ipa: html_escape(&w.ipa),
            meaning: html_escape(&w.meaning).replace('\n', "<br>"),
            context: w.ctx.as_deref().map(html_escape).unwrap_or_default(),
            sentence: highlight_word_html(&w.sentence, &w.word),
            translation: w.sentence_zh.as_deref().map(html_escape).unwrap_or_default(),
            source: html_escape(&[w.show_title.as_deref().unwrap_or(""), &w.episode_title].into_iter().filter(|s| !s.is_empty()).collect::<Vec<_>>().join(" · ")),
            tags: w.tag.clone(),
            clip,
        });
    }
    let out = out_path.to_path_buf();
    let deck = deck.to_string();
    let model = model.to_string();
    tokio::task::spawn_blocking(move || anki::write(&out, &deck, &model, &notes)).await?
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fsrs_progresses_intervals_monotonically_and_matches_desktop_json() {
        let now = 1_700_000_000_000i64;
        let c0 = create_empty_card(now);
        let c_good = schedule_next(&c0, now, 3);
        let c_easy = schedule_next(&c0, now, 4);
        assert!(c_easy.due > c_good.due);

        let w = Word {
            id: "serendipity".into(),
            word: "serendipity".into(),
            ipa: "ˌserənˈdɪpəti".into(),
            meaning: "意外发现珍奇事物的本领".into(),
            ctx: None,
            tag: "GRE".into(),
            sentence: "Pure serendipity brought us here.".into(),
            sentence_zh: Some("纯粹的机缘巧合把我们带到了这里。".into()),
            episode_id: "ep1".into(),
            episode_title: "Ep 1".into(),
            show_title: Some("Show".into()),
            start: 10.0,
            end: 13.0,
            added: now,
            card: c_easy,
        };
        let mut book = Book::default();
        book.words.insert(w.id.clone(), w);
        let json = serde_json::to_value(&book).unwrap();
        assert!(json["newToday"].is_u64());
        assert!(json["words"]["serendipity"]["episodeId"].is_string());
        assert!(json["words"]["serendipity"]["card"]["scheduled_days"].is_u64());
        assert!(to_csv(&book.words.values().cloned().collect::<Vec<_>>()).contains("serendipity"));
    }
}
