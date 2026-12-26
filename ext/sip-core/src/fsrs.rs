//! FSRS-5 spaced-repetition scheduler and desktop-compatible vocabulary models.
use chrono::Local;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

const FSRS_W: [f64; 19] = [
    0.40255, 1.18385, 3.173, 15.69105, 7.1949, 0.5345, 1.4604, 0.0046, 1.54575, 0.1192, 1.01925,
    1.9395, 0.11, 0.29605, 2.2698, 0.2315, 2.9898, 0.51655, 0.6621,
];
const REQUEST_RETENTION: f64 = 0.9;
const MAX_INTERVAL_DAYS: u32 = 36_500;
const DECAY: f64 = -0.5;
const FACTOR: f64 = 19.0 / 81.0; // (0.9^(-1/0.5) - 1) = 19/81 for FSRS-4.5/5
const MASTERED_DAYS: u32 = 21;

/// `SavedCard` uses exact snake_case matching `src/lib/words.ts`.
#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct SavedCard {
    pub due: i64,
    pub stability: f64,
    pub difficulty: f64,
    pub scheduled_days: u32,
    pub learning_steps: u32,
    pub reps: u32,
    pub lapses: u32,
    /// 0 = New, 1 = Learning, 2 = Review, 3 = Relearning
    pub state: u8,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub last_review: Option<i64>,
}

/// `Word` uses camelCase matching `src/lib/words.ts`.
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Word {
    pub id: String,
    pub word: String,
    #[serde(default)]
    pub ipa: String,
    #[serde(default)]
    pub meaning: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ctx: Option<String>,
    #[serde(default)]
    pub tag: String,
    #[serde(default)]
    pub sentence: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub sentence_zh: Option<String>,
    #[serde(default)]
    pub episode_id: String,
    #[serde(default)]
    pub episode_title: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub show_title: Option<String>,
    #[serde(default)]
    pub start: f64,
    #[serde(default)]
    pub end: f64,
    pub added: i64,
    pub card: SavedCard,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub struct DayLog {
    pub r: u32,
    pub a: u32,
    #[serde(default)]
    pub ids: Vec<String>,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Book {
    #[serde(default = "default_v")]
    pub v: u32,
    #[serde(default)]
    pub words: HashMap<String, Word>,
    #[serde(default = "today_str")]
    pub day: String,
    #[serde(default)]
    pub new_today: u32,
    #[serde(default)]
    pub log: HashMap<String, DayLog>,
    #[serde(default)]
    pub known: HashMap<String, i64>,
}

fn default_v() -> u32 {
    1
}

pub fn today_str() -> String {
    Local::now().format("%Y-%m-%d").to_string()
}

pub fn day_of_ms(ms: i64) -> String {
    chrono::DateTime::from_timestamp_millis(ms)
        .map(|d| d.with_timezone(&Local).format("%Y-%m-%d").to_string())
        .unwrap_or_else(today_str)
}

impl Default for Book {
    fn default() -> Self {
        Self {
            v: 1,
            words: HashMap::new(),
            day: today_str(),
            new_today: 0,
            log: HashMap::new(),
            known: HashMap::new(),
        }
    }
}

pub fn create_empty_card(now_ms: i64) -> SavedCard {
    SavedCard {
        due: now_ms,
        stability: 0.0,
        difficulty: 0.0,
        scheduled_days: 0,
        learning_steps: 0,
        reps: 0,
        lapses: 0,
        state: 0,
        last_review: None,
    }
}

fn clamp_d(d: f64) -> f64 {
    d.clamp(1.0, 10.0)
}

fn init_stability(g: u8) -> f64 {
    FSRS_W[(g as usize).saturating_sub(1).min(3)].max(0.1)
}

fn init_difficulty(g: u8) -> f64 {
    clamp_d(FSRS_W[4] - (FSRS_W[5] * (g as f64 - 1.0)).exp() + 1.0)
}

fn next_interval(s: f64) -> u32 {
    let raw = (s / FACTOR) * (REQUEST_RETENTION.powf(1.0 / DECAY) - 1.0);
    raw.round().clamp(1.0, MAX_INTERVAL_DAYS as f64) as u32
}

fn next_difficulty(d: f64, g: u8) -> f64 {
    let delta = -FSRS_W[6] * (g as f64 - 3.0);
    let next = d + delta * (10.0 - d) / 9.0;
    let d0_4 = init_difficulty(4);
    clamp_d(FSRS_W[7] * d0_4 + (1.0 - FSRS_W[7]) * next)
}

fn next_recall_stability(d: f64, s: f64, r: f64, g: u8) -> f64 {
    let hard_penalty = if g == 2 { FSRS_W[15] } else { 1.0 };
    let easy_bonus = if g == 4 { FSRS_W[16] } else { 1.0 };
    s * ((FSRS_W[8].exp()
        * (11.0 - d)
        * s.powf(-FSRS_W[9])
        * ((FSRS_W[10] * (1.0 - r)).exp() - 1.0)
        * hard_penalty
        * easy_bonus)
        + 1.0)
}

fn next_forget_stability(d: f64, s: f64, r: f64) -> f64 {
    (FSRS_W[11]
        * d.powf(-FSRS_W[12])
        * ((s + 1.0).powf(FSRS_W[13]) - 1.0)
        * (FSRS_W[14] * (1.0 - r)).exp())
    .max(0.1)
    .min(s)
}

/// FSRS-5 card scheduler (`grade`: 1=Again, 2=Hard, 3=Good, 4=Easy).
pub fn schedule_next(card: &SavedCard, now_ms: i64, grade: u8) -> SavedCard {
    let g = grade.clamp(1, 4);
    let elapsed_days = card
        .last_review
        .map(|lr| ((now_ms - lr).max(0) as f64) / 86_400_000.0)
        .unwrap_or(0.0);
    let mut next = card.clone();
    next.reps += 1;
    next.last_review = Some(now_ms);

    match card.state {
        0 => {
            next.difficulty = init_difficulty(g);
            next.stability = init_stability(g);
            match g {
                1 => {
                    next.state = 1;
                    next.learning_steps = 0;
                    next.scheduled_days = 0;
                    next.due = now_ms + 60_000;
                }
                2 => {
                    next.state = 1;
                    next.learning_steps = 1;
                    next.scheduled_days = 0;
                    next.due = now_ms + 6 * 60_000;
                }
                3 => {
                    next.state = 1;
                    next.learning_steps = 1;
                    next.scheduled_days = 0;
                    next.due = now_ms + 10 * 60_000;
                }
                _ => {
                    let ivl = next_interval(next.stability);
                    next.state = 2;
                    next.scheduled_days = ivl;
                    next.due = now_ms + (ivl as i64) * 86_400_000;
                }
            }
        }
        1 | 3 => {
            let s = if card.stability > 0.0 {
                card.stability
            } else {
                init_stability(g)
            };
            let d = if card.difficulty > 0.0 {
                card.difficulty
            } else {
                init_difficulty(g)
            };
            next.difficulty = next_difficulty(d, g);
            next.stability = if elapsed_days < 1.0 {
                (s * (FSRS_W[17] * (g as f64 - 3.0 + FSRS_W[18])).exp()).max(0.1)
            } else {
                let r = (1.0 + FACTOR * elapsed_days / s).powf(DECAY);
                if g == 1 {
                    next_forget_stability(next.difficulty, s, r)
                } else {
                    next_recall_stability(next.difficulty, s, r, g)
                }
            };
            match g {
                1 => {
                    next.learning_steps = 0;
                    next.scheduled_days = 0;
                    next.due = now_ms + 5 * 60_000;
                }
                2 => {
                    next.learning_steps = card.learning_steps;
                    next.scheduled_days = 0;
                    next.due = now_ms + 10 * 60_000;
                }
                _ => {
                    let ivl = next_interval(next.stability);
                    next.state = 2;
                    next.learning_steps = 0;
                    next.scheduled_days = ivl;
                    next.due = now_ms + (ivl as i64) * 86_400_000;
                }
            }
        }
        _ => {
            let s = card.stability.max(0.1);
            let d = card.difficulty.clamp(1.0, 10.0);
            let r = (1.0 + FACTOR * elapsed_days.max(0.0) / s).powf(DECAY);
            next.difficulty = next_difficulty(d, g);
            if g == 1 {
                next.lapses += 1;
                next.stability = next_forget_stability(next.difficulty, s, r);
                next.state = 3;
                next.learning_steps = 0;
                next.scheduled_days = 0;
                next.due = now_ms + 5 * 60_000;
            } else {
                next.stability = next_recall_stability(next.difficulty, s, r, g);
                let ivl = next_interval(next.stability);
                next.state = 2;
                next.scheduled_days = ivl;
                next.due = now_ms + (ivl as i64) * 86_400_000;
            }
        }
    }
    next
}

pub fn is_mastered(w: &Word) -> bool {
    w.card.state == 2 && w.card.scheduled_days >= MASTERED_DAYS
}

pub fn is_due(w: &Word, now_ms: i64) -> bool {
    w.card.state != 0 && w.card.due <= now_ms
}

pub fn review_queue(book: &Book, daily_new: u32, now_ms: i64) -> Vec<Word> {
    let mut due: Vec<Word> = book
        .words
        .values()
        .filter(|w| is_due(w, now_ms))
        .cloned()
        .collect();
    due.sort_by_key(|w| w.card.due);
    let today = today_str();
    let introduced = if book.day == today { book.new_today } else { 0 };
    let left = daily_new.saturating_sub(introduced) as usize;
    let mut fresh: Vec<Word> = book
        .words
        .values()
        .filter(|w| w.card.state == 0)
        .cloned()
        .collect();
    fresh.sort_by_key(|w| w.added);
    fresh.truncate(left);
    due.extend(fresh);
    due
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fsrs_progresses_intervals_monotonically_and_matches_desktop_json() {
        let now = 1_700_000_000_000_i64;
        let c0 = create_empty_card(now);
        let c_good = schedule_next(&c0, now, 3);
        let c_easy = schedule_next(&c0, now, 4);
        assert_eq!(c_good.state, 1);
        assert_eq!(c_easy.state, 2);
        assert!(c_easy.scheduled_days >= 1);
        let c_review = schedule_next(&c_easy, now + (c_easy.scheduled_days as i64) * 86_400_000, 3);
        assert!(c_review.scheduled_days > c_easy.scheduled_days);

        let mut book = Book::default();
        book.words.insert(
            "serendipity".into(),
            Word {
                id: "serendipity".into(),
                word: "serendipity".into(),
                ipa: "/ˌser.ənˈdɪp.ə.t̬i/".into(),
                meaning: "意外发现珍奇事物的运气".into(),
                ctx: Some("pure serendipity".into()),
                tag: "podcast".into(),
                sentence: "It was pure serendipity.".into(),
                sentence_zh: None,
                episode_id: "ep1".into(),
                episode_title: "Episode 1".into(),
                show_title: Some("Show".into()),
                start: 12.5,
                end: 15.0,
                added: now,
                card: c_easy,
            },
        );
        let json = serde_json::to_value(&book).unwrap();
        assert!(json["words"]["serendipity"]["card"]["scheduled_days"].is_u64());
    }
}
