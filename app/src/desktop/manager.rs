//! Finestra di gestione: carica il file di configurazione e installa le app.

use super::{install, store, update, Result};
use argos_core::config::Platform;
use base64::Engine;
use serde::Serialize;
use std::{path::PathBuf, sync::Mutex};
use tauri::{AppHandle, Emitter, Manager, State, WebviewUrl, WebviewWindowBuilder};

/// Piattaforme lette dall'ultimo file: la pagina ne indica solo l'id.
#[derive(Default)]
struct Pending(Mutex<Vec<Platform>>);

struct StartupFile(Mutex<Option<PathBuf>>);

#[derive(Serialize)]
struct Item {
    id: String,
    name: String,
    address: String,
    extra_hosts: Vec<String>,
    /// Già installata.
    installed: bool,
    /// Icona come indirizzo `data:`.
    icon: Option<String>,
}

impl Item {
    fn new(p: &Platform) -> Self {
        let icon = store::app_dir(&p.id).ok().and_then(|d| std::fs::read(d.join("icon.png")).ok());
        Item {
            id: p.id.clone(),
            name: p.name.clone(),
            address: p.url.to_string(),
            extra_hosts: p.extra_hosts.clone(),
            installed: store::load(&p.id).is_ok(),
            icon: icon.map(|b| format!("data:image/png;base64,{}", base64::engine::general_purpose::STANDARD.encode(b))),
        }
    }
}

type Reply<T> = std::result::Result<T, String>;

fn load(path: PathBuf, pending: &Pending) -> Reply<Vec<Item>> {
    let list = store::read_config(&path).map_err(|e| e.to_string())?;
    let items = list.iter().map(Item::new).collect();
    *pending.0.lock().unwrap() = list;
    Ok(items)
}

#[tauri::command(async)]
fn startup_config(file: State<StartupFile>, pending: State<Pending>) -> Reply<Option<Vec<Item>>> {
    let file = file.0.lock().unwrap().take();
    file.map(|path| load(path, &pending)).transpose()
}

#[tauri::command(async)]
fn pick_config(window: tauri::WebviewWindow, pending: State<Pending>) -> Reply<Option<Vec<Item>>> {
    rfd::FileDialog::new()
        .set_parent(&window)
        .set_title("Scegli il file di configurazione")
        .add_filter("Configurazione Argos (JSON)", &["json"])
        .add_filter("Tutti i file", &["*"])
        .pick_file()
        .map(|path| load(path, &pending))
        .transpose()
}

#[tauri::command(async)]
fn installed() -> Vec<Item> {
    store::installed().iter().map(Item::new).collect()
}

#[tauri::command(async)]
fn install(id: String, pending: State<Pending>) -> Reply<()> {
    let p = pending.0.lock().unwrap().iter().find(|p| p.id == id).cloned();
    install::install(&p.ok_or("Ricarica il file di configurazione.")?).map_err(|e| e.to_string())
}

#[tauri::command(async)]
fn open_app(id: String) -> Reply<()> {
    let p = store::load(&id).map_err(|e| e.to_string())?;
    let exe = std::env::current_exe().map_err(|e| e.to_string())?;
    std::process::Command::new(exe).args(["--app", &p.id]).spawn().map_err(|e| e.to_string())?;
    Ok(())
}

#[tauri::command(async)]
fn remove(id: String) -> Reply<()> {
    install::remove(&id).map_err(|e| e.to_string())
}

/// Una versione più nuova di questa, se c'è.
#[tauri::command(async)]
fn new_version() -> Option<String> {
    update::check()
}

#[tauri::command(async)]
fn open_release() {
    update::open_page();
}

fn focus(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("manager") {
        let _ = w.unminimize();
        let _ = w.set_focus();
    }
}

pub fn run(file: Option<PathBuf>) -> Result<()> {
    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, args, cwd| {
            // Un altro file trascinato sull'icona mentre la finestra è aperta.
            if let Some(path) = args.get(1).filter(|a| !a.starts_with("--")) {
                *app.state::<StartupFile>().0.lock().unwrap() = Some(PathBuf::from(cwd).join(path));
                let _ = app.emit_to("manager", "config-file", ());
            }
            focus(app);
        }))
        .manage(Pending::default())
        .manage(StartupFile(Mutex::new(file)))
        .invoke_handler(tauri::generate_handler![startup_config, pick_config, installed, install, open_app, remove, new_version, open_release])
        .setup(|app| {
            WebviewWindowBuilder::new(app, "manager", WebviewUrl::default())
                .title("Argos")
                .inner_size(640.0, 620.0)
                .min_inner_size(420.0, 400.0)
                .center()
                .build()?;
            Ok(())
        })
        .run(super::context(None))?;
    Ok(())
}
