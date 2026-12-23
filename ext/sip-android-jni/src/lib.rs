//! JNI entry points for Sip Android to call shared Rust logic in `sip-core`.
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_TRUE};
use jni::JNIEnv;
use serde::{Deserialize, Serialize};
use sip_core::{parse_feed_xml, parse_opml, sha256_short, PersonalFeed, RssArticle, SipStore};
use std::path::Path;
use std::sync::{Mutex, OnceLock};

static STORE: OnceLock<Mutex<Option<SipStore>>> = OnceLock::new();

fn store_lock() -> &'static Mutex<Option<SipStore>> {
    STORE.get_or_init(|| Mutex::new(None))
}

fn with_store<T>(f: impl FnOnce(&mut SipStore) -> anyhow::Result<T>) -> Result<T, String> {
    let mut guard = store_lock()
        .lock()
        .map_err(|_| "SipStore 锁已被污染".to_string())?;
    let store = guard
        .as_mut()
        .ok_or_else(|| "SipStore 尚未初始化".to_string())?;
    f(store).map_err(|e| e.to_string())
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct BridgeResponse<T: Serialize> {
    ok: bool,
    data: Option<T>,
    error: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ParsedFeedPayload {
    title: String,
    site_url: Option<String>,
    articles: Vec<RssArticle>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SyncFeedResult {
    feed_id: String,
    title: String,
    added: usize,
    audio_items: Vec<RssArticle>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LegacyImport {
    feeds: Vec<PersonalFeed>,
    articles: Vec<RssArticle>,
}

fn import_legacy(store: &mut SipStore, batch: &LegacyImport, now_ms: i64) -> anyhow::Result<usize> {
    for feed in &batch.feeds {
        store.upsert_feed(feed)?;
    }
    store.upsert_articles(&batch.articles, now_ms)?;
    for article in &batch.articles {
        if article.is_read {
            store.mark_read(&article.id, now_ms)?;
        }
        if article.is_bookmarked {
            store.set_bookmark(&article.id, true, now_ms)?;
        }
    }
    Ok(batch.articles.len())
}

/// Idempotent import: a failed batch can be retried without losing read or saved state.
#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_importLegacyJson(
    mut env: JNIEnv,
    _class: JClass,
    payload: JString,
    now_ms: jlong,
) -> jstring {
    let res = get_string(&mut env, &payload).and_then(|raw| {
        let batch: LegacyImport = serde_json::from_str(&raw).map_err(|e| e.to_string())?;
        with_store(|s| import_legacy(s, &batch, now_ms))
    });
    to_jstring(&mut env, res)
}

#[cfg(test)]
mod legacy_tests {
    use super::*;

    #[test]
    fn retries_preserve_read_and_bookmark_state_without_duplicates() {
        let mut store = SipStore::open_in_memory().unwrap();
        let feed = PersonalFeed {
            id: "feed:test".into(), title: "旧订阅".into(), url: "https://example.org/rss".into(),
            ..Default::default()
        };
        let article = RssArticle {
            id: "legacy:article".into(), source_id: feed.id.clone(), source_name: feed.title.clone(),
            origin: "personal".into(), title: "旧文章".into(), link: "https://example.org/1".into(),
            is_read: true, is_bookmarked: true, ..Default::default()
        };
        let batch = LegacyImport { feeds: vec![feed], articles: vec![article] };
        assert_eq!(import_legacy(&mut store, &batch, 1000).unwrap(), 1);
        assert_eq!(import_legacy(&mut store, &batch, 2000).unwrap(), 1);
        let feeds = store.list_feeds().unwrap();
        assert_eq!(feeds.len(), 1);
        assert_eq!(feeds[0].article_count, 1);
        assert_eq!(feeds[0].unread_count, 0);
        let saved = store.list_articles(None, true, 10).unwrap();
        assert_eq!(saved.len(), 1);
        assert!(saved[0].is_read);
    }
}

fn to_jstring<T: Serialize>(env: &mut JNIEnv, result: Result<T, String>) -> jstring {
    let payload = match result {
        Ok(data) => BridgeResponse {
            ok: true,
            data: Some(data),
            error: None,
        },
        Err(err) => BridgeResponse {
            ok: false,
            data: None,
            error: Some(err),
        },
    };
    let json = serde_json::to_string(&payload)
        .unwrap_or_else(|e| format!(r#"{{"ok":false,"data":null,"error":"{e}"}}"#));
    env.new_string(json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn get_string(env: &mut JNIEnv, input: &JString) -> Result<String, String> {
    env.get_string(input)
        .map(|s| s.into())
        .map_err(|e| format!("JNI 字符串读取失败：{e}"))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_parseOpmlJson(
    mut env: JNIEnv,
    _class: JClass,
    xml: JString,
) -> jstring {
    let res = get_string(&mut env, &xml)
        .and_then(|raw| parse_opml(&raw).map_err(|e| e.to_string()));
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_parseFeedXmlJson(
    mut env: JNIEnv,
    _class: JClass,
    feed_id: JString,
    feed_url: JString,
    fallback_title: JString,
    xml: JString,
) -> jstring {
    let res = (|| -> Result<ParsedFeedPayload, String> {
        let fid = get_string(&mut env, &feed_id)?;
        let furl = get_string(&mut env, &feed_url)?;
        let ftitle = get_string(&mut env, &fallback_title)?;
        let raw_xml = get_string(&mut env, &xml)?;
        let (title, site_url, articles) =
            parse_feed_xml(&fid, &furl, &ftitle, &raw_xml).map_err(|e| e.to_string())?;
        Ok(ParsedFeedPayload {
            title,
            site_url,
            articles,
        })
    })();
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_initStoreJson(
    mut env: JNIEnv,
    _class: JClass,
    db_path: JString,
) -> jstring {
    let res = (|| -> Result<bool, String> {
        let path = get_string(&mut env, &db_path)?;
        let store = SipStore::open(Path::new(&path)).map_err(|e| e.to_string())?;
        let mut guard = store_lock()
            .lock()
            .map_err(|_| "SipStore 锁已被污染".to_string())?;
        *guard = Some(store);
        Ok(true)
    })();
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_upsertFeedAndArticlesJson(
    mut env: JNIEnv,
    _class: JClass,
    feed_url: JString,
    fallback_title: JString,
    group_name: JString,
    xml: JString,
    now_ms: jlong,
) -> jstring {
    let res = (|| -> Result<SyncFeedResult, String> {
        let furl = get_string(&mut env, &feed_url)?;
        let ftitle = get_string(&mut env, &fallback_title)?;
        let gname = get_string(&mut env, &group_name)?;
        let raw_xml = get_string(&mut env, &xml)?;
        let fid = format!("feed:{}", sha256_short(&furl.trim().to_lowercase()));
        let (title, site_url, articles) =
            parse_feed_xml(&fid, &furl, &ftitle, &raw_xml).map_err(|e| e.to_string())?;
        let audio_items: Vec<RssArticle> = articles
            .iter()
            .filter(|a| a.audio_url.as_deref().is_some_and(|u| u.starts_with("https://")))
            .cloned()
            .collect();
        let feed = PersonalFeed {
            id: fid.clone(),
            title: title.clone(),
            url: furl,
            group_name: gname,
            site_url,
            updated_at: now_ms,
            feed_kind: "rss".to_string(),
            created_at: now_ms,
            ..Default::default()
        };
        let added = with_store(|s| {
            s.upsert_feed(&feed)?;
            s.upsert_articles(&articles, now_ms)
        })?;
        Ok(SyncFeedResult {
            feed_id: fid,
            title,
            added,
            audio_items,
        })
    })();
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_importOpmlToStoreJson(
    mut env: JNIEnv,
    _class: JClass,
    xml: JString,
    now_ms: jlong,
) -> jstring {
    let res = (|| -> Result<usize, String> {
        let raw = get_string(&mut env, &xml)?;
        let entries = parse_opml(&raw).map_err(|e| e.to_string())?;
        with_store(|s| {
            let mut imported = 0usize;
            for e in entries {
                if !e.url.starts_with("https://") {
                    continue;
                }
                let feed = PersonalFeed {
                    id: format!("feed:{}", sha256_short(&e.url.trim().to_lowercase())),
                    title: if e.title.is_empty() { e.url.clone() } else { e.title },
                    url: e.url,
                    group_name: e.group_name,
                    site_url: e.site_url,
                    feed_kind: "rss".to_string(),
                    created_at: now_ms,
                    ..Default::default()
                };
                s.upsert_feed(&feed)?;
                imported += 1;
            }
            Ok(imported)
        })
    })();
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_listFeedsJson(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let res = with_store(|s| s.list_feeds());
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_removeFeedJson(
    mut env: JNIEnv,
    _class: JClass,
    feed_id: JString,
) -> jstring {
    let res = (|| -> Result<bool, String> {
        let fid = get_string(&mut env, &feed_id)?;
        with_store(|s| s.remove_feed(&fid))?;
        Ok(true)
    })();
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_listArticlesJson(
    mut env: JNIEnv,
    _class: JClass,
    source_id: JString,
    bookmarked_only: jboolean,
    limit: jint,
) -> jstring {
    let res = (|| -> Result<Vec<RssArticle>, String> {
        let sid = get_string(&mut env, &source_id)?;
        let filter = if sid.trim().is_empty() { None } else { Some(sid.as_str()) };
        let bm = bookmarked_only == JNI_TRUE;
        let lim = limit.max(1).min(500) as usize;
        with_store(|s| s.list_articles(filter, bm, lim))
    })();
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_searchArticlesJson(
    mut env: JNIEnv,
    _class: JClass,
    query: JString,
    limit: jint,
) -> jstring {
    let res = (|| -> Result<Vec<RssArticle>, String> {
        let q = get_string(&mut env, &query)?;
        let lim = limit.max(1).min(200) as usize;
        with_store(|s| s.search_articles(&q, lim))
    })();
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_markReadJson(
    mut env: JNIEnv,
    _class: JClass,
    article_id: JString,
    now_ms: jlong,
) -> jstring {
    let res = (|| -> Result<bool, String> {
        let aid = get_string(&mut env, &article_id)?;
        with_store(|s| s.mark_read(&aid, now_ms))?;
        Ok(true)
    })();
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_setBookmarkJson(
    mut env: JNIEnv,
    _class: JClass,
    article_id: JString,
    bookmarked: jboolean,
    now_ms: jlong,
) -> jstring {
    let res = (|| -> Result<bool, String> {
        let aid = get_string(&mut env, &article_id)?;
        with_store(|s| s.set_bookmark(&aid, bookmarked == JNI_TRUE, now_ms))?;
        Ok(true)
    })();
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_saveClipJson(
    mut env: JNIEnv,
    _class: JClass,
    url: JString,
    title: JString,
    body: JString,
    now_ms: jlong,
) -> jstring {
    let res = (|| -> Result<String, String> {
        let link = get_string(&mut env, &url)?;
        let ttl = get_string(&mut env, &title)?;
        let text = get_string(&mut env, &body)?;
        let key = if link.trim().is_empty() {
            format!("clip:{}", sha256_short(&format!("{now_ms}|{ttl}|{text}")))
        } else {
            format!("clip:{}", sha256_short(link.trim()))
        };
        let article = RssArticle {
            id: key.clone(),
            source_id: "clip:share".to_string(),
            source_name: "分享剪藏".to_string(),
            origin: "personal".to_string(),
            title: ttl,
            summary: text.chars().take(220).collect(),
            link,
            published_ts: now_ms,
            content_html: Some(text),
            ..Default::default()
        };
        with_store(|s| {
            s.upsert_articles(&[article], now_ms)?;
            s.set_bookmark(&key, true, now_ms)?;
            Ok(key)
        })
    })();
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_upsertWordJson(
    mut env: JNIEnv,
    _class: JClass,
    word: JString,
    context: JString,
    meaning: JString,
    now_ms: jlong,
) -> jstring {
    let res = (|| -> Result<sip_core::VocabCardRow, String> {
        let w = get_string(&mut env, &word)?;
        let ctx = get_string(&mut env, &context)?;
        let m = get_string(&mut env, &meaning)?;
        with_store(|s| s.upsert_word(&w, &ctx, &m, now_ms))
    })();
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_reviewWordJson(
    mut env: JNIEnv,
    _class: JClass,
    word: JString,
    grade: jint,
    now_ms: jlong,
) -> jstring {
    let res = (|| -> Result<sip_core::VocabCardRow, String> {
        let w = get_string(&mut env, &word)?;
        let g = grade.clamp(1, 4) as u8;
        with_store(|s| s.review_word(&w, g, now_ms))
    })();
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_listWordsJson(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let res = with_store(|s| s.list_words());
    to_jstring(&mut env, res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ai_qiaomu_sip_SipCoreBridge_deleteWordJson(
    mut env: JNIEnv,
    _class: JClass,
    word: JString,
) -> jstring {
    let res = (|| -> Result<bool, String> {
        let w = get_string(&mut env, &word)?;
        with_store(|s| s.delete_word(&w))?;
        Ok(true)
    })();
    to_jstring(&mut env, res)
}
