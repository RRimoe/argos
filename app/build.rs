fn main() {
    // Con l'elenco dei comandi, Tauri li concede solo alla finestra indicata
    // in capabilities/manager.json: le pagine web non possono chiamarli.
    let commands = &["startup_config", "pick_config", "installed", "install", "open_app", "remove", "new_version", "open_release"];
    tauri_build::try_build(
        tauri_build::Attributes::new().app_manifest(tauri_build::AppManifest::new().commands(commands)),
    )
    .expect("tauri-build");
}
