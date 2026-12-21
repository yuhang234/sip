//! JNI entry points for Sip Android to call shared Rust logic in `sip-core`.
use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use serde::Serialize;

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
