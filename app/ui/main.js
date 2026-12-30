const { invoke } = window.__TAURI__.core;
const { listen } = window.__TAURI__.event;
const $ = (id) => document.getElementById(id);
let busy = false;

function say(text = '', bad = false) {
  $('message').textContent = text;
  $('message').hidden = !text;
  $('message').classList.toggle('bad', bad);
}

function el(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text) node.textContent = text;
  return node;
}

function row(item) {
  const li = el('li');
  li.dataset.id = item.id;
  if (item.icon) {
    const img = el('img');
    img.src = item.icon;
    img.alt = '';
    li.append(img);
  } else {
    li.append(el('span', 'blank', item.name[0].toUpperCase()));
  }
  const text = el('div', 'text');
  text.append(el('div', 'name', item.name), el('div', 'address', [item.address, ...item.extra_hosts].join(', ')));
  li.append(text);
  return { li, text };
}

function button(label, run) {
  const b = el('button', '', label);
  b.onclick = run;
  return b;
}

async function refresh() {
  const items = await invoke('installed');
  $('empty').hidden = items.length > 0;
  $('list').replaceChildren(...items.map((item) => {
    const { li } = row(item);
    const remove = button('Rimuovi', async () => {
      // Il secondo clic conferma.
      if (!remove.dataset.sure) {
        remove.dataset.sure = '1';
        remove.textContent = 'Rimuovere?';
        setTimeout(() => { delete remove.dataset.sure; remove.textContent = 'Rimuovi'; }, 4000);
        return;
      }
      try {
        await invoke('remove', { id: item.id });
        say(`${item.name} rimossa.`);
      } catch (e) { say(e, true); }
      refresh();
    });
    li.append(button('Apri', () => invoke('open_app', { id: item.id }).catch((e) => say(e, true))), remove);
    return li;
  }));
}

function review(items) {
  if (!items) return;
  say();
  $('pending').replaceChildren(...items.map((item) => {
    const { li, text } = row(item);
    text.append(el('div', 'state', item.installed ? 'Già installata, verrà aggiornata' : ''));
    return li;
  }));
  $('confirm').textContent = items.length === 1 ? 'Installa 1 app' : `Installa ${items.length} app`;
  $('review').hidden = false;
}

const load = (command) => busy || invoke(command).then(review).catch((e) => say(e, true));

$('load').onclick = () => load('pick_config');
$('cancel').onclick = () => { $('review').hidden = true; };
$('confirm').onclick = async () => {
  busy = true;
  for (const b of ['load', 'cancel', 'confirm']) $(b).disabled = true;
  let failed = 0;
  for (const li of $('pending').children) {
    const state = li.querySelector('.state');
    state.textContent = 'Installazione…';
    try {
      await invoke('install', { id: li.dataset.id });
      state.textContent = 'Installata';
    } catch (e) {
      failed += 1;
      state.textContent = e;
      state.classList.add('bad');
    }
  }
  busy = false;
  for (const b of ['load', 'cancel', 'confirm']) $(b).disabled = false;
  if (!failed) {
    $('review').hidden = true;
    say('Fatto: trovi le app sul desktop e nel menu Start.');
  }
  refresh();
};

invoke('new_version').then((version) => {
  if (!version) return;
  const bar = $('update');
  bar.querySelector('span').textContent = `È disponibile Argos ${version}.`;
  bar.querySelector('button').onclick = () => invoke('open_release');
  bar.hidden = false;
});
listen('config-file', () => load('startup_config'));
refresh();
load('startup_config');
