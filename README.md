<p align="center"><img src="app/icons/128x128@2x.png" width="128" alt="Argos logo: a letter A with an eye"></p>

**English** · [Italiano](README.it.md) · Windows 10/11 x64, Android 8 or later

# Argos

Argos turns the web platforms you use for work into Windows and Android apps. Give it a file
with their addresses and each one becomes its own app: its own icon, a window
without browser bars, and a separate sign-in. The platforms need no changes.

The Argos interface is in Italian.

## Start on Windows

1. Download `Argos-<version>-Windows-x64.exe` from the [latest
   release](https://github.com/RRimoe/argos/releases/latest), open it and
   confirm. It installs for your user only, without admin rights.
2. List the name (`nome`) and address of each platform in a JSON file, starting
   from the [template](examples/modello.json). Empty entries are skipped.

   ```json
   {
     "piattaforme": [
       { "nome": "Mail", "url": "https://mail.example.com" }
     ]
   }
   ```

   `altriDomini` is optional: other addresses of the same platform that should
   stay inside Argos ([example](examples/esempio.json)).
3. Open Argos, press **Carica configurazione** (load configuration), then
   **Installa** (install).

Each app appears on the desktop, in the Start menu and in Installed apps, where
you can remove it. Loading the file again updates the apps and keeps you signed in.

Argos is not digitally signed. If Windows shows a warning: **More info › Run
anyway**. If your company manages the PC and blocks it, ask IT to allow it.

## Start on Android

1. On the phone, download `Argos-<version>-Android.apk` from the [latest
   release](https://github.com/RRimoe/argos/releases/latest) and open it. The first
   time, Android asks you to allow installs from the browser you are using.
2. Open Argos, press **Carica configurazione** and pick the same JSON file you use
   on Windows. You can also open it from an email or a chat by choosing Argos.
3. Tap a platform to open it. The **⋮** menu next to its name adds it to the Home
   screen, opens a new window or removes it.

To update, install the new APK over the old one: platforms and sign-ins stay.

Dictation in pages uses the phone's own speech service. Not on Android yet: audio
and video recording, and PDFs shown inside a page. PDFs open in the phone's own app.

## What it does

- **Saving:** platforms that use the File System Access API write back to the
  files you picked without asking again. Ordinary downloads open a Save As
  dialog that remembers the last folder and can replace an existing file.
- **Windows:** **Nuova finestra**, at the top, opens another window of the same
  platform with the same sign-in.
- **External sites** open in the system browser. The platform's domain, its
  subdomains and those in `altriDomini` stay in Argos.
- **Updates:** when a new version is out, **Aggiorna Argos** appears and opens
  the download page.

**Known limit:** Google does not allow "Sign in with Google" inside apps like
this one. Use another method, such as email and password.

## Security and data

- Pages cannot send commands to Argos or read files you did not pick.
- `http` addresses work only if you write them in the file, for internal platforms
  without `https`. Passwords and data then cross the network unencrypted, so prefer
  `https` where you can. Features browsers turn off on `http` stay available: saving
  files, location, clipboard.
- Argos collects no data. Besides downloading each platform's icon, the only
  site it contacts by itself is GitHub, once a day, to learn the latest version.
  Windows protection from dangerous sites (SmartScreen) stays on.
- Sign-ins and settings live in `%LOCALAPPDATA%\ArgosData`, on your PC. On
  Android they live in the app's data and are deleted when you uninstall it.

Found a security problem? Report it privately: see [SECURITY.md](SECURITY.md).

## Install on many PCs

```bat
Argos-<version>-Windows-x64.exe --quiet
"%LOCALAPPDATA%\Argos\argos.exe" --install platforms.json
```

Run these as the user who will use Argos. To remove everything:
`argos.exe --uninstall --quiet`.

## Development

Rust with [Tauri 2](https://v2.tauri.app) and WebView2.

- `core/`: configuration, allowed domains, icons, versions. `cargo test` runs on
  any system.
- `app/`: the Windows app. Build it with
  `npx @tauri-apps/cli@2 build --no-bundle` in `app/`. There is no separate
  installer: `argos.exe`, opened from where it was downloaded, installs itself.
- `android/`: the Android app, in Kotlin on top of the same Rust rules. Build it with
  `gradle :app:assembleRelease` in `android/`; it needs the Android SDK and `cargo-ndk`.
- `tests/e2e/`: tests the real program on Windows, run by GitHub Actions.

Every commit raises the version in `Cargo.toml` and uses it as its title
(`v0.2.0`), with the description in the body. When the tests pass, GitHub Actions
publishes the release. Do not put real platform addresses in examples or tests.

## License

[MIT](LICENSE). Licenses of the bundled components are in `LICENZE.html` and
`LICENZE-Android.html`, attached to each release.
