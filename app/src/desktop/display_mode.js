// La pagina gira in un'app, non in una scheda: come in una PWA installata,
// `display-mode` deve valere `standalone`. Alcuni siti mostrano solo così
// comandi come «Nuova finestra».
(() => {
  const real = window.matchMedia.bind(window);
  const always = '(min-width: 0px)';
  const never = '(max-width: 0px)';
  window.matchMedia = (query) =>
    real(String(query).replace(/\(\s*display-mode\s*:\s*([a-z-]+)\s*\)/gi,
      (_, mode) => (mode.toLowerCase() === 'standalone' ? always : never)));
})();
