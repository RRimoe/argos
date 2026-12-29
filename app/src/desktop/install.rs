//! Una piattaforma come app di Windows: collegamenti, icona e voce in
//! «App installate».

use super::{icon, setup, store, Result};
use argos_core::config::Platform;
use std::path::{Path, PathBuf};
use windows::{
    core::{Interface, GUID, HSTRING, PWSTR},
    Win32::{
        Foundation::PROPERTYKEY,
        Storage::EnhancedStorage::PKEY_AppUserModel_ID,
        System::{
            Com::{
                CoCreateInstance, CoInitializeEx, CoTaskMemFree, IPersistFile, StructuredStorage::*,
                CLSCTX_INPROC_SERVER, COINIT_APARTMENTTHREADED,
            },
            Variant::VT_LPWSTR,
        },
        UI::Shell::{
            FOLDERID_Desktop, FOLDERID_Programs, IShellLinkW, PropertiesSystem::IPropertyStore, SHGetKnownFolderPath,
            SHStrDupW, ShellLink, KF_FLAG_DEFAULT,
        },
    },
};
use winreg::{enums::HKEY_CURRENT_USER, RegKey};

pub const UNINSTALL: &str = r"Software\Microsoft\Windows\CurrentVersion\Uninstall";

/// Identità dell'app nella barra delle applicazioni: tiene separate le icone.
pub fn app_user_model_id(id: &str) -> String {
    format!("Argos.App.{id}")
}

fn shortcuts(name: &str) -> Result<[PathBuf; 2]> {
    let file = format!("{name}.lnk");
    Ok([known_folder(&FOLDERID_Programs)?.join(&file), known_folder(&FOLDERID_Desktop)?.join(&file)])
}

fn known_folder(id: &GUID) -> Result<PathBuf> {
    unsafe {
        let raw = SHGetKnownFolderPath(id, KF_FLAG_DEFAULT, None)?;
        let path = raw.to_string();
        CoTaskMemFree(Some(raw.0 as _));
        Ok(PathBuf::from(path?))
    }
}

/// Installa l'app, o la aggiorna se c'è già. I dati di accesso restano.
pub fn install(p: &Platform) -> Result<()> {
    let dir = store::app_dir(&p.id)?;
    let previous = store::load(&p.id).ok();
    for link in shortcuts(&p.name)? {
        // Non sostituire il collegamento di un altro programma con lo stesso nome.
        if link.exists() && previous.as_ref().is_none_or(|old| old.name != p.name) {
            return Err(format!("Esiste già un collegamento «{}». Cambia nome nel file.", p.name).into());
        }
    }
    store::save(p)?;
    icon::write(p, &dir)?;
    if let Some(old) = previous.filter(|old| old.name != p.name) {
        remove_shortcuts(&old.name)?;
    }
    let exe = setup::exe()?;
    create_shortcuts(&p.name, &exe, &format!("--app {}", p.id), &dir.join("icon.ico"), &app_user_model_id(&p.id))?;
    register(p, &exe, &dir)
}

pub fn remove(id: &str) -> Result<()> {
    let p = store::load(id)?;
    let dir = store::app_dir(id)?;
    // Se l'app è aperta la cartella è in uso: meglio fermarsi prima di
    // togliere i collegamenti.
    let trash = dir.with_file_name(format!("{id}.removing"));
    let _ = std::fs::remove_dir_all(&trash);
    std::fs::rename(&dir, &trash).map_err(|_| format!("Chiudi «{}» e riprova.", p.name))?;
    remove_shortcuts(&p.name)?;
    let _ = RegKey::predef(HKEY_CURRENT_USER).delete_subkey_all(format!(r"{UNINSTALL}\Argos.{id}"));
    std::fs::remove_dir_all(&trash)?;
    Ok(())
}

pub fn remove_shortcuts(name: &str) -> Result<()> {
    for link in shortcuts(name)? {
        if link.exists() {
            std::fs::remove_file(link)?;
        }
    }
    Ok(())
}

fn register(p: &Platform, exe: &Path, dir: &Path) -> Result<()> {
    let (key, _) = RegKey::predef(HKEY_CURRENT_USER).create_subkey(format!(r"{UNINSTALL}\Argos.{}", p.id))?;
    key.set_value("DisplayName", &p.name)?;
    key.set_value("DisplayIcon", &dir.join("icon.ico").as_os_str())?;
    key.set_value("DisplayVersion", &env!("CARGO_PKG_VERSION"))?;
    key.set_value("Publisher", &"Argos")?;
    key.set_value("InstallLocation", &dir.as_os_str())?;
    key.set_value("UninstallString", &format!("\"{}\" --remove {}", exe.display(), p.id))?;
    key.set_value("NoModify", &1u32)?;
    key.set_value("NoRepair", &1u32)?;
    Ok(())
}

/// Collegamenti nel menu Start e sul desktop.
pub fn create_shortcuts(name: &str, exe: &Path, args: &str, icon: &Path, identity: &str) -> Result<()> {
    for link in shortcuts(name)? {
        create_shortcut(&link, name, exe, args, icon, identity)?;
    }
    Ok(())
}

fn create_shortcut(link: &Path, name: &str, exe: &Path, args: &str, icon: &Path, identity: &str) -> Result<()> {
    unsafe {
        // Se COM è già attivo su questo thread va bene così.
        let _ = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
        let shell: IShellLinkW = CoCreateInstance(&ShellLink, None, CLSCTX_INPROC_SERVER)?;
        shell.SetPath(&HSTRING::from(exe))?;
        shell.SetArguments(&HSTRING::from(args))?;
        shell.SetDescription(&HSTRING::from(name))?;
        shell.SetIconLocation(&HSTRING::from(icon), 0)?;
        set_string(&shell.cast()?, &PKEY_AppUserModel_ID, identity)?;
        shell.cast::<IPersistFile>()?.Save(&HSTRING::from(link), true)?;
    }
    Ok(())
}

unsafe fn set_string(store: &IPropertyStore, key: &PROPERTYKEY, text: &str) -> Result<()> {
    let text: PWSTR = SHStrDupW(&HSTRING::from(text))?;
    let mut value = PROPVARIANT::default();
    // PROPVARIANT libera la stringa quando esce di scena.
    (*value.Anonymous.Anonymous).vt = VT_LPWSTR;
    (*value.Anonymous.Anonymous).Anonymous.pwszVal = text;
    store.SetValue(key, &value)?;
    store.Commit()?;
    Ok(())
}
