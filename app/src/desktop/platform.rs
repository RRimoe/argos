//! Le finestre di una piattaforma installata.
//!
//! Le pagine non ricevono nessun comando di Argos: per i file usano le funzioni
//! standard del motore web (File System Access e download), e Argos decide cosa
//! concedere.

use super::{install, store, update, Result};
use argos_core::{
    config::Platform,
    policy::{self, Destination},
};
use std::{
    cell::{Cell, RefCell},
    collections::HashMap,
    path::{Path, PathBuf},
    rc::Rc,
    sync::{
        atomic::{AtomicBool, AtomicU32, Ordering},
        Arc, Mutex,
    },
};
use tauri::{
    image::Image,
    menu::{Menu, MenuItem},
    webview::{NewWindowFeatures, NewWindowResponse},
    AppHandle, Manager, WebviewUrl, WebviewWindow, WebviewWindowBuilder, WindowEvent,
};
use tauri_plugin_window_state::StateFlags;
use url::Url;
use webview2_com::{
    take_pwstr, DownloadStartingEventHandler, IsDefaultDownloadDialogOpenChangedEventHandler, Microsoft::Web::WebView2::Win32::*, PermissionRequestedEventHandler,
    StateChangedEventHandler, WindowCloseRequestedEventHandler,
};
use windows::{
    core::{Interface, HSTRING, PWSTR},
    Win32::UI::Shell::SetCurrentProcessExplicitAppUserModelID,
};

const FIRST: &str = "w0";
const NEW_WINDOW: &str = "new-window";
const UPDATE: &str = "update";
// Tauri di suo spegne anche la protezione di Windows dai siti pericolosi
// (msSmartScreenProtection): qui resta accesa.
const BROWSER_ARGS: &str = "--disable-features=msWebOOUI,msPdfOOUI";

/// Uguali per tutte le finestre della piattaforma, o WebView2 non le apre.
fn browser_args(platform: &Platform) -> String {
    let http = platform.http_origins();
    if http.is_empty() {
        return BROWSER_ARGS.into();
    }
    // Niente tentativi in https su indirizzi che nel file sono in http.
    format!("{BROWSER_ARGS},HttpsUpgrades --unsafely-treat-insecure-origin-as-secure={}", http.join(","))
}

struct Session {
    platform: Platform,
    dir: PathBuf,
    icon: Option<Image<'static>>,
    windows: AtomicU32,
    /// Download non ancora finiti, per finestra.
    downloads: Mutex<HashMap<String, u32>>,
}

impl Session {
    fn next_label(&self) -> String {
        format!("w{}", self.windows.fetch_add(1, Ordering::Relaxed))
    }

    fn download_finished(&self, label: &str) {
        let mut downloads = self.downloads.lock().unwrap();
        if let Some(count) = downloads.get_mut(label) {
            *count -= 1;
            if *count == 0 {
                downloads.remove(label);
            }
        }
    }
}

pub fn run(id: &str) -> Result<()> {
    let platform = store::load(id)?;
    let dir = store::app_dir(id)?;
    unsafe { SetCurrentProcessExplicitAppUserModelID(&HSTRING::from(install::app_user_model_id(id)))? };
    let icon = image::open(dir.join("icon.png")).ok().map(|i| {
        let i = i.into_rgba8();
        let (w, h) = i.dimensions();
        Image::new_owned(i.into_raw(), w, h)
    });
    // Vuota: serve solo perché WebView2 non aggiunga «(1)» ai nomi proposti.
    std::fs::create_dir_all(dir.join("downloads"))?;
    let session = Arc::new(Session { platform, dir, icon, windows: AtomicU32::new(1), downloads: Mutex::default() });

    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init({
            let session = session.clone();
            move |app, _, _| {
                // Una finestra nascosta sta solo finendo un download.
                let visible = |w: &WebviewWindow| w.is_visible().unwrap_or(false);
                match app.webview_windows().into_values().find(visible) {
                    Some(w) => {
                        let _ = w.unminimize();
                        let _ = w.set_focus();
                    }
                    None => open_another(app, &session),
                }
            }
        }))
        .plugin(
            tauri_plugin_window_state::Builder::default()
                .with_state_flags(StateFlags::POSITION | StateFlags::SIZE | StateFlags::MAXIMIZED)
                .with_filter(|label| label == FIRST)
                .build(),
        )
        .on_menu_event({
            let session = session.clone();
            move |app, event| {
                if event.id() == NEW_WINDOW {
                    open_another(app, &session);
                } else if event.id() == UPDATE {
                    update::open_page();
                }
            }
        })
        .setup(move |app| {
            let url = session.platform.url.clone();
            open_window(app.handle(), &session, FIRST.into(), url, None)
                .inspect_err(|e| super::show_error(&format!("Non riesco ad aprire la finestra: {e}")))?;
            announce_update(app.handle());
            Ok(())
        })
        .run(super::context(Some(id)))?;
    Ok(())
}

fn open_window(
    app: &AppHandle,
    session: &Arc<Session>,
    label: String,
    url: Url,
    features: Option<NewWindowFeatures>,
) -> tauri::Result<WebviewWindow> {
    let popup = features.is_some();
    // La prima finestra riprende posizione e dimensioni dell'ultima volta: si
    // mostra solo dopo, altrimenti appare piccola e poi salta.
    let restored = label == FIRST;
    // Vero quando la finestra ha iniziato a caricare una pagina della piattaforma.
    let used = AtomicBool::new(!popup);
    let mut builder = WebviewWindowBuilder::new(app, &label, WebviewUrl::External(url))
        .title(&session.platform.name)
        .inner_size(1280.0, 820.0)
        .visible(!restored)
        .min_inner_size(360.0, 300.0)
        .data_directory(session.dir.join("webview"))
        // I file trascinati devono arrivare alla pagina.
        .disable_drag_drop_handler()
        .zoom_hotkeys_enabled(true)
        .additional_browser_args(&browser_args(&session.platform))
        .initialization_script(include_str!("display_mode.js"))
        .on_document_title_changed({
            let name = session.platform.name.clone();
            move |window, title| {
                let title = title.trim();
                let blank = title.is_empty() || title.starts_with("about:");
                let _ = window.set_title(if blank { &name } else { title });
            }
        })
        .on_navigation({
            let (app, session, label) = (app.clone(), session.clone(), label.clone());
            move |url| match session.platform.destination(url) {
                Destination::Inside => {
                    if url.scheme() != "about" {
                        used.store(true, Ordering::Relaxed);
                    }
                    true
                }
                other => {
                    leave(url, other);
                    // Una finestra nata solo per un link esterno resterebbe vuota.
                    if !used.load(Ordering::Relaxed) {
                        close_later(&app, &label);
                    }
                    false
                }
            }
        })
        .on_new_window({
            let (app, session) = (app.clone(), session.clone());
            move |url, features| new_window(&app, &session, url, features)
        });
    if let Some(icon) = &session.icon {
        builder = builder.icon(icon.clone())?;
    }
    // Il tasto sta nelle finestre intere, non in quelle piccole aperte dal sito
    // (stampa, presentazione), che chiedono una dimensione precisa.
    if features.as_ref().is_none_or(|f| f.size().is_none()) {
        let button = MenuItem::with_id(app, NEW_WINDOW, "Nuova finestra", true, None::<&str>)?;
        let menu = Menu::with_items(app, &[&button])?;
        if update::known().is_some() {
            menu.append(&update_button(app)?)?;
        }
        builder = builder.menu(menu);
    }
    if let Some(features) = features {
        builder = builder.window_features(features);
    }
    let window = builder.build()?;
    if restored {
        window.show()?;
        window.set_focus()?;
    }
    window.on_window_event({
        let (app, session) = (app.clone(), session.clone());
        move |event| {
            if matches!(event, WindowEvent::Destroyed) {
                // Senza la finestra non arrivano più notizie dei suoi download.
                session.downloads.lock().unwrap().remove(&label);
                exit_if_idle(&app, &session);
            }
        }
    });
    connect(&window, session.clone(), popup)?;
    Ok(window)
}

fn update_button(app: &AppHandle) -> tauri::Result<MenuItem<tauri::Wry>> {
    MenuItem::with_id(app, UPDATE, "Aggiorna Argos", true, None::<&str>)
}

/// Se il controllo trova una versione nuova, aggiunge il tasto alle finestre già
/// aperte. Quelle aperte dopo lo hanno da subito.
fn announce_update(app: &AppHandle) {
    if update::known().is_some() {
        return;
    }
    let app = app.clone();
    std::thread::spawn(move || {
        if update::check().is_none() {
            return;
        }
        for menu in app.webview_windows().into_values().filter_map(|w| w.menu()) {
            if menu.get(UPDATE).is_none() {
                let _ = update_button(&app).and_then(|b| menu.append(&b));
            }
        }
    });
}

/// Un'altra finestra intera. Su un altro thread, perché crearla dentro la
/// gestione di un evento bloccherebbe WebView2.
fn open_another(app: &AppHandle, session: &Arc<Session>) {
    let (app, session) = (app.clone(), session.clone());
    std::thread::spawn(move || {
        let url = session.platform.url.clone();
        if let Err(e) = open_window(&app, &session, session.next_label(), url, None) {
            store::log(&session.platform.id, &format!("nuova finestra: {e}"));
        }
    });
}

/// `window.open` e i link `target="_blank"`: se restano nella piattaforma
/// diventano una vera finestra con la stessa sessione.
fn new_window(app: &AppHandle, session: &Arc<Session>, url: Url, features: NewWindowFeatures) -> NewWindowResponse<tauri::Wry> {
    match session.platform.destination(&url) {
        Destination::Inside => {
            // L'indirizzo lo carica WebView2 quando la finestra è pronta.
            let blank = Url::parse("about:blank").expect("indirizzo fisso");
            match open_window(app, session, session.next_label(), blank, Some(features)) {
                Ok(window) => NewWindowResponse::Create { window },
                Err(e) => {
                    store::log(&session.platform.id, &format!("nuova finestra: {e}"));
                    NewWindowResponse::Deny
                }
            }
        }
        other => {
            leave(&url, other);
            NewWindowResponse::Deny
        }
    }
}

fn leave(url: &Url, destination: Destination) {
    if policy::is_google_sign_in(url) {
        std::thread::spawn(|| {
            rfd::MessageDialog::new()
                .set_title("Accesso con Google")
                .set_description("Google non permette l'accesso dalle app come Argos. Usa e-mail e password.")
                .show();
        });
    } else if destination == Destination::System {
        let _ = tauri_plugin_opener::open_url(url.as_str(), None::<&str>);
    }
}

fn close_later(app: &AppHandle, label: &str) {
    let (app, label) = (app.clone(), label.to_string());
    std::thread::spawn(move || {
        if let Some(w) = app.get_webview_window(&label) {
            let _ = w.destroy();
        }
    });
}

/// Chiusa l'ultima finestra visibile Argos termina, a meno che una finestra
/// nascosta stia ancora scaricando un file.
fn exit_if_idle(app: &AppHandle, session: &Arc<Session>) {
    let (app, session) = (app.clone(), session.clone());
    std::thread::spawn(move || {
        // La finestra appena chiusa deve prima sparire dall'elenco.
        std::thread::sleep(std::time::Duration::from_millis(300));
        let visible = app.webview_windows().values().any(|w| w.is_visible().unwrap_or(false));
        if !visible && session.downloads.lock().unwrap().is_empty() {
            app.exit(0);
        }
    });
}

// ---- WebView2: permessi sui file e «Salva con nome» ----

/// Un download fermo in attesa che l'utente scelga dove salvarlo.
struct Waiting {
    args: ICoreWebView2DownloadStartingEventArgs,
    deferral: ICoreWebView2Deferral,
    finished: Rc<dyn Fn()>,
}

thread_local! {
    // Oggetti COM: restano sul thread principale, l'unico che può usarli.
    static WAITING: RefCell<HashMap<u32, Waiting>> = RefCell::default();
}

fn connect(window: &WebviewWindow, session: Arc<Session>, popup: bool) -> tauri::Result<()> {
    let (target, id) = (window.clone(), session.platform.id.clone());
    window.with_webview(move |webview| {
        if let Err(e) = unsafe { attach(webview, target, session, popup) } {
            store::log(&id, &format!("WebView2: {e}"));
        }
    })
}

unsafe fn attach(
    webview: tauri::webview::PlatformWebview,
    window: WebviewWindow,
    session: Arc<Session>,
    popup: bool,
) -> windows::core::Result<()> {
    let core = webview.controller().CoreWebView2()?;
    let mut token = 0;

    core.cast::<ICoreWebView2_13>()?
        .Profile()?
        .SetDefaultDownloadFolderPath(&HSTRING::from(session.dir.join("downloads").as_path()))?;

    // `window.close()` della pagina, o WebView2 che chiude una finestra nata solo
    // per scaricare: Tauri toglierebbe il contenuto lasciando la cornice.
    let closing = window.clone();
    core.add_WindowCloseRequested(
        &WindowCloseRequestedEventHandler::create(Box::new(move |_, _| {
            close_later(closing.app_handle(), closing.label());
            Ok(())
        })),
        &mut token,
    )?;

    // Il pannello «Download» di WebView2 può aprirsi vuoto anche con i download
    // gestiti da Argos, per esempio quando la pagina riscrive un file.
    core.cast::<ICoreWebView2_9>()?.add_IsDefaultDownloadDialogOpenChanged(
        &IsDefaultDownloadDialogOpenChangedEventHandler::create(Box::new(|core, _| {
            let Some(core) = core else { return Ok(()) };
            let core = core.cast::<ICoreWebView2_9>()?;
            let mut open = Default::default();
            core.IsDefaultDownloadDialogOpen(&mut open)?;
            if open.as_bool() {
                core.CloseDefaultDownloadDialog()?;
            }
            Ok(())
        })),
        &mut token,
    )?;

    let permissions = session.clone();
    core.add_PermissionRequested(
        &PermissionRequestedEventHandler::create(Box::new(move |_, args| {
            let Some(args) = args else { return Ok(()) };
            let mut kind = COREWEBVIEW2_PERMISSION_KIND::default();
            args.PermissionKind(&mut kind)?;
            let mut uri = PWSTR::null();
            args.Uri(&mut uri)?;
            let own = Url::parse(&take_pwstr(uri)).is_ok_and(|u| permissions.platform.owns(&u));
            // Scrivere sui file già scelti dall'utente: senza altre domande per
            // la piattaforma, mai per gli altri. Il resto lo chiede WebView2.
            if kind == COREWEBVIEW2_PERMISSION_KIND_FILE_READ_WRITE
                || (own && kind == COREWEBVIEW2_PERMISSION_KIND_MULTIPLE_AUTOMATIC_DOWNLOADS)
            {
                args.SetState(if own { COREWEBVIEW2_PERMISSION_STATE_ALLOW } else { COREWEBVIEW2_PERMISSION_STATE_DENY })?;
            }
            Ok(())
        })),
        &mut token,
    )?;

    core.cast::<ICoreWebView2_4>()?.add_DownloadStarting(
        &DownloadStartingEventHandler::create(Box::new(move |core, args| {
            let (Some(core), Some(args)) = (core, args) else { return Ok(()) };
            let mut path = PWSTR::null();
            args.ResultFilePath(&mut path)?;
            let suggested = PathBuf::from(take_pwstr(path));
            let mut source = PWSTR::null();
            core.Source(&mut source)?;
            let source = take_pwstr(source);

            // Il pannello di WebView2 resterebbe aperto e vuoto: chi salva ha
            // appena scelto dove, e se qualcosa va storto lo diciamo qui sotto.
            args.SetHandled(true)?;
            // Finestra aperta solo per scaricare: sparisce, e si chiude a fine
            // download perché chiuderla subito lo interromperebbe.
            let only_download = popup && (source.is_empty() || source == "about:blank");
            if only_download {
                let _ = window.hide();
            }
            *session.downloads.lock().unwrap().entry(window.label().into()).or_default() += 1;
            let finished: Rc<dyn Fn()> = {
                let (window, session, done) = (window.clone(), session.clone(), Cell::new(false));
                Rc::new(move || {
                    if !done.replace(true) {
                        session.download_finished(window.label());
                        if only_download {
                            close_later(window.app_handle(), window.label());
                        }
                        exit_if_idle(window.app_handle(), &session);
                    }
                })
            };
            let on_change = finished.clone();
            args.DownloadOperation()?.add_StateChanged(
                &StateChangedEventHandler::create(Box::new(move |operation, _| {
                    let Some(operation) = operation else { return Ok(()) };
                    let mut state = COREWEBVIEW2_DOWNLOAD_STATE::default();
                    operation.State(&mut state)?;
                    if state == COREWEBVIEW2_DOWNLOAD_STATE_INTERRUPTED {
                        let mut reason = COREWEBVIEW2_DOWNLOAD_INTERRUPT_REASON::default();
                        operation.InterruptReason(&mut reason)?;
                        if reason != COREWEBVIEW2_DOWNLOAD_INTERRUPT_REASON_USER_CANCELED {
                            std::thread::spawn(|| super::show_error("Il file non è stato salvato. Riprova."));
                        }
                    }
                    if state != COREWEBVIEW2_DOWNLOAD_STATE_IN_PROGRESS {
                        on_change();
                    }
                    Ok(())
                })),
                &mut 0,
            )?;

            let deferral = args.GetDeferral()?;
            ask_where(&window, &session, suggested, Waiting { args, deferral, finished });
            Ok(())
        })),
        &mut token,
    )
}

/// Mostra «Salva con nome» su un altro thread, perché qui bloccherebbe la pagina.
fn ask_where(window: &WebviewWindow, session: &Arc<Session>, suggested: PathBuf, waiting: Waiting) {
    static NEXT: AtomicU32 = AtomicU32::new(0);
    let ticket = NEXT.fetch_add(1, Ordering::Relaxed);
    WAITING.with_borrow_mut(|w| w.insert(ticket, waiting));

    let (window, id) = (window.clone(), session.platform.id.clone());
    std::thread::spawn(move || {
        let chosen = save_dialog(&window, &id, &suggested);
        let _ = window.app_handle().run_on_main_thread(move || {
            let Some(w) = WAITING.with_borrow_mut(|w| w.remove(&ticket)) else { return };
            unsafe {
                let _ = match &chosen {
                    Some(path) => w.args.SetResultFilePath(&HSTRING::from(path.as_path())),
                    None => w.args.SetCancel(true),
                };
                let _ = w.deferral.Complete();
            }
            if chosen.is_none() {
                (w.finished)();
            }
        });
    });
}

fn save_dialog(window: &WebviewWindow, id: &str, suggested: &Path) -> Option<PathBuf> {
    let name = suggested.file_name().and_then(|n| n.to_str()).unwrap_or("file");
    let mut dialog = rfd::FileDialog::new().set_title("Salva con nome").set_file_name(name);
    if window.is_visible().unwrap_or(false) {
        dialog = dialog.set_parent(window);
    }
    if let Some(folder) = store::last_folder(id) {
        dialog = dialog.set_directory(folder);
    }
    if let Some(ext) = suggested.extension().and_then(|e| e.to_str()) {
        dialog = dialog.add_filter(format!("File {}", ext.to_uppercase()), &[ext]);
    }
    let path = dialog.add_filter("Tutti i file", &["*"]).save_file()?;
    if let Some(folder) = path.parent() {
        store::set_last_folder(id, folder);
    }
    Some(path)
}
