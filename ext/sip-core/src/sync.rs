//! Conflict-free multi-domain sync payloads and semantic merge engine compatible with
//! Sip desktop `_sip/sync/*.json` over WebDAV or local cloud folders.
use crate::fsrs::{create_empty_card, day_of_ms, DayLog, SavedCard, Word};
use crate::model::{HighlightItem, PersonalFeed};
use crate::store::SipStore;
use anyhow::Result;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashSet};

pub const SYNC_PATH_SUBSCRIPTIONS: &str = "_sip/sync/subscriptions.json";
pub const SYNC_PATH_READING_STATE: &str = "_sip/sync/reading_state.json";
pub const SYNC_PATH_HIGHLIGHTS: &str = "_sip/sync/highlights.json";
pub const SYNC_PATH_VOCAB: &str = "_sip/sync/vocab.json";
pub const SYNC_PATH_SETTINGS: &str = "_sip/sync/settings.json";

const READ_STATE_WINDOW_MS: i64 = 180 * 24 * 60 * 60 * 1000;
const READ_STATE_MAX_ITEMS: usize = 50_000;

fn default_v1() -> u32 {
    1
}

pub fn norm_url(url: &str) -> String {
    url.trim().to_ascii_lowercase()
}

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct SyncedBookmark {
    pub saved_at: i64,
    #[serde(default)]
    pub note: Option<String>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SubscriptionsSyncPayload {
    #[serde(default = "default_v1")]
    pub version: u32,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub personal_feeds: BTreeMap<String, PersonalFeed>,
    #[serde(default)]
    pub deleted_feeds: BTreeMap<String, i64>,
    #[serde(default)]
    pub deleted_feed_urls: BTreeMap<String, i64>,
    #[serde(default)]
    pub qiaomu_overrides: BTreeMap<String, serde_json::Value>,
    #[serde(default)]
    pub feed_folders: Vec<String>,
    #[serde(default)]
    pub deleted_folders: BTreeMap<String, i64>,
    #[serde(default)]
    pub media_show_groups: BTreeMap<String, String>,
    #[serde(default)]
    pub media_show_names: BTreeMap<String, String>,
    #[serde(default)]
    pub subscription_order: BTreeMap<String, Vec<String>>,
    #[serde(default)]
    pub org_updated_at: i64,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReadingStateSyncPayload {
    #[serde(default = "default_v1")]
    pub version: u32,
    #[serde(default)]
    pub read_state: BTreeMap<String, i64>,
    #[serde(default)]
    pub bookmarks: BTreeMap<String, SyncedBookmark>,
    #[serde(default)]
    pub deleted_bookmarks: BTreeMap<String, i64>,
    #[serde(default)]
    pub article_meta: BTreeMap<String, serde_json::Value>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HighlightsSyncPayload {
    #[serde(default = "default_v1")]
    pub version: u32,
    #[serde(default)]
    pub highlights: BTreeMap<String, HighlightItem>,
    #[serde(default)]
    pub deleted_highlights: BTreeMap<String, i64>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VocabSyncPayload {
    #[serde(default = "default_v1")]
    pub version: u32,
    #[serde(default)]
    pub words: BTreeMap<String, Word>,
    #[serde(default)]
    pub deleted_words: BTreeMap<String, i64>,
    #[serde(default)]
    pub log: BTreeMap<String, DayLog>,
    #[serde(default)]
    pub known: BTreeMap<String, i64>,
    #[serde(default)]
    pub known_words: BTreeMap<String, i64>,
    #[serde(default)]
    pub deleted_known_words: BTreeMap<String, i64>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SettingsSyncPayload {
    #[serde(default = "default_v1")]
    pub version: u32,
    #[serde(default)]
    pub values: BTreeMap<String, serde_json::Value>,
    #[serde(default)]
    pub updated_at: i64,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncBundle {
    #[serde(default)]
    pub subscriptions: Option<SubscriptionsSyncPayload>,
    #[serde(default)]
    pub reading_state: Option<ReadingStateSyncPayload>,
    #[serde(default)]
    pub highlights: Option<HighlightsSyncPayload>,
    #[serde(default)]
    pub vocab: Option<VocabSyncPayload>,
    #[serde(default)]
    pub settings: Option<SettingsSyncPayload>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncMergeReport {
    pub subscriptions_synced: usize,
    pub reading_state_synced: usize,
    pub highlights_synced: usize,
    pub vocab_synced: usize,
    pub settings_synced: bool,
    pub merged_bundle: SyncBundle,
}

fn word_activity_ts(w: &Word) -> i64 {
    w.card.last_review.unwrap_or(0).max(w.added)
}

pub fn merge_two_words(a: &Word, b: &Word) -> Word {
    let a_rev = a.card.last_review.unwrap_or(0);
    let b_rev = b.card.last_review.unwrap_or(0);
    let b_wins = (b_rev, b.card.reps, b.added) > (a_rev, a.card.reps, a.added);
    let mut out = if b_wins { b.clone() } else { a.clone() };
    let other = if b_wins { a } else { b };
    if out.ipa.is_empty() && !other.ipa.is_empty() {
        out.ipa = other.ipa.clone();
    }
    if out.meaning.is_empty() && !other.meaning.is_empty() {
        out.meaning = other.meaning.clone();
    }
    if out.ctx.is_none() && other.ctx.is_some() {
        out.ctx = other.ctx.clone();
    }
    if out.sentence.is_empty() && !other.sentence.is_empty() {
        out.sentence = other.sentence.clone();
        out.sentence_zh = other.sentence_zh.clone();
        out.episode_id = other.episode_id.clone();
        out.episode_title = other.episode_title.clone();
        out.show_title = other.show_title.clone();
        out.start = other.start;
        out.end = other.end;
    }
    out
}

pub fn export_local_sync_bundle(store: &SipStore, now_ms: i64) -> Result<SyncBundle> {
    let mut personal_feeds = BTreeMap::new();
    let mut max_feed_ts = 0i64;
    for mut f in store.list_feeds()? {
        max_feed_ts = max_feed_ts.max(f.updated_at).max(f.created_at);
        f.unread_count = 0;
        f.article_count = 0;
        f.latest_published_ts = 0;
        f.last_error = None;
        personal_feeds.insert(norm_url(&f.url), f);
    }
    let deleted_feeds: BTreeMap<String, i64> = store.list_tombstones("feed")?.into_iter().collect();
    let deleted_feed_urls: BTreeMap<String, i64> =
        store.list_tombstones("feed_url")?.into_iter().collect();

    let min_ts = now_ms - READ_STATE_WINDOW_MS;
    let read_state: BTreeMap<String, i64> = store
        .list_read_state_recent(min_ts, READ_STATE_MAX_ITEMS)?
        .into_iter()
        .collect();
    let bookmarks: BTreeMap<String, SyncedBookmark> = store
        .list_bookmarks_raw()?
        .into_iter()
        .map(|(id, saved_at, note)| (id, SyncedBookmark { saved_at, note }))
        .collect();
    let deleted_bookmarks: BTreeMap<String, i64> =
        store.list_tombstones("bookmark")?.into_iter().collect();

    let highlights: BTreeMap<String, HighlightItem> = store
        .list_highlights(None, None)?
        .into_iter()
        .filter(|h| h.source_kind != "book")
        .map(|h| (h.id.clone(), h))
        .collect();
    let deleted_highlights: BTreeMap<String, i64> =
        store.list_tombstones("highlight")?.into_iter().collect();

    let mut words = BTreeMap::new();
    let mut log: BTreeMap<String, DayLog> = BTreeMap::new();
    for row in store.list_words()? {
        let key = row.word.trim().to_ascii_lowercase();
        let w = Word {
            id: key.clone(),
            word: row.word.clone(),
            ipa: row.ipa.clone(),
            meaning: row.meaning.clone(),
            ctx: if row.context.is_empty() {
                None
            } else {
                Some(row.context.clone())
            },
            tag: row.tag.clone(),
            sentence: row.context.clone(),
            sentence_zh: None,
            episode_id: String::new(),
            episode_title: String::new(),
            show_title: None,
            start: 0.0,
            end: 0.0,
            added: row.created_at,
            card: row.card.clone(),
        };
        if let Some(last_rev) = row.card.last_review {
            let d = day_of_ms(last_rev);
            let entry = log.entry(d).or_default();
            entry.r = entry.r.max(row.card.reps.min(20));
            if !entry.ids.contains(&key) {
                entry.ids.push(key.clone());
            }
        }
        words.insert(key, w);
    }
    let deleted_words: BTreeMap<String, i64> = store.list_tombstones("vocab")?.into_iter().collect();

    let settings_values = store.get_portable_settings_map()?;
    let settings_ts = store
        .get_kv("sip_settings_updated_at")?
        .and_then(|s| s.parse::<i64>().ok())
        .unwrap_or(0);

    Ok(SyncBundle {
        subscriptions: Some(SubscriptionsSyncPayload {
            version: 1,
            updated_at: max_feed_ts,
            personal_feeds,
            deleted_feeds,
            deleted_feed_urls,
            org_updated_at: max_feed_ts,
            ..Default::default()
        }),
        reading_state: Some(ReadingStateSyncPayload {
            version: 1,
            read_state,
            bookmarks,
            deleted_bookmarks,
            article_meta: BTreeMap::new(),
        }),
        highlights: Some(HighlightsSyncPayload {
            version: 1,
            highlights,
            deleted_highlights,
        }),
        vocab: Some(VocabSyncPayload {
            version: 1,
            words,
            deleted_words,
            log,
            ..Default::default()
        }),
        settings: Some(SettingsSyncPayload {
            version: 1,
            values: settings_values,
            updated_at: settings_ts,
        }),
    })
}

pub fn merge_remote_sync_bundle(
    store: &mut SipStore,
    remote: &SyncBundle,
    now_ms: i64,
) -> Result<SyncMergeReport> {
    let local = export_local_sync_bundle(store, now_ms)?;
    let mut report = SyncMergeReport::default();

    // 1. Subscriptions
    let local_sub = local.subscriptions.unwrap_or_default();
    let remote_sub = remote.subscriptions.clone().unwrap_or_default();
    let mut del_ids = local_sub.deleted_feeds.clone();
    for (k, &v) in &remote_sub.deleted_feeds {
        let e = del_ids.entry(k.clone()).or_insert(0);
        if v > *e {
            *e = v;
        }
    }
    let mut del_urls = local_sub.deleted_feed_urls.clone();
    for (k, &v) in &remote_sub.deleted_feed_urls {
        let e = del_urls.entry(k.clone()).or_insert(0);
        if v > *e {
            *e = v;
        }
    }
    let all_urls: HashSet<String> = local_sub
        .personal_feeds
        .keys()
        .chain(remote_sub.personal_feeds.keys())
        .cloned()
        .collect();
    let mut merged_feeds = BTreeMap::new();
    for u in all_urls {
        let l = local_sub.personal_feeds.get(&u);
        let r = remote_sub.personal_feeds.get(&u);
        let winner = match (l, r) {
            (Some(lf), Some(rf)) => {
                if rf.updated_at.max(rf.created_at) > lf.updated_at.max(lf.created_at) {
                    rf.clone()
                } else {
                    lf.clone()
                }
            }
            (Some(lf), None) => lf.clone(),
            (None, Some(rf)) => rf.clone(),
            (None, None) => continue,
        };
        let feed_ts = winner.updated_at.max(winner.created_at);
        let del_ts = del_urls
            .get(&u)
            .copied()
            .unwrap_or(0)
            .max(del_ids.get(&winner.id).copied().unwrap_or(0));
        if del_ts > feed_ts {
            if let Some(lf) = l {
                store.remove_feed_with_tombstone(&lf.id, del_ts)?;
                report.subscriptions_synced += 1;
            }
            continue;
        }
        if l.map(|lf| lf.title != winner.title || lf.group_name != winner.group_name)
            .unwrap_or(true)
        {
            store.upsert_feed(&winner)?;
            report.subscriptions_synced += 1;
        }
        merged_feeds.insert(u, winner);
    }
    for (k, &ts) in &del_ids {
        store.record_tombstone("feed", k, ts)?;
    }
    for (k, &ts) in &del_urls {
        store.record_tombstone("feed_url", k, ts)?;
    }
    let mut merged_sub = remote_sub;
    merged_sub.version = 1;
    merged_sub.updated_at = local_sub.updated_at.max(merged_sub.updated_at);
    merged_sub.org_updated_at = local_sub.org_updated_at.max(merged_sub.org_updated_at);
    merged_sub.personal_feeds = merged_feeds;
    merged_sub.deleted_feeds = del_ids;
    merged_sub.deleted_feed_urls = del_urls;

    // 2. Reading State & Bookmarks
    let local_rs = local.reading_state.unwrap_or_default();
    let remote_rs = remote.reading_state.clone().unwrap_or_default();
    let min_ts = now_ms - READ_STATE_WINDOW_MS;
    let mut merged_reads = local_rs.read_state.clone();
    for (aid, &rts) in &remote_rs.read_state {
        if rts < min_ts {
            continue;
        }
        let lts = merged_reads.get(aid).copied().unwrap_or(0);
        if rts > lts {
            merged_reads.insert(aid.clone(), rts);
            store.mark_read(aid, rts)?;
            report.reading_state_synced += 1;
        }
    }
    let mut del_bm = local_rs.deleted_bookmarks.clone();
    for (k, &v) in &remote_rs.deleted_bookmarks {
        let e = del_bm.entry(k.clone()).or_insert(0);
        if v > *e {
            *e = v;
        }
        store.record_tombstone("bookmark", k, *e)?;
    }
    let all_bm: HashSet<String> = local_rs
        .bookmarks
        .keys()
        .chain(remote_rs.bookmarks.keys())
        .cloned()
        .collect();
    let mut merged_bm = BTreeMap::new();
    for aid in all_bm {
        let l = local_rs.bookmarks.get(&aid);
        let r = remote_rs.bookmarks.get(&aid);
        let winner = match (l, r) {
            (Some(lb), Some(rb)) => {
                if rb.saved_at > lb.saved_at {
                    rb.clone()
                } else {
                    lb.clone()
                }
            }
            (Some(lb), None) => lb.clone(),
            (None, Some(rb)) => rb.clone(),
            (None, None) => continue,
        };
        let del_ts = del_bm.get(&aid).copied().unwrap_or(0);
        if del_ts > winner.saved_at {
            if l.is_some() {
                store.set_bookmark_with_note(&aid, false, None, del_ts)?;
                report.reading_state_synced += 1;
            }
            continue;
        }
        if l != Some(&winner) {
            store.set_bookmark_with_note(&aid, true, winner.note.as_deref(), winner.saved_at)?;
            report.reading_state_synced += 1;
        }
        merged_bm.insert(aid, winner);
    }
    let mut merged_rs = remote_rs;
    merged_rs.version = 1;
    merged_rs.read_state = merged_reads;
    merged_rs.bookmarks = merged_bm;
    merged_rs.deleted_bookmarks = del_bm;

    // 3. Highlights
    let local_hl = local.highlights.unwrap_or_default();
    let remote_hl = remote.highlights.clone().unwrap_or_default();
    let mut del_hl = local_hl.deleted_highlights.clone();
    for (k, &v) in &remote_hl.deleted_highlights {
        let e = del_hl.entry(k.clone()).or_insert(0);
        if v > *e {
            *e = v;
        }
        store.record_tombstone("highlight", k, *e)?;
    }
    let all_hl: HashSet<String> = local_hl
        .highlights
        .keys()
        .chain(remote_hl.highlights.keys())
        .cloned()
        .collect();
    let mut merged_hl_map = BTreeMap::new();
    for hid in all_hl {
        let l = local_hl.highlights.get(&hid);
        let r = remote_hl.highlights.get(&hid);
        let winner = match (l, r) {
            (Some(lh), Some(rh)) => {
                let mut m = lh.clone();
                if rh.note.len() > m.note.len() || (m.note.is_empty() && !rh.note.is_empty()) {
                    m.note = rh.note.clone();
                }
                if m.quote_zh.is_empty() && !rh.quote_zh.is_empty() {
                    m.quote_zh = rh.quote_zh.clone();
                }
                for tag in &rh.tags {
                    if !m.tags.contains(tag) {
                        m.tags.push(tag.clone());
                    }
                }
                if rh.created_at > m.created_at {
                    m.color = rh.color.clone();
                }
                m
            }
            (Some(lh), None) => lh.clone(),
            (None, Some(rh)) => rh.clone(),
            (None, None) => continue,
        };
        let del_ts = del_hl.get(&hid).copied().unwrap_or(0);
        if del_ts > winner.created_at {
            if l.is_some() {
                store.delete_highlight(&hid, del_ts)?;
                report.highlights_synced += 1;
            }
            continue;
        }
        if l != Some(&winner) {
            store.upsert_highlight(&winner)?;
            report.highlights_synced += 1;
        }
        merged_hl_map.insert(hid, winner);
    }
    let merged_hl = HighlightsSyncPayload {
        version: 1,
        highlights: merged_hl_map,
        deleted_highlights: del_hl,
    };

    // 4. Vocab (FSRS-5 cards + meaning + context)
    let local_vb = local.vocab.unwrap_or_default();
    let remote_vb = remote.vocab.clone().unwrap_or_default();
    let mut del_words = local_vb.deleted_words.clone();
    for (k, &v) in &remote_vb.deleted_words {
        let e = del_words.entry(k.clone()).or_insert(0);
        if v > *e {
            *e = v;
        }
        store.record_tombstone("vocab", k, *e)?;
    }
    let all_words: HashSet<String> = local_vb
        .words
        .keys()
        .chain(remote_vb.words.keys())
        .cloned()
        .collect();
    let mut merged_words = BTreeMap::new();
    for wkey in all_words {
        let l = local_vb.words.get(&wkey);
        let r = remote_vb.words.get(&wkey);
        let winner = match (l, r) {
            (Some(lw), Some(rw)) => merge_two_words(lw, rw),
            (Some(lw), None) => lw.clone(),
            (None, Some(rw)) => rw.clone(),
            (None, None) => continue,
        };
        let del_ts = del_words
            .get(&wkey)
            .copied()
            .unwrap_or(0)
            .max(del_words.get(&winner.id).copied().unwrap_or(0));
        if del_ts > word_activity_ts(&winner) {
            if l.is_some() {
                store.delete_word_with_tombstone(&wkey, del_ts)?;
                report.vocab_synced += 1;
            }
            continue;
        }
        let need_apply = match l {
            None => true,
            Some(lw) => {
                lw.meaning != winner.meaning
                    || lw.ipa != winner.ipa
                    || lw.card.due != winner.card.due
                    || lw.card.reps != winner.card.reps
                    || lw.card.state != winner.card.state
            }
        };
        if need_apply {
            let ctx = winner
                .ctx
                .as_deref()
                .filter(|s| !s.is_empty())
                .unwrap_or(&winner.sentence);
            let card: SavedCard = if winner.card.due > 0 {
                winner.card.clone()
            } else {
                create_empty_card(winner.added.max(now_ms))
            };
            store.upsert_word_full(
                &winner.word,
                ctx,
                &winner.meaning,
                &winner.ipa,
                &winner.tag,
                winner.added.max(1),
                &card,
            )?;
            report.vocab_synced += 1;
        }
        merged_words.insert(wkey, winner);
    }
    let mut merged_log = local_vb.log.clone();
    for (day, rlog) in &remote_vb.log {
        let entry = merged_log.entry(day.clone()).or_default();
        entry.r = entry.r.max(rlog.r);
        entry.a = entry.a.max(rlog.a);
        for id in &rlog.ids {
            if !entry.ids.contains(id) {
                entry.ids.push(id.clone());
            }
        }
    }
    let mut merged_vb = remote_vb;
    merged_vb.version = 1;
    merged_vb.words = merged_words;
    merged_vb.deleted_words = del_words;
    merged_vb.log = merged_log;

    // 5. Portable Settings
    let local_st = local.settings.unwrap_or_default();
    let remote_st = remote.settings.clone().unwrap_or_default();
    let (merged_settings_vals, merged_settings_ts) =
        if remote_st.updated_at > local_st.updated_at && !remote_st.values.is_empty() {
            let mut m = local_st.values.clone();
            for (k, v) in &remote_st.values {
                m.insert(k.clone(), v.clone());
            }
            if m != local_st.values {
                store.save_portable_settings_map(&m, remote_st.updated_at)?;
                report.settings_synced = true;
            }
            (m, remote_st.updated_at)
        } else {
            let mut m = remote_st.values.clone();
            for (k, v) in &local_st.values {
                m.insert(k.clone(), v.clone());
            }
            (m, local_st.updated_at.max(remote_st.updated_at))
        };

    report.merged_bundle = SyncBundle {
        subscriptions: Some(merged_sub),
        reading_state: Some(merged_rs),
        highlights: Some(merged_hl),
        vocab: Some(merged_vb),
        settings: Some(SettingsSyncPayload {
            version: 1,
            values: merged_settings_vals,
            updated_at: merged_settings_ts,
        }),
    };
    Ok(report)
}
