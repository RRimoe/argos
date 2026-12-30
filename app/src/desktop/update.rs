//! Avviso di una nuova versione. Al massimo una volta al giorno chiede a GitHub
//! qual è l'ultima release; non invia nulla e non installa da solo.

use super::{icon, store, Result};
use argos_core::release;
use serde::{Deserialize, Serialize};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const CURRENT: &str = env!("CARGO_PKG_VERSION");
const DAY: Duration = Duration::from_secs(24 * 60 * 60);

#[derive(Serialize, Deserialize, Default)]
struct Known {
    /// Ultimo controllo, in secondi dal 1970.
    checked: u64,
    latest: String,
}

fn read() -> Known {
    let text = std::fs::read_to_string(store::data_dir().join("update.json")).unwrap_or_default();
    serde_json::from_str(&text).unwrap_or_default()
}

/// La versione nuova, se l'ultimo controllo ne ha trovata una.
pub fn known() -> Option<String> {
    Some(read().latest).filter(|v| release::is_newer(v, CURRENT))
}

/// Controlla, se è passato un giorno. Va chiamata fuori dal thread principale.
pub fn check() -> Option<String> {
    let mut known = read();
    let now = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |t| t.as_secs());
    if now.abs_diff(known.checked) >= DAY.as_secs() {
        // Anche se GitHub non risponde si riprova domani, senza disturbare.
        known.checked = now;
        if let Ok(latest) = latest() {
            known.latest = latest;
        }
        let _ = save(&known);
    }
    self::known()
}

fn save(known: &Known) -> Result<()> {
    std::fs::create_dir_all(store::data_dir())?;
    std::fs::write(store::data_dir().join("update.json"), serde_json::to_string(known)?)?;
    Ok(())
}

fn latest() -> Result<String> {
    let response = icon::agent().get(release::LATEST).config().max_redirects(0).build().call()?;
    let location = response.headers().get("location").and_then(|l| l.to_str().ok());
    Ok(location.and_then(release::from_location).ok_or("Nessuna release pubblica.")?.to_string())
}

pub fn open_page() {
    let _ = tauri_plugin_opener::open_url(release::LATEST, None::<&str>);
}
