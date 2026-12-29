# Argos

Installa le piattaforme web come app di Windows: ognuna con la sua icona, la
sua finestra senza interfaccia del browser e i suoi dati di accesso. Le
piattaforme non vanno modificate.

## Uso

1. Apri `Argos-<versione>-Windows-x64.exe` e conferma. Si installa solo per il
   tuo utente, senza permessi di amministratore. Senza finestre: `--quiet`.
2. Compila il [modello](examples/modello.json) con nome e indirizzo di ogni
   piattaforma. Le voci vuote vengono saltate.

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
può rimuovere. Ricaricando il file, le app si aggiornano. Per installare senza
finestre: `argos.exe --install file.json`.

## Cosa fa una piattaforma dentro Argos

- **Salvare:** le pagine che usano la File System Access API riscrivono i file
  scelti senza altre domande. I download normali aprono «Salva con nome», che
  ricorda l'ultima cartella e può sostituire un file esistente.
- **Finestre:** «Nuova finestra», in alto, apre un'altra finestra della stessa
  piattaforma. I link e i comandi che aprono una nuova finestra della
  piattaforma ne aprono una vera, con lo stesso accesso. La pagina risulta
  installata (`display-mode: standalone`).
- **Siti esterni:** si aprono nel browser di sistema. Restano in Argos il
  dominio indicato, i suoi sottodomini e quelli in `altriDomini`.
- **Sicurezza:** le pagine non possono chiamare comandi di Argos né leggere file
  che non hai scelto. Sono ammessi solo indirizzi `https`, tranne `localhost`.

Google non permette il suo accesso dalle finestre incorporate: nelle
piattaforme va usato un altro metodo.

## Sviluppo

Rust con [Tauri 2](https://v2.tauri.app) e WebView2.

- `core/`: configurazione, domini ammessi, scelta delle icone. `cargo test`
  funziona su ogni sistema.
- `app/`: l'app Windows. Si compila con
  `npx @tauri-apps/cli@2 build --no-bundle` in `app/`. Non c'è un installer a
  parte: `argos.exe`, aperto da dove è stato scaricato, installa sé stesso.
- `tests/e2e/`: prova dell'installer su Windows, eseguita da GitHub Actions.

Ogni commit alza la versione in `Cargo.toml` e la usa come titolo (`v0.1.1`),
con la descrizione nel corpo. Se le prove passano, GitHub Actions pubblica una
release con l'installer.
