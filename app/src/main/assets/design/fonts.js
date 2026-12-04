// Fonts (Google Fonts: preview, embed, or self-host into a site), Icons (Font Awesome Free as SVG), SVG optimiser (SVGO).

tool('fonts', 'Fonts, icons & SVG', function (m) {
  var cur = load('fonts.tab', 'fonts');
  var host = el('div');
  function head() { return tabs([['fonts', 'Fonts'], ['icons', 'Icons'], ['svg', 'SVG optimiser']], cur, show); }
  function show(id) { cur = id; save('fonts.tab', id); m.replaceChild(head(), m.firstChild); host.innerHTML = ''; FNT[id](host); }
  m.appendChild(head()); m.appendChild(host); FNT[cur](host);
});

var FNT = {}, gfonts = null, faIcons = null;

FNT.fonts = function (h) {
  var q = el('input', { type: 'search', placeholder: 'Search fonts', style: { flex: '1', minWidth: '0' } });
  var cat = el('select', {}, ['All', 'Sans Serif', 'Serif', 'Display', 'Handwriting', 'Monospace'].map(function (c) { return el('option', { value: c }, c); }));
  var sample = el('input', { type: 'text', value: load('fonts.sample', 'In the beginning God created the heaven and the earth.'), style: { width: '100%', boxSizing: 'border-box', marginTop: '8px' } });
  var list = el('div'), detail = el('div');
  h.appendChild(card('Google Fonts', [el('div', { className: 'row' }, [q, cat]), sample]));
  h.appendChild(detail); h.appendChild(list);
  var timer = 0; q.oninput = cat.onchange = function () { clearTimeout(timer); timer = setTimeout(render, 200); };
  sample.oninput = function () { save('fonts.sample', sample.value); clearTimeout(timer); timer = setTimeout(render, 400); };
  function loadCss(family, weights, text) {
    var href = 'https://fonts.googleapis.com/css2?family=' + encodeURIComponent(family).replace(/%20/g, '+') + (weights ? ':wght@' + weights : '') + '&display=swap' + (text ? '&text=' + encodeURIComponent(text) : '');
    if (!document.querySelector('link[href="' + href + '"]')) document.head.appendChild(el('link', { rel: 'stylesheet', href: href }));
  }
  function render() {
    if (!gfonts) return;
    var term = q.value.trim().toLowerCase(), c = cat.value.toUpperCase().replace(' ', '_');
    var shown = gfonts.filter(function (f) { return (!term || f.family.toLowerCase().indexOf(term) >= 0) && (c === 'ALL' || (f.category || '').toUpperCase().replace(' ', '_') === c); }).slice(0, 40);
    list.innerHTML = '';
    shown.forEach(function (f) {
      loadCss(f.family, '', sample.value + f.family);
      var styles = Object.keys(f.fonts || {}).length;
      list.appendChild(el('div', { className: 'card', style: { cursor: 'pointer' }, onclick: function () { pickFont(f); } }, [
        el('div', { className: 'row', style: { justifyContent: 'space-between' } }, [el('b', {}, f.family), el('span', { className: 'muted' }, (f.category || '').toLowerCase() + ' · ' + styles + ' style' + (styles === 1 ? '' : 's'))]),
        el('div', { style: { fontFamily: '"' + f.family + '", system-ui', fontSize: '24px', lineHeight: '1.3', marginTop: '6px', overflowWrap: 'anywhere' } }, sample.value)]));
    });
    if (!shown.length) list.appendChild(el('div', { className: 'muted' }, 'No fonts match.'));
  }
  function pickFont(f) {
    var weights = Object.keys(f.fonts || { '400': 1 }).filter(function (k) { return /^\d+$/.test(k); }).sort(function (a, b) { return a - b; });
    var chosen = weights.indexOf('400') >= 0 ? ['400'] : [weights[0]]; if (weights.indexOf('700') >= 0) chosen.push('700');
    loadCss(f.family, weights.join(';'));
    var code = codeBox(function () { return snip(); });
    function snip() {
      var w = chosen.slice().sort(function (a, b) { return a - b; }).join(';');
      return '<link rel="preconnect" href="https://fonts.googleapis.com">\n<link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>\n<link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=' +
        f.family.replace(/ /g, '+') + ':wght@' + w + '&display=swap">\n\n/* CSS */\nfont-family: "' + f.family + '", ' + fallback(f.category) + ';';
    }
    function fallback(c) { c = (c || '').toLowerCase(); return c.indexOf('serif') === 0 ? 'serif' : c.indexOf('mono') >= 0 ? 'monospace' : c.indexOf('hand') >= 0 ? 'cursive' : 'sans-serif'; }
    var wbox = el('div', { className: 'row', style: { flexWrap: 'wrap' } }, weights.map(function (w) {
      return el('label', { className: 'row muted', style: { marginRight: '10px' } }, [el('input', { type: 'checkbox', checked: chosen.indexOf(w) >= 0, onchange: function (e) {
        chosen = chosen.filter(function (x) { return x !== w; }); if (e.target.checked) chosen.push(w); if (!chosen.length) chosen = [w]; code.set(snip()); } }), ' ' + w]);
    }));
    detail.innerHTML = '';
    detail.appendChild(card(f.family, [el('div', {}, weights.map(function (w) { return el('div', { style: { fontFamily: '"' + f.family + '"', fontWeight: w, fontSize: '22px', margin: '4px 0' } }, w + '  ' + sample.value); })),
      el('div', { className: 'muted', style: { margin: '8px 0 4px' } }, 'Weights to use:'), wbox,
      el('div', { className: 'muted', style: { margin: '10px 0 4px' } }, 'Use from Google (paste in <head>):'), code,
      el('div', { className: 'row', style: { marginTop: '8px' } }, [el('button', { onclick: function () { selfHost(f, chosen); } }, 'Put the font files in a site'),
        el('button', { onclick: function () { detail.innerHTML = ''; } }, 'Close')])]));
    code.set(snip()); detail.scrollIntoView({ behavior: 'smooth' });
  }
  /** Download the font files and a stylesheet into a site, so pages don't need Google. */
  function selfHost(f, chosen) {
    var slug = f.family.toLowerCase().replace(/[^a-z0-9]+/g, '-');
    var url = 'https://fonts.googleapis.com/css2?family=' + f.family.replace(/ /g, '+') + ':wght@' + chosen.slice().sort(function (a, b) { return a - b; }).join(';') + '&display=swap';
    call('fetchUrl', [url, 'GET'], function (r) {
      var css = r.body, urls = [], n = 0;
      css = css.replace(/url\((https:\/\/fonts\.gstatic\.com\/[^)]+)\)/g, function (_, u) { var name = slug + '-' + (++n) + '.' + (u.split('.').pop() || 'woff2'); urls.push([u, name]); return 'url(' + slug + '/' + name + ')'; });
      if (!urls.length) { alert('Google didn\'t send any font files.'); return; }
      Promise.all(urls.map(function (p) { return callP('fetchBytes', [p[0]]).then(function (b) { return { name: slug + '/' + p[1], bytes: dataUrlBytes('x,' + b.base64) }; }); })).then(function (files) {
        files.push({ name: slug + '.css', bytes: utf8('/* ' + f.family + ' from Google Fonts (see its licence on fonts.google.com) */\n' + css) });
        saveToSiteAsk(files, 'fonts');
        Fm.toastMsg('Then link it: <link rel="stylesheet" href="/fonts/' + slug + '.css">');
      }).catch(function (e) { alert(String(e)); });
    });
  }
  if (gfonts) render();
  else { list.innerHTML = '<div class="muted">Loading the Google Fonts list…</div>';
    call('fetchUrl', ['https://fonts.google.com/metadata/fonts', 'GET'], function (r) {
      try { var j = JSON.parse(r.body.replace(/^\)\]\}'\s*/, '')); gfonts = (j.familyMetadataList || []).sort(function (a, b) { return (a.popularity || 1e9) - (b.popularity || 1e9); }); render(); }
      catch (e) { list.innerHTML = '<div class="bad">Couldn\'t load the font list. Check the internet connection.</div>'; }
    });
  }
};

FNT.icons = function (h) {
  var q = el('input', { type: 'search', placeholder: 'Search icons (e.g. cross, church, book, heart)', style: { flex: '1', minWidth: '0' } });
  var style = el('select', {}, [['solid', 'Solid'], ['regular', 'Outline'], ['brands', 'Brands']].map(function (s) { return el('option', { value: s[0] }, s[1]); }));
  var grid = el('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(64px, 1fr))', gap: '6px' } }), detail = el('div');
  h.appendChild(card('Font Awesome Free icons', [el('div', { className: 'row' }, [q, style]), el('div', { className: 'muted', style: { marginTop: '6px' } }, 'About 2,800 free icons as SVG. Tap one to copy or save it.')]));
  h.appendChild(detail); h.appendChild(grid);
  var timer = 0; q.oninput = style.onchange = function () { clearTimeout(timer); timer = setTimeout(render, 150); };
  function svg(st, name, size, color) { var i = faIcons[st][name]; return '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ' + i[0] + ' ' + i[1] + '"' + (size ? ' width="' + size + '" height="' + size + '"' : '') + '><path fill="' + (color || 'currentColor') + '" d="' + i[2] + '"/></svg>'; }
  function render() {
    var st = style.value, term = q.value.trim().toLowerCase(), set = faIcons[st];
    var names = Object.keys(set).filter(function (n) { return !term || n.indexOf(term) >= 0 || (faIcons.terms[n] || '').indexOf(term) >= 0; });
    names.sort(function (a, b) { return (a.indexOf(term) === 0 ? 0 : 1) - (b.indexOf(term) === 0 ? 0 : 1) || a.localeCompare(b); });
    grid.innerHTML = '';
    names.slice(0, 240).forEach(function (n) {
      var b = el('button', { title: n, style: { display: 'flex', flexDirection: 'column', alignItems: 'center', gap: '4px', padding: '10px 2px 6px', height: 'auto' }, onclick: function () { pick(st, n); } });
      b.innerHTML = '<span style="width:24px;height:24px;display:block;color:var(--text)">' + svg(st, n, 24) + '</span><span style="font-size:9.5px;color:var(--muted);max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap">' + n + '</span>';
      grid.appendChild(b);
    });
    if (names.length > 240) grid.appendChild(el('div', { className: 'muted', style: { gridColumn: '1/-1' } }, (names.length - 240) + ' more: search to narrow down.'));
    if (!names.length) grid.appendChild(el('div', { className: 'muted', style: { gridColumn: '1/-1' } }, 'No icons match.'));
  }
  function pick(st, n) {
    var color = load('icons.color', '#3daee9'), size = load('icons.size', 48);
    var pv = el('div', { className: 'preview', style: { minHeight: '120px' } });
    var code = codeBox(function () { return svg(st, n, size, color); });
    function upd() { save('icons.color', color); save('icons.size', size); pv.innerHTML = svg(st, n, size, color); code.set(svg(st, n, size, color)); }
    var c = el('input', { type: 'color', className: 'swatch', value: color, oninput: function () { color = c.value; upd(); } });
    var sz = range('Size', 12, 256, size, 4, ' px', function (v) { size = v; upd(); });
    detail.innerHTML = '';
    detail.appendChild(card(n + ' · ' + st, [pv, el('div', { className: 'ctl' }, [el('span', {}, 'Colour'), c, el('span')]), sz.row, code,
      el('div', { className: 'row', style: { marginTop: '8px' } }, [
        el('button', { onclick: function () { Fm.copyText('<i class="fa-' + st + ' fa-' + n + '"></i>', false); Fm.toastMsg('Copied the Font Awesome tag'); } }, 'Copy <i> tag'),
        el('button', { onclick: function () { Fm.copyText('url("data:image/svg+xml,' + encodeURIComponent(svg(st, n, 0, color)) + '")', false); Fm.toastMsg('Copied as a CSS url()'); } }, 'Copy for CSS'),
        el('button', { onclick: function () { detail.innerHTML = ''; } }, 'Close')]),
      saveFileMenu(n + '.svg', utf8(svg(st, n, 0, color)), 'images/icons')]));
    upd(); detail.scrollIntoView({ behavior: 'smooth' });
  }
  if (faIcons) render();
  else { grid.innerHTML = '<div class="muted">Loading icons…</div>';
    fetch('lib/fa-icons.txt').then(function (r) { return r.json(); }).then(function (j) { faIcons = j; render(); }).catch(function (e) { grid.innerHTML = '<div class="bad">' + e + '</div>'; }); }
};

FNT.svg = function (h) {
  var ta = el('textarea', { placeholder: 'Paste SVG code, or choose a file', value: load('svg.src', ''), style: { minHeight: '140px' }, spellcheck: false });
  var out = el('div');
  var opts = { multipass: true, precision: load('svg.prec', 3) };
  var prec = range('Precision', 0, 6, opts.precision, 1, ' digits', function (v) { opts.precision = v; save('svg.prec', v); });
  h.appendChild(card('SVG', [ta, el('div', { className: 'row', style: { marginTop: '8px' } }, [
    el('button', { onclick: function () { call('pickImages', [false], function (a) { a = typeof a === 'string' ? JSON.parse(a) : a; var t = new TextDecoder().decode(dataUrlBytes(a[0].data)); ta.value = t; save('svg.src', t.length < 200000 ? t : ''); }); } }, 'Choose a file'),
    el('button', { onclick: run }, 'Optimise')]), prec.row,
    el('div', { className: 'muted' }, 'Removes editor leftovers, comments, hidden parts and extra digits. Lower precision makes files smaller; check the preview still looks right.')]));
  h.appendChild(out);
  ta.oninput = function () { save('svg.src', ta.value.length < 200000 ? ta.value : ''); };
  function run() {
    var src = ta.value.trim(); if (!src) return;
    out.innerHTML = '<div class="muted">Optimising…</div>';
    import('./lib/svgo.browser.js').then(function (svgo) {
      var r = svgo.optimize(src, { multipass: true, floatPrecision: opts.precision, plugins: ['preset-default'] });
      var a = utf8(src).length, b = utf8(r.data).length;
      var code = codeBox(function () { return r.data; }); code.set(r.data.length > 100000 ? r.data.slice(0, 100000) + '…' : r.data);
      function pv(s) { return el('div', { className: 'preview', style: { minHeight: '120px', padding: '10px' } }, [el('img', { src: 'data:image/svg+xml,' + encodeURIComponent(s), style: { maxWidth: '100%', maxHeight: '160px' } })]); }
      out.innerHTML = '';
      out.appendChild(card(kb(a) + ' → ' + kb(b) + ' (' + Math.round((1 - b / a) * 100) + '% smaller)', [el('div', { className: 'grid2' }, [
        el('div', {}, [el('div', { className: 'muted' }, 'Before'), pv(src)]), el('div', {}, [el('div', { className: 'muted' }, 'After'), pv(r.data)])]),
        code, el('div', { className: 'row', style: { marginTop: '8px' } }, [el('button', { onclick: function () { ta.value = r.data; } }, 'Use as the SVG above')]),
        saveFileMenu('optimised.svg', utf8(r.data), 'images')]));
    }).catch(function (e) { out.innerHTML = ''; out.appendChild(el('div', { className: 'bad' }, 'Couldn\'t optimise: ' + (e.message || e))); });
  }
};
