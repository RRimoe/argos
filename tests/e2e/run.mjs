// Prova l'installer vero su Windows: installa Argos, crea un'app da un file di
// configurazione, apre le finestre e salva file veri passando dai dialoghi.
// Usa il protocollo DevTools senza Playwright, che gestirebbe da sé i download.
import { spawn, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';

const OUT = path.resolve('out');
fs.rmSync(OUT, { recursive: true, force: true });
fs.mkdirSync(OUT, { recursive: true });
const local = process.env.LOCALAPPDATA;
const appDir = path.join(local, 'ArgosData', 'apps', 'prova-uno');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = 0;
function check(name, ok, detail = '') {
  console.log(`${ok ? 'ok  ' : 'FAIL'} ${name}${ok ? '' : ` [${detail}]`}`);
  if (!ok) { failed += 1; shot(`errore-${failed}`); }
}
// Se i salvataggi non funzionano le prove dopo aspetterebbero a vuoto.
function stopIfFailed() {
  if (failed) { console.log(`${failed} prove non riuscite: mi fermo`); process.exit(1); }
}
async function until(fn, ms = 15000) {
  for (const end = Date.now() + ms; Date.now() < end; await sleep(250)) {
    const v = await fn();
    if (v) return v;
  }
  return false;
}
const output = (r) => (r.stdout + r.stderr).trim();
const ps = (script) => output(spawnSync('powershell', ['-NoProfile', '-Command', script], { encoding: 'utf8' }));
const desktop = (action, file = '') =>
  output(spawnSync('powershell', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', 'desktop.ps1', action, file], { encoding: 'utf8' }));
const shot = (name) => desktop('shot', path.join(OUT, `${name}.png`));
const read = (file) => (fs.existsSync(file) ? fs.readFileSync(file, 'utf8') : '(manca)');
const run = (file, args) => new Promise((r) => spawn(file, args).on('exit', r).on('error', r));

const facts = () => [ps(`Get-CimInstance Win32_Process -Filter "Name='argos.exe'" | ForEach-Object { "$($_.ProcessId) $($_.CreationDate.ToString('HH:mm:ss')) thread $($_.ThreadCount) $($_.CommandLine)" }`),
  read(path.join(appDir, 'argos.log')), desktop('windows'), new Date().toISOString()].join(' | ');

// ---- DevTools ----
const targets = () => fetch('http://127.0.0.1:9333/json/list').then((r) => r.json())
  .then((l) => l.filter((t) => t.type === 'page')).catch(() => []);
async function open(match, ms = 30000) {
  const target = await until(async () => (await targets()).find((t) => t.id === match || t.url.includes(match)), ms);
  if (!target) return null;
  const ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((r, e) => { ws.onopen = r; ws.onerror = e; });
  let next = 0;
  const waiting = new Map();
  ws.onmessage = ({ data }) => { const m = JSON.parse(data); waiting.get(m.id)?.(m); };
  const send = (method, params = {}) => new Promise((r) => { next += 1; waiting.set(next, r); ws.send(JSON.stringify({ id: next, method, params })); });
  const evaluate = async (expression) => {
    const { result } = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    return result?.exceptionDetails ? `errore: ${result.exceptionDetails.exception?.description}` : result?.result?.value;
  };
  return {
    id: target.id,
    evaluate,
    // Un clic vero, con il gesto dell'utente che i browser richiedono.
    async click(selector) {
      const { x, y } = await evaluate(`(()=>{const r=document.querySelector('${selector}').getBoundingClientRect();return{x:r.x+r.width/2,y:r.y+r.height/2}})()`);
      for (const type of ['mousePressed', 'mouseReleased']) await send('Input.dispatchMouseEvent', { type, x, y, button: 'left', clickCount: 1 });
    },
    shows: (condition, ms) => until(() => evaluate(condition).then((v) => v === true), ms),
  };
}

// ---- Piattaforma di prova ----
desktop('icon', path.join(OUT, 'icona.png'));
const icon = fs.readFileSync('out/icona.png');
const page = `<!doctype html><title>Prova uno</title><link rel=manifest href=/m.json><h1>Piattaforma di prova</h1>
<a id=win href=/ target=_blank rel=noopener>Nuova finestra</a> <a id=att href=/file target=_blank>Allegato</a>
<a id=ext href=http://127.0.0.1:4599/esterno target=_blank>Esterno</a> <button id=stampa>Stampa</button>
<button id=dl>Scarica</button> <button id=pick>Salva</button> <button id=again>Salva ancora</button><p id=log></p>
<script>
stampa.onclick=()=>{const w=window.stampaAperta=open('','_blank','width=500,height=400');w.document.write('<title>Stampa</title>pronta')};
dl.onclick=()=>{const a=document.createElement('a');a.href=URL.createObjectURL(new Blob(['scaricato']));a.download='rapporto.csv';a.click()};
let h; const w=async t=>{const s=await h.createWritable();await s.write(t);await s.close();log.textContent=t};
pick.onclick=async()=>{try{h=await showSaveFilePicker({suggestedName:'doc.txt'});await w('primo')}catch(e){log.textContent=e}};
again.onclick=()=>w('secondo').catch(e=>log.textContent=e);
</script>`;
let external = 0;
let asked = 0;
const server = http.createServer((req, res) => {
  if (req.url === '/m.json') return res.end(JSON.stringify({ icons: [{ src: '/i.png', sizes: '128x128' }] }));
  if (req.url === '/i.png') return res.end(icon);
  if (req.url === '/file') {
    asked = Date.now();
    res.setHeader('Content-Disposition', 'attachment; filename="allegato.txt"');
    return res.end('allegato');
  }
  if (req.url === '/esterno') external += 1;
  res.setHeader('Content-Type', 'text/html');
  res.end(page);
}).listen(4599);

// Una piattaforma aziendale in http: per il browser non è «sicura» come localhost.
fs.appendFileSync(path.join(process.env.SystemRoot, 'System32/drivers/etc/hosts'), '\r\n127.0.0.1 intranet.prova\r\n');

// ---- Installazione ----
const dist = '../../dist';
const setup = path.resolve(dist, fs.readdirSync(dist).find((f) => f.endsWith('.exe')));
const exe = path.join(local, 'Argos', 'argos.exe');
const programs = path.join(process.env.APPDATA, 'Microsoft/Windows/Start Menu/Programs');
const own = [path.join(programs, 'Argos.lnk'), path.join(process.env.USERPROFILE, 'Desktop/Argos.lnk')];
const uninstallKey = 'HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\Argos';
check('senza installare non crea app', (await run(setup, ['--install', 'nessuno.json'])) !== 0);
const wizard = run(setup, []);
shot('installer');
const answer = desktop('yes');
check('installer', answer === 'ok Argos' && (await wizard) === 0, answer);
check('Argos installato', fs.existsSync(exe) && own.every((l) => fs.existsSync(l)), exe);
check('Argos in App installate', ps(`(Get-ItemProperty '${uninstallKey}').DisplayName`) === 'Argos');
check('Argos si apre dopo l\'installazione', await until(() => desktop('windows').includes('Argos')), desktop('windows'));
ps(`Get-Process argos | Stop-Process -Force`);
await sleep(2000);

fs.writeFileSync('out/prova.json', JSON.stringify({ piattaforme: [{ nome: 'Prova uno', url: 'http://intranet.prova:4599' }, { nome: '', url: '' }] }));
check('app creata dal file', (await run(exe, ['--install', path.resolve('out/prova.json')])) === 0);
const links = [path.join(programs, 'Prova uno.lnk'), path.join(process.env.USERPROFILE, 'Desktop/Prova uno.lnk')];
check('collegamenti', links.every((l) => fs.existsSync(l)), links.join());
const pixel = ps(`Add-Type -AssemblyName System.Drawing; $b=New-Object Drawing.Bitmap '${path.join(appDir, 'icon.png')}'; $b.GetPixel(64,64).Name`);
check('icona del sito', pixel === 'ffff4500', pixel);
const aumid = await until(() => ps(`(Get-StartApps | Where-Object Name -eq 'Prova uno').AppID`), 30000);
check('identità separata', aumid === 'Argos.App.prova-uno', aumid);
check('voce in App installate', ps(`(Get-ItemProperty 'HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\Argos.prova-uno').DisplayName`) === 'Prova uno');

// Porta di controllo per la prova. La variabile d'ambiente di WebView2 non vale
// per i processi elevati come quelli di GitHub Actions: serve la policy.
// Prima la chiave madre: New-Item -Force cancella quelle al suo interno.
ps(`New-Item 'HKLM:\\Software\\Policies\\Microsoft\\Edge' -Force -ErrorAction SilentlyContinue | Out-Null; Set-ItemProperty 'HKLM:\\Software\\Policies\\Microsoft\\Edge' HideFirstRunExperience 1 -Type DWord`);
for (const hive of ['HKLM', 'HKCU']) {
  const key = `${hive}:\\Software\\Policies\\Microsoft\\Edge\\WebView2\\AdditionalBrowserArguments`;
  ps(`New-Item '${key}' -Force | Out-Null; Set-ItemProperty '${key}' 'argos.exe' '--remote-debugging-port=9333'`);
}

// ---- Finestra di gestione, aperta con il file come trascinandolo sull'icona ----
fs.writeFileSync(path.join(local, 'ArgosData', 'update.json'), JSON.stringify({ checked: Math.floor(Date.now() / 1000), latest: '99.0.0' }));
const manager = spawn(exe, [path.resolve('out/prova.json')]);
const ui = await open('tauri.localhost');
check('gestione aperta', !!ui);
check('file proposto', await ui?.shows(`!document.querySelector('#review').hidden`));
check('avviso di nuova versione', await ui?.shows(`document.querySelector('#update').innerText.includes('99.0.0')`));
shot('gestione');
await ui?.click('#confirm');
check('installa dalla finestra', await ui?.shows(`document.querySelector('#message').textContent.startsWith('Fatto')`), await ui?.evaluate('document.body.innerText'));
check('elenco delle app', await ui?.shows(`document.querySelector('#list').innerText.includes('Prova uno')`));
shot('gestione-dopo');
manager.kill();
await until(async () => (await targets()).length === 0);
await sleep(2000);

const quit = async () => {
  ps(`Get-Process argos -ErrorAction SilentlyContinue | ForEach-Object { [void]$_.CloseMainWindow() }`);
  const gone = await until(() => ps(`@(Get-Process argos -ErrorAction SilentlyContinue).Count`) === '0', 15000);
  check('chiudendo la finestra Argos finisce', gone, facts());
};
ps(`Start-Process '${links[1]}'`);
await (await open('intranet.prova:4599'))?.shows(`document.readyState === 'complete'`);
await quit();

// ---- Piattaforma, dal collegamento come farebbe una persona ----
ps(`Start-Process '${links[1]}'`);
const first = await open('intranet.prova:4599');
check('piattaforma caricata', await first?.shows(`document.readyState === 'complete' && !!document.querySelector('#ext')`));
if (!first) process.exit(1);
check('http con tutte le funzioni', await first.shows(`isSecureContext && 'showSaveFilePicker' in window && !!crypto.subtle`, 5000));
let found = '';
check('tasto Aggiorna Argos', await until(() => (found = desktop('find', 'Aggiorna Argos')) === 'ok'), found);
const flags = ps(`(Get-CimInstance Win32_Process -Filter "Name='msedgewebview2.exe'").CommandLine -match 'msPdfOOUI'`);
check('protezione dai siti pericolosi', flags.includes('msPdfOOUI') && !flags.includes('msSmartScreenProtection'), flags);
check('si comporta come app installata', await first.shows(`matchMedia('(display-mode: standalone)').matches && !matchMedia('(display-mode: browser)').matches`, 5000),
  JSON.stringify(await first.evaluate(`[location.href, document.readyState, innerWidth, String(matchMedia).slice(0, 80), typeof __TAURI_INTERNALS__, matchMedia('(display-mode: standalone)').media]`)));
const ipc = await first.evaluate(`window.__TAURI_INTERNALS__ ? window.__TAURI_INTERNALS__.invoke('installed').then(() => 'concesso', (e) => 'negato: ' + e) : 'assente'`);
check('nessun comando per le pagine', /^(negato|assente)/.test(ipc), ipc);

await first.evaluate(`document.cookie = 'sessione=attiva;max-age=9999'`);

const handle = desktop('handle');
const shown = () => desktop('windows').split(/\r?\n/).filter((l) => l && !l.endsWith('(nascosta)'));
let pressed = desktop('menu', 'Nuova finestra');
check('tasto Nuova finestra di Argos', await until(() => shown().length === 2), `${pressed}: ${shown().join(' / ')}`);
shot('tasto-nuova-finestra');
const closeOthers = async () => {
  desktop('close-others', handle);
  return until(() => shown().length === 1);
};
const mine = await until(async () => (await targets()).find((t) => t.id !== first.id && t.url.includes('4599')));
const twin = mine && await open(mine.id);
check('stesso accesso nella nuova finestra', await twin?.shows(`document.cookie.includes('sessione')`));
await closeOthers();

await first.click('#win');
check('link in una nuova finestra', await until(() => shown().length === 2), shown().join(' / '));
const second = await until(async () => (await targets()).find((t) => t.id !== first.id && t.url.includes('4599')));
check('stessa piattaforma nella nuova finestra', !!second, JSON.stringify((await targets()).map((t) => t.url)));
shot('due-finestre');
console.log('registro:', read(path.join(appDir, 'argos.log')), '| tutte le finestre:', desktop('windows'));
await first.click('#stampa');
check('finestra di stampa', await until(() => shown().some((l) => l === 'Stampa')), shown().join(' / '));
await first.evaluate('stampaAperta.close()');
check('la pagina può chiudere una sua finestra', await until(() => !shown().includes('Stampa') && shown().length === 2), shown().join(' / '));
check('le finestre in più si chiudono', await closeOthers(), shown().join(' / '));

stopIfFailed();
const csv = path.join(OUT, 'rapporto.csv');
fs.writeFileSync(csv, 'vecchio contenuto più lungo');
await first.click('#dl');
await sleep(1500);
shot('salva-con-nome');
let said = desktop('save', csv);
check('dialogo di salvataggio', said === 'ok Salva con nome', said);
check('download sul file esistente', await until(() => read(csv) === 'scaricato'), read(csv));
shot('dopo-download');
check('cartella ricordata', read(path.join(appDir, 'last-folder')) === OUT, read(path.join(appDir, 'last-folder')));

// Misura provvisoria.
async function measure(page, name) {
  for (let i = 1; i <= 6; i += 1) {
    const t = Date.now(); asked = 0;
    await page.click('#att');
    let r = 'nessun dialogo';
    while (r === 'nessun dialogo' && Date.now() - t < 60000) r = desktop('cancel');
    console.log(`MISURA ${name} ${i}: sito ${asked - t} ms, dialogo ${Date.now() - t} ms ${r}`);
    await until(async () => (await targets()).length === 1);
    await sleep(500);
  }
}
await measure(first, 'normale');
await quit();
for (const hive of ['HKLM', 'HKCU']) ps(`Set-ItemProperty '${hive}:\\Software\\Policies\\Microsoft\\Edge\\WebView2\\AdditionalBrowserArguments' 'argos.exe' '--remote-debugging-port=9333 --disable-features=msWebOOUI,msPdfOOUI,HttpsUpgrades,msSmartScreenProtection'`);
ps(`Start-Process '${links[1]}'`);
const other = await open('intranet.prova:4599');
await other.shows(`document.readyState === 'complete'`);
await sleep(2000);
console.log('MISURA argomenti', ps(`(Get-CimInstance Win32_Process -Filter "Name='msedgewebview2.exe'").CommandLine -match 'remote-debugging-port'`).slice(0, 1500));
await measure(other, 'senza SmartScreen');
process.exit(1);
const att = path.join(OUT, 'allegato.txt');
const clicked = Date.now();
await first.click('#att');
said = await until(() => { const r = desktop('save', att); return r !== 'nessun dialogo' && r; }, 45000);
console.log(`allegato: chiesto al sito dopo ${asked - clicked} ms, salvato dopo ${Date.now() - clicked} ms`);
check('allegato senza attese', Date.now() - clicked < 12000);
check('allegato in nuova finestra', await until(() => read(att) === 'allegato'), said);
check('la finestra del download si chiude', await until(async () => (await targets()).length === 1), JSON.stringify((await targets()).map((t) => t.url)));
check('nessuna finestra vuota', await until(() => shown().length === 1), shown().join(' / '));

await first.click('#att');
said = desktop('cancel');
check('salvataggio annullato', said === 'ok' && await until(async () => (await targets()).length === 1), `${said} ${(await targets()).length}`);

const doc = path.join(OUT, 'doc.txt');
await first.click('#pick');
said = desktop('save', doc);
check('salva con nome dalla pagina', await until(() => read(doc) === 'primo'), `${said}; ${await first.evaluate('log.textContent')}`);
await first.click('#again');
check('secondo salvataggio senza domande', await until(() => read(doc) === 'secondo', 8000), await first.evaluate('log.textContent'));
await sleep(1500);
shot('finale');

stopIfFailed();
await first.click('#ext');
check('sito esterno nel browser di sistema', await until(() => external > 0));
check('sito esterno non in Argos', (await targets()).every((t) => !t.url.includes('127.0.0.1')));

// ---- Accesso che resta, e rimozione ----
desktop('maximize');
await sleep(1000);
await quit();
const opening = desktop('watch', exe);
console.log(`apertura:\n${opening}`);
const sizes = opening.split(/\r?\n/).filter((l) => l.includes('Tauri Window'));
check('si apre già a tutto schermo, senza altre finestre', sizes.length === 1, opening);
await quit();
ps(`Start-Process '${links[1]}'`);
const again = await open('intranet.prova:4599', 20000);
check('riapertura', !!again, facts());
check('accesso conservato alla riapertura', await again?.shows(`document.cookie.includes('sessione')`, 5000));
stopIfFailed();
check('aggiornamento con un\'app aperta', (await run(setup, ['--quiet'])) === 0 && fs.existsSync(exe) && (await targets()).length === 1);
check('non si rimuove mentre è aperta', (await Promise.race([run(exe, ['--remove', 'prova-uno']), sleep(3000).then(() => 'dialogo')])) !== 0 && fs.existsSync(links[1]));
ps(`Get-Process argos | Stop-Process -Force`);
await sleep(4000);
check('rimozione', (await run(exe, ['--remove', 'prova-uno'])) === 0);
check('nessun residuo', !fs.existsSync(appDir) && links.every((l) => !fs.existsSync(l)));
check('nessuna copia vecchia dopo un aggiornamento', (await run(setup, ['--quiet'])) === 0 && fs.readdirSync(path.dirname(exe)).join() === 'argos.exe', fs.readdirSync(path.dirname(exe)).join());
check('disinstallazione', (await run(exe, ['--uninstall', '--quiet'])) === 0);
check('Argos rimosso', !fs.existsSync(path.dirname(exe)) && !fs.existsSync(path.join(local, 'ArgosData')) && own.every((l) => !fs.existsSync(l)) && ps(`Test-Path '${uninstallKey}'`) === 'False');
server.close();
server.closeAllConnections();
console.log(failed ? `${failed} prove non riuscite` : 'Tutto a posto');
process.exit(failed ? 1 : 0);
