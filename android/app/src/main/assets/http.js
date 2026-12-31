// Le piattaforme interne in http. Il motore del browser lì spegne posizione,
// appunti e altro; qui tornano, con la stessa forma, e il lavoro lo fa Argos.
(() => {
  const port = window.argosHttp;
  if (!port || window.isSecureContext) return;
  const calls = new Map();
  // A caso, perché la pagina e i suoi riquadri non usino gli stessi numeri.
  let next = 1 + Math.floor(Math.random() * 1e9);
  const send = (op, data, on) => {
    const id = next++;
    calls.set(id, on);
    port.postMessage(JSON.stringify({ ...data, op, id }));
    return id;
  };
  port.onmessage = ({ data }) => {
    const message = JSON.parse(data);
    calls.get(message.id)?.(message);
  };
  const ask = (op, data) => new Promise((resolve, reject) => {
    const id = send(op, data, (answer) => {
      calls.delete(id);
      if (answer.error) reject(new DOMException(answer.error, 'NotAllowedError'));
      else resolve(answer.ok);
    });
  });
  send('hello');
  const define = (target, name, value) => Object.defineProperty(target, name, { value, configurable: true, writable: true });

  define(crypto, 'randomUUID', () => {
    const b = crypto.getRandomValues(new Uint8Array(16));
    b[6] = (b[6] & 15) | 64;
    b[8] = (b[8] & 63) | 128;
    const hex = [...b].map((n) => n.toString(16).padStart(2, '0')).join('');
    return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
  });

  // ---- Appunti ----
  class ClipboardItem {
    #data;
    constructor(data) { this.#data = data; }
    get types() { return Object.keys(this.#data); }
    async getType(type) {
      if (!(type in this.#data)) throw new DOMException(`Manca ${type}`, 'NotFoundError');
      const value = await this.#data[type];
      return value instanceof Blob ? value : new Blob([value], { type });
    }
  }
  const base64 = (blob) => new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(reader.result.slice(reader.result.indexOf(',') + 1));
    reader.onerror = () => reject(reader.error);
    reader.readAsDataURL(blob);
  });
  const paste = () => {
    // Leggere gli appunti si può solo in risposta a un tocco.
    if (navigator.userActivation && !navigator.userActivation.isActive) {
      return Promise.reject(new DOMException('Serve un tocco.', 'NotAllowedError'));
    }
    return ask('paste');
  };
  const clipboard = Object.assign(new EventTarget(), {
    writeText: async (text) => { await ask('copy', { text: String(text) }); },
    readText: async () => (await paste()).text ?? '',
    write: async (items) => {
      const copy = {};
      for (const item of items) {
        for (const type of item.types) {
          const blob = await item.getType(type);
          if (type === 'text/plain') copy.text = await blob.text();
          else if (type === 'text/html') copy.html = await blob.text();
          else if (type.startsWith('image/')) { copy.image = await base64(blob); copy.type = type; }
        }
      }
      await ask('copy', copy);
    },
    read: async () => {
      const { text, html } = await paste();
      const data = {};
      if (text != null) data['text/plain'] = new Blob([text], { type: 'text/plain' });
      if (html != null) data['text/html'] = new Blob([html], { type: 'text/html' });
      return Object.keys(data).length ? [new ClipboardItem(data)] : [];
    },
  });
  define(window, 'ClipboardItem', ClipboardItem);
  define(navigator, 'clipboard', clipboard);

  // ---- Posizione ----
  const failure = (code, message) => ({ code, message, PERMISSION_DENIED: 1, POSITION_UNAVAILABLE: 2, TIMEOUT: 3 });
  const stop = (id) => { if (calls.delete(id)) port.postMessage(JSON.stringify({ op: 'leave', id })); };
  const locate = (once, done, failed, { enableHighAccuracy = false, timeout = Infinity, maximumAge = 0 } = {}) => {
    let timer;
    const late = () => {
      if (once) stop(id);
      failed?.(failure(3, 'Tempo scaduto.'));
    };
    const wait = () => { clearTimeout(timer); if (timeout < 2 ** 31) timer = setTimeout(late, timeout); };
    const id = send('locate', { precise: !!enableHighAccuracy, age: Math.min(maximumAge, 1e12) }, (answer) => {
      // Il tempo si conta da quando l'utente ha risposto alla richiesta.
      if (answer.ready) return wait();
      clearTimeout(timer);
      if (once || answer.code) stop(id);
      if (answer.code) failed?.(failure(answer.code, answer.error));
      else done({ coords: answer.coords, timestamp: answer.timestamp });
    });
    return { id, end: () => { clearTimeout(timer); stop(id); } };
  };
  const watches = new Map();
  define(navigator.geolocation, 'getCurrentPosition', (done, failed, options) => { locate(true, done, failed, options ?? {}); });
  define(navigator.geolocation, 'watchPosition', (done, failed, options) => {
    const { id, end } = locate(false, done, failed, options ?? {});
    watches.set(id, end);
    return id;
  });
  define(navigator.geolocation, 'clearWatch', (id) => { watches.get(id)?.(); watches.delete(id); });
})();
