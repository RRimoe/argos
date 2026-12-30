<p align="center"><img src="app/icons/128x128@2x.png" width="128" alt="Logo di Argos: una A con un occhio"></p>

[English](README.md) · **Italiano** · Windows 10/11 a 64 bit

# Argos

Argos trasforma le piattaforme web che usi per lavoro in app di Windows. Dai
ad Argos un file con i loro indirizzi e ognuna diventa un'app a sé: la sua
icona, la sua finestra senza le barre del browser e il suo accesso separato. Le
piattaforme non vanno modificate.

## Inizia

1. Scarica `Argos-<versione>-Windows-x64.exe` dall'[ultima
   release](https://github.com/RRimoe/argos/releases/latest), aprilo e conferma.
   Si installa solo per il tuo utente, senza permessi di amministratore.
2. Scrivi in un file JSON il nome e l'indirizzo di ogni piattaforma, partendo
   dal [modello](examples/modello.json). Le voci vuote vengono saltate.

   ```json
   {
     "piattaforme": [
       { "nome": "Posta", "url": "https://posta.example.com" }
     ]
   }
   ```

   `altriDomini` è facoltativo: elenca altri indirizzi della stessa piattaforma
   che devono restare in Argos ([esempio](examples/esempio.json)).
3. Apri Argos, premi **Carica configurazione** e poi **Installa**.

Ogni app compare sul desktop, nel menu Start e in «App installate», da dove si
può rimuovere. Ricaricando il file le app si aggiornano e l'accesso resta.

Argos non ha una firma digitale. Se Windows mostra un avviso: **Ulteriori
informazioni › Esegui comunque**. Se il PC è gestito dall'azienda e lo blocca,
chiedi all'IT di autorizzarlo.

## Cosa fa

- **Salvare:** le piattaforme che usano la File System Access API riscrivono i
  file che hai scelto senza altre domande. I download normali aprono «Salva con
  nome», che ricorda l'ultima cartella e può sostituire un file esistente.
- **Finestre:** «Nuova finestra», in alto, ne apre un'altra della stessa
  piattaforma, con lo stesso accesso.
- **Siti esterni:** si aprono nel browser di sistema. Restano in Argos il
  dominio indicato, i suoi sottodomini e quelli in `altriDomini`.
- **Aggiornamenti:** quando esce una versione nuova compare «Aggiorna Argos», che
  apre la pagina per scaricarla.

**Limite noto:** Google non permette il suo accesso («Accedi con Google») dentro
app come questa. Nelle piattaforme usa un altro metodo, per esempio e-mail e
password.

## Sicurezza e dati

- Le pagine non possono dare comandi ad Argos né leggere file che non hai scelto.
- Sono ammessi solo indirizzi `https`, tranne `localhost`.
- Argos non raccoglie dati. Oltre a scaricare l'icona di ogni piattaforma,
  contatta da sé solo GitHub, una volta al giorno, per sapere qual è l'ultima
  versione. La protezione di Windows dai siti pericolosi (SmartScreen) resta attiva.
- Accessi e impostazioni stanno in `%LOCALAPPDATA%\ArgosData`, sul tuo PC.

Hai trovato un problema di sicurezza? Segnalalo in privato: vedi
[SECURITY.md](SECURITY.md).

## Installare su molti PC

```bat
Argos-<versione>-Windows-x64.exe --quiet
"%LOCALAPPDATA%\Argos\argos.exe" --install piattaforme.json
```

I comandi vanno eseguiti come l'utente che userà Argos. Per togliere tutto:
`argos.exe --uninstall --quiet`.

## Sviluppo

Rust con [Tauri 2](https://v2.tauri.app) e WebView2.

- `core/`: configurazione, domini ammessi, icone, versioni. `cargo test`
  funziona su ogni sistema.
- `app/`: l'app Windows. Si compila con
  `npx @tauri-apps/cli@2 build --no-bundle` in `app/`. Non c'è un installer a
  parte: `argos.exe`, aperto da dove è stato scaricato, installa sé stesso.
- `tests/e2e/`: prova del programma vero su Windows, eseguita da GitHub Actions.

Ogni commit alza la versione in `Cargo.toml` e la usa come titolo (`v0.2.0`),
con la descrizione nel corpo. Se le prove passano, GitHub Actions pubblica la
release. Non mettere indirizzi di piattaforme vere negli esempi o nei test.

## Licenza

[MIT](LICENSE). Le licenze dei componenti usati sono in `LICENZE.html`, allegato
a ogni release.
