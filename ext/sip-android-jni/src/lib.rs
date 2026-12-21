//! JNI entry points for Sip Android to call shared Rust logic in `sip-core`.
use jni::objects::{JClass, JString};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;
use serde::Serialize;
use sip_core::SipStore;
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
    articles: Vec<sip_core::RssArticle>,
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
        .and_then(|raw| sip_core::parse_opml(&raw).map_err(|e| e.to_string()));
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
            sip_core::parse_feed_xml(&fid, &furl, &ftitle, &raw_xml).map_err(|e| e.to_string())?;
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
