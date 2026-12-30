//! Ponte tra l'app Android e `argos-core`: un'operazione con due testi in
//! ingresso e un testo in uscita. Le regole restano le stesse di Windows.

use argos_core::{
    config::{self, Platform},
    icons,
    policy::{is_google_sign_in, Destination},
    release,
};
use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};
use serde_json::json;
use url::Url;

const DISPLAY_MODE: &str = include_str!("../../../app/src/desktop/display_mode.js");

pub fn call(op: &str, a: &str, b: &str) -> Option<String> {
    let platform = || serde_json::from_str::<Platform>(a).ok();
    let list = |urls: Vec<Url>| json!(urls.iter().map(Url::as_str).collect::<Vec<_>>());
    Some(match op {
        "parse" => match config::parse(a) {
            Ok(list) => json!({ "ok": list }),
            Err(e) => json!({ "error": e.to_string() }),
        }
        .to_string(),
        "destination" => {
            let url = Url::parse(b).ok()?;
            match platform()?.destination(&url) {
                _ if is_google_sign_in(&url) => "google",
                Destination::Inside => "inside",
                Destination::System => "system",
                Destination::Blocked => "blocked",
            }
            .to_string()
        }
        "owns" => platform()?.owns(&Url::parse(b).ok()?).to_string(),
        "origins" => json!(platform()?.origin_rules()).to_string(),
        "page-icons" => {
            let links = icons::from_html(a, &Url::parse(b).ok()?);
            json!({ "manifest": links.manifest.as_ref().map(Url::as_str), "icons": list(links.icons) }).to_string()
        }
        "manifest-icons" => list(icons::from_manifest(a, &Url::parse(b).ok()?)).to_string(),
        "new-version" => release::from_location(a).filter(|v| release::is_newer(v, b))?.to_string(),
        "latest" => release::LATEST.to_string(),
        "display-mode" => DISPLAY_MODE.to_string(),
        _ => return None,
    })
}

#[no_mangle]
pub extern "system" fn Java_argos_Core_call<'a>(
    mut env: JNIEnv<'a>,
    _: JClass<'a>,
    op: JString<'a>,
    a: JString<'a>,
    b: JString<'a>,
) -> jstring {
    let mut text = |s: &JString| env.get_string(s).map(String::from).unwrap_or_default();
    let (op, a, b) = (text(&op), text(&a), text(&b));
    call(&op, &a, &b)
        .and_then(|out| env.new_string(out).ok())
        .map_or(std::ptr::null_mut(), |s| s.into_raw())
}

#[cfg(test)]
mod tests {
    use super::call;

    #[test]
    fn answers_like_the_windows_app() {
        let list = call("parse", r#"{"piattaforme":[{"nome":"A","url":"https://a.example"}]}"#, "").unwrap();
        let p = serde_json::from_str::<serde_json::Value>(&list).unwrap()["ok"][0].to_string();
        let go = |url| call("destination", &p, url);
        assert_eq!(go("https://a.example/x").as_deref(), Some("inside"));
        assert_eq!(go("https://b.example/").as_deref(), Some("system"));
        assert_eq!(go("https://accounts.google.com/x").as_deref(), Some("google"));
        assert_eq!(go("intent://x"), Some("blocked".into()));
        assert_eq!(go("non un indirizzo"), None);
        assert!(call("parse", "{", "").unwrap().contains("error"));
        assert_eq!(call("new-version", "https://x/releases/tag/v9.0.0", "0.3.0").as_deref(), Some("9.0.0"));
        assert_eq!(call("altro", "", ""), None);
    }
}
