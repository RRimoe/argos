// Dettatura (Web Speech API) per le pagine della piattaforma: la WebView di
// Android non la offre. Ascolta il servizio vocale del telefono, attraverso
// Argos; la pagina riceve solo il testo.
(() => {
  const port = window.argosVoice;
  if (!port) return;
  const active = new Map();
  let next = 1;

  class SpeechRecognition extends EventTarget {
    lang = '';
    continuous = false;
    interimResults = false;
    maxAlternatives = 1;
    #id = 0;
    #results = [];

    #emit(type, data = {}) {
      const event = Object.assign(new Event(type), data);
      if (typeof this[`on${type}`] === 'function') {
        try { this[`on${type}`](event); } catch (e) { console.error(e); }
      }
      this.dispatchEvent(event);
    }
    #result(text, isFinal) {
      const list = this.#results;
      // Un testo provvisorio viene sostituito da quello che lo corregge.
      const at = list.length && !list[list.length - 1].isFinal ? list.length - 1 : list.length;
      const result = [{ transcript: text, confidence: isFinal ? 1 : 0 }];
      result.isFinal = isFinal;
      result.item = (i) => result[i];
      this.#results = [...list.slice(0, at), result];
      const results = [...this.#results];
      results.item = (i) => results[i];
      this.#emit('result', { resultIndex: at, results });
    }
    start() {
      if (this.#id) throw new DOMException('La dettatura è già attiva.', 'InvalidStateError');
      const id = this.#id = next++;
      this.#results = [];
      active.set(id, ({ event, text, final: isFinal, error }) => {
        if (event === 'start') { this.#emit('start'); this.#emit('audiostart'); }
        if (event === 'result') this.#result(text, isFinal);
        if (event !== 'end') return;
        active.delete(id);
        this.#id = 0;
        if (error) this.#emit('error', { error, message: '' });
        this.#emit('end');
      });
      port.postMessage(JSON.stringify({
        op: 'start', id, continuous: !!this.continuous, interim: !!this.interimResults,
        lang: this.lang || document.documentElement.lang || navigator.language,
      }));
    }
    stop() { if (this.#id) port.postMessage(JSON.stringify({ op: 'stop', id: this.#id })); }
    abort() { if (this.#id) port.postMessage(JSON.stringify({ op: 'abort', id: this.#id })); }
  }
  for (const type of ['start', 'audiostart', 'result', 'error', 'end']) SpeechRecognition.prototype[`on${type}`] = null;

  port.onmessage = ({ data }) => {
    const message = JSON.parse(data);
    active.get(message.id)?.(message);
  };
  for (const name of ['SpeechRecognition', 'webkitSpeechRecognition']) {
    Object.defineProperty(window, name, { value: SpeechRecognition, configurable: true, writable: true });
  }
})();
