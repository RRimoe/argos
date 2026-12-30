//! Argos installa sé stesso: il file scaricato è lo stesso programma che poi
//! resta sul PC, copiato in `%LOCALAPPDATA%\Argos` solo per l'utente corrente.

use super::{install, store, Result};
use std::path::PathBuf;
use windows::Win32::UI::Shell::{SHChangeNotify, SHCNE_ASSOCCHANGED, SHCNF_IDLIST};
use winreg::{enums::HKEY_CURRENT_USER, RegKey};

const VERSION: &str = env!("CARGO_PKG_VERSION");
const WEBVIEW2: &str = "https://developer.microsoft.com/microsoft-edge/webview2/";

fn dir() -> Result<PathBuf> {
    let base = std::env::var_os("LOCALAPPDATA").ok_or("Non trovo la cartella dei programmi dell'utente.")?;
    Ok(PathBuf::from(base).join("Argos"))
}

/// Il programma installato: è quello che i collegamenti devono aprire.
pub fn exe() -> Result<PathBuf> {
    Ok(dir()?.join("argos.exe"))
}

/// Vero se questo è il programma installato, non il file scaricato.
pub fn is_installed_copy() -> bool {
    let same = || -> Result<bool> { Ok(std::env::current_exe()?.canonicalize()? == exe()?.canonicalize()?) };
    same().unwrap_or(false)
}

/// Chiede conferma, installa e apre la gestione delle app.
pub fn ask() -> Result<()> {
    let verb = if exe()?.exists() { "Aggiornare" } else { "Installare" };
    let text = format!("{verb} Argos {VERSION}?\n\nViene installato solo per il tuo utente, senza permessi di amministratore.");
    if !confirm(&text) {
        return Ok(());
    }
    if tauri::webview_version().is_err() {
        let text = "Ad Argos serve WebView2 di Microsoft, che su questo PC manca.\n\nAprire la pagina per scaricarlo?";
        if confirm(text) {
            tauri_plugin_opener::open_url(WEBVIEW2, None::<&str>)?;
        }
        return Ok(());
    }
    install()?;
    std::process::Command::new(exe()?).spawn()?;
    Ok(())
}

pub fn install() -> Result<()> {
    let exe = exe()?;
    if !is_installed_copy() {
        std::fs::create_dir_all(dir()?)?;
        let program = std::fs::read(std::env::current_exe()?)?;
        let next = exe.with_extension("new");
        std::fs::write(&next, program)?;
        remove_old_copies();
        if exe.exists() {
            // Un programma aperto non si può sovrascrivere, ma si può
            // rinominare: le piattaforme aperte continuano a funzionare.
            std::fs::rename(&exe, exe.with_extension(format!("{}.old", std::process::id())))?;
        }
        std::fs::rename(&next, &exe)?;
        remove_old_copies();
    }
    install::create_shortcuts("Argos", &exe, "", &exe, "Argos")?;
    let (key, _) = RegKey::predef(HKEY_CURRENT_USER).create_subkey(format!(r"{}\Argos", install::UNINSTALL))?;
    key.set_value("DisplayName", &"Argos")?;
    key.set_value("DisplayIcon", &exe.as_os_str())?;
    key.set_value("DisplayVersion", &VERSION)?;
    key.set_value("Publisher", &"Argos")?;
    key.set_value("InstallLocation", &dir()?.as_os_str())?;
    key.set_value("UninstallString", &format!("\"{}\" --uninstall", exe.display()))?;
    key.set_value("QuietUninstallString", &format!("\"{}\" --uninstall --quiet", exe.display()))?;
    key.set_value("NoModify", &1u32)?;
    key.set_value("NoRepair", &1u32)?;
    // Windows tiene in memoria le icone: senza avviso resterebbe quella vecchia.
    unsafe { SHChangeNotify(SHCNE_ASSOCCHANGED, SHCNF_IDLIST, None, None) };
    Ok(())
}

fn remove_old_copies() {
    for file in dir().and_then(|d| Ok(std::fs::read_dir(d)?)).into_iter().flatten().flatten() {
        if file.path().extension().is_some_and(|e| e == "old") {
            // Se una piattaforma lo sta ancora usando, tocca alla prossima volta.
            let _ = std::fs::remove_file(file.path());
        }
    }
}

pub fn ask_uninstall() -> Result<()> {
    if confirm("Rimuovere Argos e tutte le app che ha creato?\n\nI dati di accesso salvati nelle app vengono cancellati.") {
        uninstall()?;
    }
    Ok(())
}

/// Toglie Argos e le sue app. Si ferma se una è aperta.
pub fn uninstall() -> Result<()> {
    for p in store::installed() {
        install::remove(&p.id)?;
    }
    let _ = std::fs::remove_dir_all(store::data_dir());
    install::remove_shortcuts("Argos")?;
    let _ = RegKey::predef(HKEY_CURRENT_USER).delete_subkey_all(format!(r"{}\Argos", install::UNINSTALL));
    // Un programma non può cancellare sé stesso mentre è aperto: finisce tra i
    // file temporanei, che Windows ripulisce.
    let temp = std::env::temp_dir();
    let _ = std::env::set_current_dir(&temp);
    std::fs::rename(exe()?, temp.join(format!("argos-rimosso-{}.exe", std::process::id())))?;
    std::fs::remove_dir_all(dir()?)?;
    Ok(())
}

fn confirm(text: &str) -> bool {
    rfd::MessageDialog::new()
        .set_title("Argos")
        .set_description(text)
        .set_buttons(rfd::MessageButtons::YesNo)
        .show()
        == rfd::MessageDialogResult::Yes
}
