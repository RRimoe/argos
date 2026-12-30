// Apri, Salva e Scarica per le pagine della piattaforma. La WebView di Android
// non offre i selettori di file della File System Access API: qui hanno la
// stessa forma, e il lavoro lo fa Argos. La pagina riceve solo i file che
// l'utente ha scelto, con un codice casuale al posto dell'indirizzo.
(() => {
  const port = window.argosPort;
  if (!port) return;
  const CHUNK = 1024 * 1024;
  const waiting = new Map();
  let next = 1;

  // Una richiesta: risposta JSON, preceduta dai pezzi del file se si legge.
  const ask = (op, data = {}) => new Promise((resolve, reject) => {
    const id = next++;
    waiting.set(id, { resolve, reject, parts: [] });
    port.postMessage(JSON.stringify({ ...data, op, id }));
  });
  const sendChunk = (writer, bytes) => new Promise((resolve, reject) => {
    const id = next++;
    waiting.set(id, { resolve, reject, parts: [] });
    const frame = new Uint8Array(8 + bytes.byteLength);
    const head = new DataView(frame.buffer);
    head.setUint32(0, id, true);
    head.setUint32(4, writer, true);
    frame.set(new Uint8Array(bytes), 8);
    port.postMessage(frame.buffer);
  });
  port.onmessage = ({ data }) => {
    if (data instanceof ArrayBuffer) {
      waiting.get(new DataView(data).getUint32(0, true))?.parts.push(new Uint8Array(data, 4));
      return;
    }
    const answer = JSON.parse(data);
    const call = waiting.get(answer.id);
    waiting.delete(answer.id);
    if (!call) return;
    if (answer.error) call.reject(new DOMException(answer.message || answer.error, answer.error));
    else call.resolve({ ...answer.ok, parts: call.parts });
  };

  // Manda un blob a pezzi, aspettando ogni volta che Argos l'abbia scritto.
  async function upload(blob) {
    const { writer } = await ask('begin');
    for (let at = 0; at < blob.size; at += CHUNK) {
      await sendChunk(writer, await blob.slice(at, at + CHUNK).arrayBuffer());
    }
    return writer;
  }

  class Writable extends WritableStream {
    #parts;
    #position = 0;
    #token;
    #closed = false;
    constructor(token, start) {
      let self;
      super({
        write: (chunk) => self.#put(chunk),
        close: () => self.#commit(),
        abort: () => { self.#parts = []; },
      });
      self = this;
      this.#token = token;
      this.#parts = start;
    }
    #put(chunk) {
      let data = chunk;
      let at = this.#position;
      if (chunk && typeof chunk === 'object' && typeof chunk.type === 'string' && !(chunk instanceof Blob)) {
        if (chunk.type === 'seek') { this.#position = chunk.position; return; }
        if (chunk.type === 'truncate') {
          const old = this.#parts;
          this.#parts = chunk.size <= old.size ? old.slice(0, chunk.size) : new Blob([old, new Uint8Array(chunk.size - old.size)]);
          this.#position = Math.min(this.#position, chunk.size);
          return;
        }
        data = chunk.data;
        at = chunk.position ?? at;
      }
      const piece = data instanceof Blob ? data : new Blob([data]);
      const old = this.#parts;
      const gap = at > old.size ? [new Uint8Array(at - old.size)] : [];
      this.#parts = new Blob([old.slice(0, at), ...gap, piece, old.slice(at + piece.size)]);
      this.#position = at + piece.size;
    }
    async #commit() {
      await ask('commit', { writer: await upload(this.#parts), token: this.#token });
    }
    async #with(run) {
      if (this.locked) return run();
      const writer = this.getWriter();
      try { return await run(writer); } finally { writer.releaseLock(); }
    }
    write(chunk) { return this.#with((w) => w.write(chunk)); }
    seek(position) { return this.write({ type: 'seek', position }); }
    truncate(size) { return this.write({ type: 'truncate', size }); }
    async close() {
      if (this.#closed) throw new TypeError('Il file è già stato chiuso.');
      this.#closed = true;
      return this.#with((w) => w.close());
    }
  }

  class FileHandle {
    // Proprietà semplici: così la pagina può tenerla in IndexedDB.
    constructor(token, name) { this.argosFile = token; this.name = name; }
    get kind() { return 'file'; }
    async getFile() {
      const { parts, name, type, modified } = await ask('read', { token: this.argosFile });
      return new File(parts, name, { type, lastModified: modified });
    }
    async createWritable({ keepExistingData = false } = {}) {
      return new Writable(this.argosFile, keepExistingData ? await this.getFile() : new Blob());
    }
    async queryPermission() { return (await ask('check', { token: this.argosFile })).state; }
    async requestPermission() { return this.queryPermission(); }
    async isSameEntry(other) { return other?.argosFile === this.argosFile; }
  }

  // IndexedDB restituisce una copia senza metodi: le ridiamo la sua forma.
  const result = Object.getOwnPropertyDescriptor(IDBRequest.prototype, 'result');
  Object.defineProperty(IDBRequest.prototype, 'result', {
    ...result,
    get() {
      const value = result.get.call(this);
      if (value && Object.getPrototypeOf(value) === Object.prototype && typeof value.argosFile === 'string') {
        Object.setPrototypeOf(value, FileHandle.prototype);
      }
      return value;
    },
  });

  const accepted = (types = []) => types.flatMap((t) => Object.entries(t.accept ?? {})
    .flatMap(([mime, ends]) => [mime, ...[ends].flat()]));
  const define = (name, value) => Object.defineProperty(window, name, { value, configurable: true, writable: true });
  define('showOpenFilePicker', async (options = {}) => {
    const { files } = await ask('open', { multiple: !!options.multiple, accept: accepted(options.types) });
    return files.map((f) => new FileHandle(f.token, f.name));
  });
  define('showSaveFilePicker', async (options = {}) => {
    const accept = accepted(options.types);
    let name = options.suggestedName || 'file';
    const end = accept.find((a) => a.startsWith('.'));
    if (end && !/\.[^.]+$/.test(name)) name += end;
    const { token, name: saved } = await ask('save', { name });
    return new FileHandle(token, saved);
  });

  // ---- Download di file creati dalla pagina (blob:) ----
  // Il blob si tiene da parte, perché molti siti ne annullano l'indirizzo
  // subito dopo il clic.
  const blobs = new Map();
  const { createObjectURL, revokeObjectURL } = URL;
  URL.createObjectURL = (object) => {
    const url = createObjectURL.call(URL, object);
    if (object instanceof Blob) blobs.set(url, object);
    return url;
  };
  URL.revokeObjectURL = (url) => {
    revokeObjectURL.call(URL, url);
    setTimeout(() => blobs.delete(url), 60000);
  };
  const deliver = async (blob, name, view) => {
    await ask('download', { writer: await upload(blob), name, type: blob.type, view });
  };
  const report = (e) => { if (e?.name !== 'AbortError') console.error(e); };
  // Vero se questa pagina conosce il file: la chiama Argos quando la WebView
  // incontra da sola un indirizzo blob:.
  Object.defineProperty(window, 'argosBlob', {
    value: (url, view) => {
      const blob = blobs.get(url);
      if (blob) deliver(blob, '', view).catch(report);
      return !!blob;
    },
  });
  const intercept = (a) => {
    if (!a?.hasAttribute?.('download') || !blobs.has(a.href)) return false;
    deliver(blobs.get(a.href), a.download, false).catch(report);
    return true;
  };
  const link = HTMLAnchorElement.prototype;
  const { click } = HTMLElement.prototype;
  link.click = function () { if (this.isConnected || !intercept(this)) click.call(this); };
  // Un link fuori dalla pagina non passa dall'ascoltatore qui sotto.
  const { dispatchEvent } = EventTarget.prototype;
  link.dispatchEvent = function (event) {
    if (event.type === 'click' && !this.isConnected && intercept(this)) return true;
    return dispatchEvent.call(this, event);
  };
  window.addEventListener('click', (event) => {
    const a = event.composedPath().find((n) => n instanceof HTMLAnchorElement);
    if (!event.defaultPrevented && a && blobs.has(a.href) && a.hasAttribute('download')) {
      event.preventDefault();
      intercept(a);
    }
  });

  window.print = () => { ask('print').catch(report); };
})();
