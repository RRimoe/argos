//! Dove Argos tiene le app: una cartella per piattaforma in
//! `%LOCALAPPDATA%\ArgosData\apps`.

use super::Result;
use argos_core::config::{self, Platform};
use std::path::{Path, PathBuf};

const MAX_CONFIG_BYTES: u64 = 256 * 1024;

pub fn data_dir() -> PathBuf {
    let base = std::env::var_os("LOCALAPPDATA").map(PathBuf::from).unwrap_or_else(std::env::temp_dir);
    base.join("ArgosData")
}

fn apps_dir() -> PathBuf {
    data_dir().join("apps")
}

pub fn app_dir(id: &str) -> Result<PathBuf> {
    // L'id arriva anche dalla riga di comando: non deve uscire dalla cartella.
    if !config::is_valid_id(id) {
        return Err(format!("«{id}» non è un'app di Argos.").into());
    }
    Ok(apps_dir().join(id))
}

pub fn load(id: &str) -> Result<Platform> {
    let text = std::fs::read_to_string(app_dir(id)?.join("app.json"))
        .map_err(|_| format!("L'app «{id}» non è installata. Ricarica il file di configurazione in Argos."))?;
    let platform: Platform = serde_json::from_str(&text)?;
    if platform.id != id {
        return Err(format!("I dati dell'app «{id}» sono danneggiati.").into());
    }
    Ok(platform)
}

pub fn save(p: &Platform) -> Result<()> {
    let dir = app_dir(&p.id)?;
    std::fs::create_dir_all(&dir)?;
    std::fs::write(dir.join("app.json"), serde_json::to_string_pretty(p)?)?;
    Ok(())
}

pub fn installed() -> Vec<Platform> {
    let mut list: Vec<Platform> = std::fs::read_dir(apps_dir())
        .into_iter()
        .flatten()
        .flatten()
        .filter_map(|e| load(e.file_name().to_str()?).ok())
        .collect();
    list.sort_by_key(|p| p.name.to_lowercase());
    list
}

pub fn read_config(path: &Path) -> Result<Vec<Platform>> {
    let size = std::fs::metadata(path).map_err(|_| "Non riesco ad aprire il file.")?.len();
    if size > MAX_CONFIG_BYTES {
        return Err("Il file è troppo grande per essere una configurazione di Argos.".into());
    }
    let text = std::fs::read_to_string(path).map_err(|_| "Il file non è un testo leggibile.")?;
    Ok(config::parse(&text)?)
}

/// Cartella usata nell'ultimo salvataggio di questa app.
pub fn last_folder(id: &str) -> Option<PathBuf> {
    let text = std::fs::read_to_string(app_dir(id).ok()?.join("last-folder")).ok()?;
    Some(PathBuf::from(text)).filter(|p| p.is_dir())
}

pub fn set_last_folder(id: &str, folder: &Path) {
    if let (Ok(dir), Some(text)) = (app_dir(id), folder.to_str()) {
        let _ = std::fs::write(dir.join("last-folder"), text);
    }
}

/// Annota un problema nel registro dell'app, che riparte da capo oltre 256 KB.
pub fn log(id: &str, message: &str) {
    use std::io::Write;
    let Ok(path) = app_dir(id).map(|d| d.join("argos.log")) else { return };
    let full = std::fs::metadata(&path).is_ok_and(|m| m.len() > 256 * 1024);
    let file = std::fs::OpenOptions::new().create(true).write(true).append(!full).truncate(full).open(path);
    if let Ok(mut file) = file {
        let time = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |t| t.as_secs());
        let _ = writeln!(file, "{time} {message}");
    }
}
