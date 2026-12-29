// Prova l'installer vero su Windows: installa Argos, crea un'app da un file di
// configurazione, apre la finestra e salva file veri passando dai dialoghi.
import { spawn, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import { chromium } from 'playwright-core';

const OUT = path.resolve('out');
fs.rmSync(OUT, { recursive: true, force: true });
fs.mkdirSync(OUT, { recursive: true });
const local = process.env.LOCALAPPDATA;
const appDir = path.join(local, 'ArgosData', 'apps', 'prova-uno');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = 0;
function check(name, ok, detail = '') {
  console.log(`${ok ? 'ok  ' : 'FAIL'} ${name}${ok ? '' : ` ${detail}`}`);
  if (!ok) failed += 1;
}
async function until(fn, ms = 20000) {
  for (const end = Date.now() + ms; Date.now() < end; await sleep(250)) {
    const v = await fn();
    if (v) return v;
  }
  return false;
}
function ps(script) {
  const r = spawnSync('powershell', ['-NoProfile', '-Command', script], { encoding: 'utf8' });
  return (r.stdout + r.stderr).trim();
}
// Scrive il percorso nel dialogo aperto, qualunque sia la lingua, e conferma.
async function fillDialog(file, { overwrite = false } = {}) {
  const title = await until(() => ps(`Add-Type @"
using System; using System.Text; using System.Runtime.InteropServices;
public class W { [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
[DllImport("user32.dll")] public static extern int GetClassName(IntPtr h, StringBuilder s, int n);
[DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int n); }
"@
$h=[W]::GetForegroundWindow(); $c=New-Object Text.StringBuilder 99; [void][W]::GetClassName($h,$c,99)
if ($c.ToString() -eq '#32770') { $t=New-Object Text.StringBuilder 99; [void][W]::GetWindowText($h,$t,99); $t.ToString() }`));
  await sleep(800);
  shot('dialogo-' + path.basename(file));
  const keys = overwrite ? `Start-Sleep -Milliseconds 1500; $s.SendKeys('%y')` : '';
  ps(`$s=New-Object -ComObject WScript.Shell; $s.SendKeys('^a'); $s.SendKeys('${file}'); Start-Sleep -Milliseconds 400; $s.SendKeys('{ENTER}'); ${keys}`);
  return title;
}
function shot(name) {
  ps(`Add-Type -AssemblyName System.Windows.Forms,System.Drawing; $b=[Windows.Forms.Screen]::PrimaryScreen.Bounds
$i=New-Object Drawing.Bitmap $b.Width,$b.Height; [Drawing.Graphics]::FromImage($i).CopyFromScreen(0,0,0,0,$i.Size); $i.Save('${path.join(OUT, name)}.png')`);
}

const icon = fs.readFileSync('../../app/icons/128x128.png');
const page = `<!doctype html><title>Prova uno</title><link rel=manifest href=/m.json><h1>Piattaforma di prova</h1>
<a id=win href=/ target=_blank rel=noopener>Nuova finestra</a> <a id=att href=/file target=_blank>Allegato</a>
<a id=ext href=http://127.0.0.1:4599/esterno target=_blank>Esterno</a>
<button id=dl>Scarica</button> <button id=pick>Salva</button> <button id=again>Salva ancora</button><p id=log></p>
<script>
dl.onclick=()=>{const a=document.createElement('a');a.href=URL.createObjectURL(new Blob(['scaricato']));a.download='rapporto.csv';a.click()};
let h; const w=async t=>{const s=await h.createWritable();await s.write(t);await s.close();log.textContent=t};
pick.onclick=async()=>{try{h=await showSaveFilePicker({suggestedName:'doc.txt'});await w('primo')}catch(e){log.textContent=e}};
again.onclick=()=>w('secondo').catch(e=>log.textContent=e);
</script>`;
let external = 0;
const server = http.createServer((req, res) => {
  if (req.url === '/m.json') return res.end(JSON.stringify({ icons: [{ src: '/i.png', sizes: '128x128' }] }));
  if (req.url === '/i.png') return res.end(icon);
  if (req.url === '/file') {
    res.setHeader('Content-Disposition', 'attachment; filename="allegato.txt"');
    return res.end('allegato');
  }
  if (req.url === '/esterno') external += 1;
  res.setHeader('Content-Type', 'text/html');
  res.end(page);
}).listen(4599);

const setup = fs.readdirSync('../../target/release/bundle/nsis').find((f) => f.endsWith('.exe'));
const run = (file, args) => new Promise((r) => spawn(file, args).on('exit', r).on('error', r));
check('installer', (await run(path.resolve('../../target/release/bundle/nsis', setup), ['/S'])) === 0);
const exe = path.join(local, 'Argos', 'argos.exe');
check('Argos installato', fs.existsSync(exe), exe);

fs.writeFileSync('out/prova.argos', 'Prova uno = http://localhost:4599\n');
check('app creata dal file', (await run(exe, ['--install', path.resolve('out/prova.argos')])) === 0);
const links = [path.join(process.env.APPDATA, 'Microsoft/Windows/Start Menu/Programs/Prova uno.lnk'), path.join(process.env.USERPROFILE, 'Desktop/Prova uno.lnk')];
check('collegamenti', links.every((l) => fs.existsSync(l)), links.join());
check('icona del sito', fs.existsSync(path.join(appDir, 'icon.ico')));
const aumid = ps(`(Get-StartApps | Where-Object Name -eq 'Prova uno').AppID`);
check('identità separata', aumid === 'Argos.App.prova-uno', aumid);
const UNINSTALL = 'HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\Argos.prova-uno';
check('voce in App installate', ps(`(Get-ItemProperty '${UNINSTALL}').DisplayName`) === 'Prova uno');

// Finestra di gestione.
const manager = spawn(exe, [path.resolve('out/prova.argos')]);
await sleep(6000);
shot('gestione');
manager.kill();

process.env.WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS = '--remote-debugging-port=9333';
// Dal collegamento, come farebbe una persona.
ps(`Start-Process '${links[1]}'`);
const browser = await until(() => chromium.connectOverCDP('http://127.0.0.1:9333').catch(() => null), 40000);
if (!browser) {
  shot('errore');
  check('finestra aperta', false);
  console.log(ps(`Get-CimInstance Win32_Process | Where-Object Name -match 'argos|webview2' | ForEach-Object { $_.Name + ' ' + $_.CommandLine.Substring(0, [Math]::Min(600, $_.CommandLine.Length)) }`));
  console.log(ps(`Get-WinEvent -FilterHashtable @{LogName='Application'; Level=2} -MaxEvents 5 -ErrorAction SilentlyContinue | Format-List TimeCreated, Message`));
  ps(`Get-Process argos -ErrorAction SilentlyContinue | Stop-Process -Force`);
  const direct = spawnSync(exe, ['--app', 'prova-uno'], { encoding: 'utf8', timeout: 15000 });
  console.log('diretto:', direct.status, direct.signal, direct.stdout, direct.stderr);
  process.exit(1);
}
const context = browser.contexts()[0];
const pages = () => context.pages();
const first = await until(() => pages().find((p) => p.url().startsWith('http://localhost:4599')));
check('piattaforma caricata', !!first);
check('si comporta come app installata', await first.evaluate(() =>
  matchMedia('(display-mode: standalone)').matches && !matchMedia('(display-mode: browser)').matches));
const ipc = await first.evaluate(() => window.__TAURI_INTERNALS__?.invoke('installed').then(() => 'concesso', (e) => String(e)) ?? 'assente');
check('nessun comando per le pagine', ipc !== 'concesso', ipc);

await first.click('#win');
check('nuova finestra', await until(() => pages().length === 2), String(pages().length));
await sleep(1500);
shot('due-finestre');
for (const p of pages()) if (p !== first) await p.close().catch(() => {});
await sleep(1000);

await first.click('#ext');
check('sito esterno nel browser di sistema', await until(() => external > 0));
check('sito esterno non in Argos', pages().every((p) => !p.url().includes('127.0.0.1')));
await sleep(3000);
ps(`Get-Process msedge -ErrorAction SilentlyContinue | Where-Object MainWindowTitle | Stop-Process -Force; $s=New-Object -ComObject WScript.Shell; [void]$s.AppActivate('Prova uno')`);
await sleep(1000);

const csv = path.join(OUT, 'rapporto.csv');
fs.writeFileSync(csv, 'vecchio contenuto più lungo');
await first.click('#dl');
check('dialogo di salvataggio', await fillDialog(csv, { overwrite: true }));
check('download sul file esistente', await until(() => fs.readFileSync(csv, 'utf8') === 'scaricato'), fs.readFileSync(csv, 'utf8'));

const att = path.join(OUT, 'allegato.txt');
await first.click('#att');
await fillDialog(att);
check('allegato in nuova finestra', await until(() => fs.existsSync(att) && fs.readFileSync(att, 'utf8') === 'allegato'));
check('nessuna finestra vuota', await until(() => pages().length === 1), String(pages().length));

const doc = path.join(OUT, 'doc.txt');
await first.click('#pick');
await fillDialog(doc);
check('salva con nome dalla pagina', await until(() => fs.existsSync(doc) && fs.readFileSync(doc, 'utf8') === 'primo'), await first.textContent('#log'));
await first.click('#again');
check('secondo salvataggio senza domande', await until(() => fs.readFileSync(doc, 'utf8') === 'secondo', 8000), await first.textContent('#log'));
shot('finale');

ps(`Get-Process argos -ErrorAction SilentlyContinue | Stop-Process -Force`);
await sleep(4000);
check('rimozione', (await run(exe, ['--remove', 'prova-uno'])) === 0);
check('nessun residuo', !fs.existsSync(appDir) && links.every((l) => !fs.existsSync(l)));
server.close();
console.log(failed ? `${failed} prove non riuscite` : 'Tutto a posto');
process.exit(failed ? 1 : 0);
