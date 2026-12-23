// Apply the app's theme (Breeze Dark / Breeze Light) before the page draws.
(function () { try { document.documentElement.dataset.theme = Fm.theme(); } catch (e) {} })();

// Qeholia skins (leather and parchment) for every firmament:// page. The page gets
// html[data-skin] and the palette's variables; the page's own styles still do the layout.
(function () {
  function rgb(h) { h = h.replace('#', ''); return [0, 2, 4].map(function (i) { return parseInt(h.substr(i, 2), 16); }); }
  // Mix colour a (fraction t) into colour b: the tinted tones for the Custom theme.
  function mix(a, b, t) {
    var A = rgb(a), B = rgb(b);
    return '#' + A.map(function (v, i) { return Math.round(v * t + B[i] * (1 - t)).toString(16).padStart(2, '0'); }).join('');
  }
  function fromRoles(r) {
    var L = rgb(r.window), dark = (0.2126 * L[0] + 0.7152 * L[1] + 0.0722 * L[2]) / 255 < 0.5;
    var posBg = mix(r.positive, r.window, 0.2), negBg = mix(r.negative, r.window, 0.2);
    return {
      bg: r.window, panel: r.view, panel2: r.alt, line: r.border, border: r.border, btn: r.button, input: r.view,
      text: r.text, muted: r.muted, accent: r.accent, 'on-accent': r.accentText,
      positive: r.positive, neutral: r.neutral, negative: r.negative,
      'pos-bg': posBg, 'neg-bg': negBg, 'warn-bg': mix(r.neutral, r.window, 0.2), 'info-bg': mix(r.accent, r.window, 0.2),
      selected: r.selected, 'ok-bg': posBg, 'ok-text': r.text, 'bad-bg': negBg, 'bad-text': r.text,
      ghost: mix(r.muted, r.window, 0.5), overlay: dark ? 'rgba(0, 0, 0, .55)' : 'rgba(0, 0, 0, .35)',
      scheme: dark ? 'dark' : 'light'
    };
  }
  var P = {
    'qeholia-dark': {
      bg: '#1a1411', panel: '#241b15', panel2: '#2e231b', line: '#2e231b', border: '#5a4632', btn: '#33281f',
      input: '#1a1411', text: '#efe3c9', muted: '#b09c7e', accent: '#c47536', 'on-accent': '#1a1411',
      positive: '#7fa35a', neutral: '#d59b4a', negative: '#c4574a',
      'pos-bg': '#2a3320', 'neg-bg': '#3a1f1a', 'warn-bg': '#3a2813', 'info-bg': '#2a2f2c', selected: '#5a3a20',
      'ok-bg': '#2a3320', 'ok-text': '#cfe0b4', 'bad-bg': '#3a1f1a', 'bad-text': '#f0c2b8',
      ghost: '#6e5a44', overlay: 'rgba(0, 0, 0, .55)', scheme: 'dark'
    },
    'qeholia-light': {
      bg: '#e9dcc0', panel: '#f6eedc', panel2: '#dccba6', line: '#dccba6', border: '#b08f62', btn: '#f1e6cc',
      input: '#f6eedc', text: '#3a2a1a', muted: '#7a6248', accent: '#a86126', 'on-accent': '#faf3e0',
      positive: '#56743a', neutral: '#b7762a', negative: '#a4402f',
      'pos-bg': '#dbe6c8', 'neg-bg': '#efd5cc', 'warn-bg': '#f3e2c2', 'info-bg': '#e4dcc6', selected: '#e6c996',
      'ok-bg': '#dbe6c8', 'ok-text': '#2f4a22', 'bad-bg': '#efd5cc', 'bad-text': '#6e2418',
      ghost: '#b59c78', overlay: 'rgba(0, 0, 0, .35)', scheme: 'light'
    }
  };
  var skin = '';
  try { skin = Fm.skin() || ''; } catch (e) {}
  var p = P[skin];
  if (skin === 'custom' || skin === 'crt') {
    // The user's own palette (one colour per role): tinted tones are mixed from these.
    try { p = fromRoles(JSON.parse(Fm.palette())); } catch (e) { p = null; }
  }
  if (!p) return;
  var decl = '';
  Object.keys(p).forEach(function (k) { if (k !== 'scheme') decl += '--' + k + ': ' + p[k] + '; '; });
  var css = 'html[data-skin="' + skin + '"] { ' + decl + 'color-scheme: ' + p.scheme + '; }';
  var el = document.createElement('style');
  el.textContent = css;
  (document.head || document.documentElement).appendChild(el);
  document.documentElement.dataset.skin = skin;
})();

// The accent colour the user picked for Firmament's own pages (empty = the theme's blue).
(function () {
  function apply(c) { if (c) document.documentElement.style.setProperty('--accent', c); else document.documentElement.style.removeProperty('--accent'); }
  try { apply(localStorage.getItem('fmAccent') || ''); } catch (e) {}
  window.fmAccent = function (c) { try { if (c) localStorage.setItem('fmAccent', c); else localStorage.removeItem('fmAccent'); } catch (e) {} apply(c || ''); };
})();
