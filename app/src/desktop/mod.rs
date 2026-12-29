//! Argos su Windows. Lo stesso eseguibile fa due cose:
//! - senza opzioni (o con un file di configurazione) apre la gestione delle app;
//! - con `--app <id>` apre una piattaforma installata.

mod icon;
mod install;
mod manager;
mod platform;
mod store;

use std::path::PathBuf;

pub type Result<T> = std::result::Result<T, Box<dyn std::error::Error + Send + Sync>>;

pub fn run() -> i32 {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let result = match args.iter().map(String::as_str).collect::<Vec<_>>()[..] {
        ["--app", id] => {
            let app = id.to_string();
            std::panic::set_hook(Box::new(move |info| store::log(&app, &format!("errore interno: {info}"))));
            platform::run(id)
        }
        // Per installare senza finestre, per esempio su molti computer.
        ["--install", file] => install_all(file),
        // Chiamato da «App installate» di Windows.
        ["--remove", id] => install::remove(id).inspect_err(|e| show_error(&e.to_string())),
        // Chiamato dal programma di disinstallazione di Argos.
        ["--remove-all"] => {
            for p in store::installed() {
                let _ = install::remove(&p.id);
            }
            Ok(())
        }
        [] => manager::run(None),
        [file] if !file.starts_with("--") => manager::run(Some(PathBuf::from(file))),
        _ => Err("Opzione non riconosciuta.".into()),
    };
    match result {
        Ok(()) => 0,
        Err(e) => {
            eprintln!("{e}");
            if args.first().is_some_and(|a| a == "--app") {
                show_error(&e.to_string());
            }
            1
        }
    }
}

fn install_all(file: &str) -> Result<()> {
    for p in store::read_config(file.as_ref())? {
        install::install(&p)?;
    }
    Ok(())
}

pub fn show_error(text: &str) {
    rfd::MessageDialog::new()
        .set_level(rfd::MessageLevel::Error)
        .set_title("Argos")
        .set_description(text)
        .show();
}

/// Ogni app ha un identificatore suo: Tauri lo usa per riconoscere le istanze
/// già aperte e per ricordare posizione e dimensioni della finestra.
fn context(id: Option<&str>) -> tauri::Context {
    let mut context = tauri::generate_context!();
    if let Some(id) = id {
        let config = context.config_mut();
        config.identifier = format!("{}.app-{id}", config.identifier);
    }
    context
}
