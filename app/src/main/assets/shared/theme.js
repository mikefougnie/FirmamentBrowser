// Apply the app's theme (Breeze Dark / Breeze Light) before the page draws.
(function () { try { document.documentElement.dataset.theme = Fm.theme(); } catch (e) {} })();

// The accent colour the user picked for Firmament's own pages (empty = the theme's blue).
(function () {
  function apply(c) { if (c) document.documentElement.style.setProperty('--accent', c); else document.documentElement.style.removeProperty('--accent'); }
  try { apply(localStorage.getItem('fmAccent') || ''); } catch (e) {}
  window.fmAccent = function (c) { try { if (c) localStorage.setItem('fmAccent', c); else localStorage.removeItem('fmAccent'); } catch (e) {} apply(c || ''); };
})();
