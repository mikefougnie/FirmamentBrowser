// Images & favicons: shrink / convert images for the web; make a full favicon set.

tool('images', 'Images & favicons', function (m) {
  var cur = load('img.tab', 'optimise');
  var host = el('div');
  function head() { return tabs([['optimise', 'Optimise images'], ['favicon', 'Favicon maker']], cur, show); }
  function show(id) { cur = id; save('img.tab', id); m.replaceChild(head(), m.firstChild); host.innerHTML = ''; IMG[id](host); }
  m.appendChild(head()); m.appendChild(host); IMG[cur](host);
});

var IMG = {};

function loadImage(src) { return new Promise(function (ok, bad) { var i = new Image(); i.onload = function () { ok(i); }; i.onerror = function () { bad('Couldn\'t read that image'); }; i.src = src; }); }

// ---- optimise: resize, convert, compress ----
IMG.optimise = function (h) {
  var st = load('img.opt', { format: 'image/webp', quality: 0.8, maxW: 1600 });
  var items = [];
  var list = el('div');
  var fmt = select('Format', ['image/webp', 'image/jpeg', 'image/png'], st.format, function (v) { st.format = v; save('img.opt', st); run(); });
  var q = range('Quality', 0.3, 1, st.quality, 0.05, '', function (v) { st.quality = v; save('img.opt', st); runSoon(); });
  var w = range('Max width', 200, 4000, st.maxW, 50, ' px', function (v) { st.maxW = v; save('img.opt', st); runSoon(); });
  var timer = 0; function runSoon() { clearTimeout(timer); timer = setTimeout(run, 250); }
  var total = el('div', { className: 'muted', style: { margin: '6px 2px' } });
  var allBtns = el('div', { className: 'row', style: { display: 'none' } }, [
    el('button', { onclick: function () { saveToSiteAsk(items.filter(function (i) { return i.out; }).map(function (i) { return { name: i.outName, bytes: i.out }; }), 'images'); } }, 'Save all to a site'),
    el('button', { onclick: function () {
      var z = makeZip(items.filter(function (i) { return i.out; }).map(function (i) { return { name: i.outName, bytes: i.out }; }));
      call('saveBytes', ['images.zip', b64(z)], function (r) { Fm.toastMsg(r); });
    } }, 'Save all as a zip')]);
  h.appendChild(card('Pick images', [
    el('div', { className: 'muted', style: { marginBottom: '8px' } }, 'Make images smaller for the web: resize, change format, and compress. Nothing is uploaded; it all happens on your phone.'),
    el('button', { onclick: function () {
      call('pickImages', [true], function (arr) {
        (typeof arr === 'string' ? JSON.parse(arr) : arr).forEach(function (f) { items.push({ name: f.name, type: f.type, size: f.size, data: f.data }); });
        run();
      });
    } }, '+ Choose images')]));
  h.appendChild(card('Settings', [fmt.row, q.row, w.row]));
  h.appendChild(total); h.appendChild(allBtns); h.appendChild(list);

  function ext(t) { return t === 'image/webp' ? 'webp' : t === 'image/jpeg' ? 'jpg' : 'png'; }
  function run() {
    if (!items.length) return;
    var jobs = items.map(function (it) {
      return loadImage(it.data).then(function (img) {
        var sc = Math.min(1, st.maxW / img.naturalWidth), cw = Math.round(img.naturalWidth * sc), ch = Math.round(img.naturalHeight * sc);
        var c = document.createElement('canvas'); c.width = cw; c.height = ch;
        var x = c.getContext('2d');
        if (st.format === 'image/jpeg') { x.fillStyle = '#fff'; x.fillRect(0, 0, cw, ch); }
        x.imageSmoothingQuality = 'high'; x.drawImage(img, 0, 0, cw, ch);
        it.w = img.naturalWidth; it.h = img.naturalHeight; it.cw = cw; it.ch = ch;
        return canvasBytes(c, st.format, st.quality).then(function (b) { it.out = b; it.outName = it.name.replace(/\.[^.]+$/, '') + '.' + ext(st.format); it.preview = c.toDataURL('image/jpeg', 0.6); });
      }).catch(function (e) { it.error = String(e); });
    });
    Promise.all(jobs).then(draw);
  }
  function draw() {
    list.innerHTML = '';
    var before = 0, after = 0;
    items.forEach(function (it, i) {
      if (it.out) { before += it.size; after += it.out.length; }
      var saved = it.out ? Math.round((1 - it.out.length / it.size) * 100) : 0;
      list.appendChild(card(it.name, [
        it.error ? el('div', { className: 'bad' }, it.error) : el('div', { className: 'row', style: { alignItems: 'flex-start' } }, [
          el('img', { src: it.preview, style: { width: '88px', height: '66px', objectFit: 'cover', borderRadius: '6px', border: '1px solid var(--line)' } }),
          el('div', { style: { flex: '1', fontSize: '13px' } }, [
            el('div', {}, it.w + ' × ' + it.h + (it.cw !== it.w ? '  →  ' + it.cw + ' × ' + it.ch : '')),
            el('div', {}, [kb(it.size) + '  →  ', el('b', { className: saved > 0 ? 'ok' : 'warn' }, kb(it.out.length)), saved > 0 ? '  (' + saved + '% smaller)' : '  (bigger: try another format)']),
            el('div', { className: 'muted' }, it.outName)])]),
        it.out ? saveFileMenu(it.outName, it.out, 'images') : null,
        el('button', { style: { marginTop: '6px' }, onclick: function () { items.splice(i, 1); draw(); } }, 'Remove')]));
    });
    total.textContent = items.length ? items.length + ' image' + (items.length > 1 ? 's' : '') + ': ' + kb(before) + ' → ' + kb(after) + (before ? ' (' + Math.round((1 - after / before) * 100) + '% smaller)' : '') : '';
    allBtns.style.display = items.length > 1 ? '' : 'none';
  }
};

// ---- favicon maker ----
IMG.favicon = function (h) {
  var st = load('img.fav', { mode: 'text', text: 'F', bg: '#3daee9', fg: '#ffffff', radius: 22, font: 'system-ui', bold: true, pad: 8, name: 'My Site', theme: '#3daee9' });
  var srcImg = null;
  var pv = el('div', { className: 'row', style: { alignItems: 'flex-end', gap: '14px', margin: '6px 0 10px', flexWrap: 'wrap' } });
  var tab = el('div', { style: { display: 'flex', alignItems: 'center', gap: '8px', background: 'var(--panel2)', border: '1px solid var(--border)', borderRadius: '10px 10px 0 0', padding: '8px 12px', width: 'fit-content', fontSize: '13px' } });
  var code = codeBox(function () { return snippet(); });
  function draw(size) {
    var c = document.createElement('canvas'); c.width = c.height = size; var x = c.getContext('2d');
    var r = st.radius / 100 * size / 2 * 2;
    x.beginPath(); if (x.roundRect) x.roundRect(0, 0, size, size, Math.min(r, size / 2)); else x.rect(0, 0, size, size);
    x.fillStyle = st.bg; x.fill(); x.save(); x.clip();
    var p = st.pad / 100 * size;
    if (st.mode === 'image' && srcImg) {
      var s = Math.min((size - 2 * p) / srcImg.naturalWidth, (size - 2 * p) / srcImg.naturalHeight);
      var w = srcImg.naturalWidth * s, hh = srcImg.naturalHeight * s;
      x.imageSmoothingQuality = 'high'; x.drawImage(srcImg, (size - w) / 2, (size - hh) / 2, w, hh);
    } else {
      x.fillStyle = st.fg; x.textAlign = 'center'; x.textBaseline = 'middle';
      var fs = size - 2 * p; x.font = (st.bold ? 'bold ' : '') + fs + 'px ' + st.font;
      var mw = x.measureText(st.text).width; if (mw > size - 2 * p) { fs = fs * (size - 2 * p) / mw; x.font = (st.bold ? 'bold ' : '') + fs + 'px ' + st.font; }
      x.fillText(st.text, size / 2, size / 2 + fs * 0.04);
    }
    x.restore(); return c;
  }
  function upd() {
    save('img.fav', st);
    pv.innerHTML = '';
    [16, 32, 48, 180].forEach(function (s) {
      var c = draw(s); c.style.width = c.style.height = Math.max(s, 32) + 'px'; c.style.imageRendering = s < 32 ? 'pixelated' : 'auto';
      pv.appendChild(el('div', { style: { textAlign: 'center', fontSize: '11px', color: 'var(--muted)' } }, [c, el('div', {}, s + ' px')]));
    });
    tab.innerHTML = ''; var t16 = draw(32); t16.style.width = t16.style.height = '16px'; tab.appendChild(t16); tab.appendChild(document.createTextNode(st.name || 'My Site'));
    code.set(snippet());
  }
  function manifest() {
    return JSON.stringify({ name: st.name, short_name: st.name, icons: [{ src: '/android-chrome-192x192.png', sizes: '192x192', type: 'image/png' }, { src: '/android-chrome-512x512.png', sizes: '512x512', type: 'image/png' }],
      theme_color: st.theme, background_color: st.bg, display: 'standalone' }, null, 2);
  }
  function snippet() {
    return '<link rel="icon" href="/favicon.ico" sizes="48x48">\n<link rel="icon" type="image/png" sizes="32x32" href="/favicon-32x32.png">\n<link rel="icon" type="image/png" sizes="16x16" href="/favicon-16x16.png">\n<link rel="apple-touch-icon" sizes="180x180" href="/apple-touch-icon.png">\n<link rel="manifest" href="/site.webmanifest">\n<meta name="theme-color" content="' + st.theme + '">';
  }
  function build() {
    var want = [16, 32, 48, 180, 192, 512];
    return Promise.all(want.map(function (s) { return canvasBytes(draw(s), 'image/png'); })).then(function (b) {
      return [
        { name: 'favicon.ico', bytes: makeIco([{ size: 16, bytes: b[0] }, { size: 32, bytes: b[1] }, { size: 48, bytes: b[2] }]) },
        { name: 'favicon-16x16.png', bytes: b[0] }, { name: 'favicon-32x32.png', bytes: b[1] },
        { name: 'apple-touch-icon.png', bytes: b[3] }, { name: 'android-chrome-192x192.png', bytes: b[4] }, { name: 'android-chrome-512x512.png', bytes: b[5] },
        { name: 'site.webmanifest', bytes: utf8(manifest()) }, { name: 'favicon-tags.html', bytes: utf8(snippet() + '\n') }];
    });
  }
  var mode = tabs([['text', 'Letter or emoji'], ['image', 'From an image']], st.mode, function (v) { st.mode = v; IMG.favicon((h.innerHTML = '', h)); });
  var txt = el('input', { type: 'text', value: st.text, maxLength: 3, oninput: function () { st.text = txt.value; upd(); } });
  var bg = el('input', { type: 'color', className: 'swatch', value: st.bg, oninput: function () { st.bg = bg.value; upd(); } });
  var fg = el('input', { type: 'color', className: 'swatch', value: st.fg, oninput: function () { st.fg = fg.value; upd(); } });
  var font = select('Font', ['system-ui', 'Georgia, serif', 'monospace', 'cursive'], st.font, function (v) { st.font = v; upd(); });
  var bold = el('label', { className: 'row muted' }, [el('input', { type: 'checkbox', checked: st.bold, onchange: function (e) { st.bold = e.target.checked; upd(); } }), ' Bold']);
  var rad = range('Corners', 0, 100, st.radius, 1, '%', function (v) { st.radius = v; upd(); });
  var pad = range('Padding', 0, 30, st.pad, 1, '%', function (v) { st.pad = v; upd(); });
  var name = el('input', { type: 'text', value: st.name, oninput: function () { st.name = name.value; upd(); } });
  var theme = el('input', { type: 'color', className: 'swatch', value: st.theme, oninput: function () { st.theme = theme.value; upd(); } });
  h.appendChild(mode);
  h.appendChild(card('Preview', [pv, tab]));
  var src = st.mode === 'image'
    ? [el('button', { onclick: function () { call('pickImages', [false], function (arr) { arr = typeof arr === 'string' ? JSON.parse(arr) : arr; loadImage(arr[0].data).then(function (i) { srcImg = i; upd(); }); }); } }, 'Choose image'),
       el('div', { className: 'muted', style: { margin: '6px 0' } }, 'Square images with a plain background work best. The background colour fills any gap.')]
    : [el('div', { className: 'ctl' }, [el('span', {}, 'Text'), txt, el('span')]), font.row, bold];
  h.appendChild(card('Icon', src.concat([el('div', { className: 'ctl' }, [el('span', {}, 'Background'), bg, el('span')]),
    st.mode === 'text' ? el('div', { className: 'ctl' }, [el('span', {}, 'Text colour'), fg, el('span')]) : null, rad.row, pad.row])));
  h.appendChild(card('Site', [el('div', { className: 'ctl' }, [el('span', {}, 'Name'), name, el('span')]), el('div', { className: 'ctl' }, [el('span', {}, 'Theme colour'), theme, el('span')])]));
  h.appendChild(card('Get the files', [
    el('div', { className: 'muted', style: { marginBottom: '8px' } }, 'favicon.ico, PNGs for browsers, Apple and Android, a web app manifest, and the tags to paste in your <head>.'),
    el('div', { className: 'row' }, [
      el('button', { onclick: function () { build().then(function (f) { saveToSiteAsk(f, ''); }); } }, 'Save into a site'),
      el('button', { onclick: function () { build().then(function (f) { call('saveBytes', ['favicons.zip', b64(makeZip(f))], function (r) { Fm.toastMsg(r); }); }); } }, 'Save as a zip')]),
    el('div', { className: 'muted', style: { margin: '10px 0 4px' } }, 'Paste in <head>:'), code]));
  upd();
};
