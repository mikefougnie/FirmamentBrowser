// Page audit (axe-core accessibility + speed) and Measure (ruler & colour picker on a page screenshot).

tool('audit', 'Page audit', function (m) {
  var r = null; try { var s = Fm.auditResult(); r = s ? JSON.parse(s) : null; } catch (e) {}
  m.appendChild(card('Audit a page', [el('div', { className: 'muted', style: { marginBottom: '8px' } },
    'Checks the page open in the browser for accessibility problems (with axe-core, the standard WCAG checker) and for speed. Open the page you want to check, then use F › Developer › Inspect › Audit this page.'),
    el('button', { onclick: function () { Fm.auditAgain(); } }, r ? 'Audit the browser\'s page again' : 'Audit the browser\'s page')]));
  if (!r) return;
  if (r.error) { m.appendChild(card('The audit didn\'t finish', [el('div', { className: 'bad' }, r.error)])); return; }
  var p = r.perf || {}, v = r.violations || [];
  var weight = { critical: 4, serious: 3, moderate: 2, minor: 1 };
  var score = Math.max(0, 100 - v.reduce(function (s, x) { return s + (weight[x.impact] || 1) * Math.min(x.count, 5); }, 0) * 2);
  m.appendChild(card(r.title || r.url, [el('div', { className: 'muted', style: { overflowWrap: 'anywhere' } }, r.url),
    el('div', { className: 'grid2', style: { marginTop: '10px' } }, [
      stat('Accessibility', score + ' / 100', score >= 90 ? 'ok' : score >= 60 ? 'warn' : 'bad'),
      stat('Problems', v.length ? v.reduce(function (s, x) { return s + x.count; }, 0) + ' in ' + v.length + ' rule' + (v.length === 1 ? '' : 's') : 'None found', v.length ? 'warn' : 'ok'),
      stat('Loaded in', p.load ? (p.load / 1000).toFixed(1) + ' s' : '–', p.load && p.load < 2500 ? 'ok' : p.load < 5000 ? 'warn' : 'bad'),
      stat('Page weight', kb(p.bytes || 0) + ' · ' + (p.requests || 0) + ' files', p.bytes < 1.5e6 ? 'ok' : p.bytes < 4e6 ? 'warn' : 'bad')])]));
  function stat(label, val, cls) { return el('div', { style: { background: 'var(--panel2)', borderRadius: '8px', padding: '8px 10px' } }, [el('div', { className: 'muted' }, label), el('b', { className: cls, style: { fontSize: '17px' } }, val)]); }

  // Accessibility problems, worst first
  var order = ['critical', 'serious', 'moderate', 'minor'];
  v.sort(function (a, b) { return order.indexOf(a.impact) - order.indexOf(b.impact); });
  if (v.length) m.appendChild(card('Accessibility problems', [el('div', { className: 'list' }, v.map(function (x) {
    var more = el('div', { style: { display: 'none', marginTop: '6px' } }, [el('div', { className: 'muted', style: { marginBottom: '6px' } }, x.description)].concat(
      x.nodes.map(function (n) { return el('div', { style: { margin: '6px 0' } }, [el('div', { className: 'code', style: { padding: '6px', fontSize: '11px' } }, n.html),
        el('div', { className: 'muted', style: { fontSize: '11.5px', whiteSpace: 'pre-wrap', marginTop: '3px' } }, n.summary.replace(/^Fix (any|all) of the following:\n\s*/, ''))]); }),
      [x.count > x.nodes.length ? el('div', { className: 'muted' }, '…and ' + (x.count - x.nodes.length) + ' more') : null,
       el('button', { onclick: function () { Fm.openUrl(x.helpUrl); } }, 'How to fix it')]));
    return el('div', { onclick: function (e) { if (e.target.tagName !== 'BUTTON') more.style.display = more.style.display === 'none' ? '' : 'none'; } }, [
      el('span', { className: 'pill', style: { background: { critical: '#da4453', serious: '#e67e22', moderate: '#b58900', minor: 'var(--panel2)' }[x.impact], color: x.impact === 'minor' ? 'var(--muted)' : '#fff' } }, x.impact || 'minor'),
      el('b', {}, x.help), el('span', { className: 'muted' }, '  ×' + x.count), x.tags.length ? el('div', { className: 'muted', style: { fontSize: '11px' } }, x.tags.join(' · ')) : null, more]);
  })), el('div', { className: 'muted', style: { marginTop: '6px' } }, 'Tap a problem for the elements involved. ' + r.passes + ' checks passed; ' + r.incomplete + ' need a person to look.')]));
  else m.appendChild(card('Accessibility', [el('div', { className: 'ok' }, 'No problems found by the automatic checks (' + r.passes + ' passed). Automatic checks find about a third of issues, so also try the page with a screen reader.')]));

  // Speed
  var tips = [];
  if (p.big && p.big.length) tips.push(['Large files', p.big.map(function (b) { return kb(b.size) + ' · ' + b.type + ' · ' + b.url.split('/').pop().split('?')[0]; })]);
  if (p.oversized && p.oversized.length) tips.push(['Images bigger than shown (resize them in Images & favicons)', p.oversized.map(function (o) { return o.natural + ' shown at ' + o.shown + ' · ' + o.url.split('/').pop().split('?')[0]; })]);
  if (p.noLazy > 2) tips.push(['Images below the fold load straight away', [p.noLazy + ' images could use loading="lazy"']]);
  if (p.dom > 1500) tips.push(['Very large page', [p.dom + ' elements (over 1,500 slows phones down)']]);
  var types = Object.keys(p.byType || {}).map(function (k) { return k + ': ' + p.byType[k].n + ' (' + kb(p.byType[k].bytes) + ')'; });
  m.appendChild(card('Speed', [el('div', { className: 'list' }, [
    el('div', {}, 'Server answered in ' + (p.ttfb || '–') + ' ms · first paint ' + (p.fcp ? p.fcp + ' ms' : '–') + ' · ready ' + (p.dcl || '–') + ' ms · fully loaded ' + (p.load || '–') + ' ms'),
    el('div', {}, 'Files: ' + (types.join(' · ') || '–'))].concat(tips.map(function (t) { return el('div', {}, [el('b', { className: 'warn' }, t[0]), el('div', { className: 'muted', style: { overflowWrap: 'anywhere' } }, t[1].join('\n')), ]); }))),
    el('div', { className: 'muted', style: { marginTop: '6px' } }, 'Timings are from this phone and connection; sizes of files from other sites may show as 0.')]));
});

tool('measure', 'Measure & pick colours', function (m) {
  var shot = null; try { var s = Fm.pageShot(); shot = s ? JSON.parse(s) : null; } catch (e) {}
  var info = el('div', { className: 'muted', style: { marginBottom: '8px' } }, 'Tap to pick a colour. Drag to measure. Two fingers to zoom.');
  m.appendChild(card('A page to measure', [el('div', { className: 'muted', style: { marginBottom: '8px' } }, 'Uses a picture of the page open in the browser. Use F › Developer › Inspect › Measure & pick colours, or choose any image.'),
    el('div', { className: 'row' }, [el('button', { onclick: function () { Fm.measureAgain(); } }, 'Capture the browser\'s page'),
      el('button', { onclick: function () { call('pickImages', [false], function (a) { a = typeof a === 'string' ? JSON.parse(a) : a; start({ data: a[0].data, density: 1, url: a[0].name }); }); } }, 'Choose an image')])]));
  var stage = el('div', { style: { position: 'relative', overflow: 'hidden', borderRadius: '8px', border: '1px solid var(--line)', background: '#000', touchAction: 'none', height: '62vh' } });
  var cv = el('canvas', { style: { width: '100%', height: '100%', display: 'block' } });
  stage.appendChild(cv);
  var readout = el('div', { className: 'card', style: { display: 'none' } });
  m.appendChild(info); m.appendChild(stage); m.appendChild(readout);
  if (shot) start(shot); else stage.style.display = info.style.display = 'none';

  function start(s) {
    stage.style.display = info.style.display = '';
    var img = new Image();
    img.onload = function () { setup(img, s.density || 1); };
    img.src = s.data;
  }
  function setup(img, dens) {
    var off = document.createElement('canvas'); off.width = img.naturalWidth; off.height = img.naturalHeight;
    var ox = off.getContext('2d', { willReadFrequently: true }); ox.drawImage(img, 0, 0);
    var ctx = cv.getContext('2d'), dpr = window.devicePixelRatio || 1;
    var view = { s: 1, x: 0, y: 0 }, line = null, pick = null;
    function fit() {
      cv.width = stage.clientWidth * dpr; cv.height = stage.clientHeight * dpr;
      view.s = Math.min(cv.width / img.naturalWidth, 1e9); view.x = 0; view.y = 0; draw();
    }
    function toImg(px, py) { return { x: (px * dpr - view.x) / view.s, y: (py * dpr - view.y) / view.s }; }
    function draw() {
      ctx.setTransform(1, 0, 0, 1, 0, 0); ctx.fillStyle = '#111'; ctx.fillRect(0, 0, cv.width, cv.height);
      ctx.imageSmoothingEnabled = view.s < 3;
      ctx.setTransform(view.s, 0, 0, view.s, view.x, view.y); ctx.drawImage(img, 0, 0);
      ctx.setTransform(1, 0, 0, 1, 0, 0);
      if (line) {
        var a = { x: line.a.x * view.s + view.x, y: line.a.y * view.s + view.y }, b = { x: line.b.x * view.s + view.x, y: line.b.y * view.s + view.y };
        ctx.strokeStyle = '#ff2d78'; ctx.lineWidth = 2 * dpr; ctx.setLineDash([]);
        ctx.beginPath(); ctx.moveTo(a.x, a.y); ctx.lineTo(b.x, b.y); ctx.stroke();
        ctx.setLineDash([4 * dpr, 4 * dpr]); ctx.lineWidth = 1 * dpr; ctx.strokeStyle = 'rgba(255,45,120,.7)';
        ctx.strokeRect(Math.min(a.x, b.x), Math.min(a.y, b.y), Math.abs(b.x - a.x), Math.abs(b.y - a.y));
        var dx = Math.abs(line.b.x - line.a.x) / dens, dy = Math.abs(line.b.y - line.a.y) / dens, d = Math.hypot(dx, dy);
        var label = Math.round(dx) + ' × ' + Math.round(dy) + ' px  ·  ' + Math.round(d) + ' px';
        ctx.font = (12 * dpr) + 'px system-ui'; var tw = ctx.measureText(label).width;
        var lx = Math.min(cv.width - tw - 12 * dpr, Math.max(4, (a.x + b.x) / 2 - tw / 2)), ly = Math.max(20 * dpr, Math.min(a.y, b.y) - 8 * dpr);
        ctx.fillStyle = '#ff2d78'; ctx.fillRect(lx - 4 * dpr, ly - 14 * dpr, tw + 8 * dpr, 19 * dpr); ctx.fillStyle = '#fff'; ctx.fillText(label, lx, ly);
      }
      if (pick) {
        var px = pick.x * view.s + view.x, py = pick.y * view.s + view.y, r = 46 * dpr;
        // Loupe: the pixels around the point, enlarged
        ctx.save(); ctx.beginPath(); ctx.arc(px, py - r - 20 * dpr, r, 0, Math.PI * 2); ctx.clip();
        ctx.imageSmoothingEnabled = false; var z = 10 * dpr;
        ctx.drawImage(off, pick.x - r / z, pick.y - r / z, 2 * r / z, 2 * r / z, px - r, py - 2 * r - 20 * dpr, 2 * r, 2 * r);
        ctx.restore();
        ctx.strokeStyle = '#fff'; ctx.lineWidth = 2 * dpr; ctx.beginPath(); ctx.arc(px, py - r - 20 * dpr, r, 0, Math.PI * 2); ctx.stroke();
        ctx.strokeStyle = '#000'; ctx.lineWidth = 1 * dpr; ctx.strokeRect(px - z / 2, py - r - 20 * dpr - z / 2, z, z);
      }
    }
    function showColour(p) {
      var d = ox.getImageData(Math.max(0, Math.min(off.width - 1, Math.floor(p.x))), Math.max(0, Math.min(off.height - 1, Math.floor(p.y))), 1, 1).data;
      var hex = '#' + [d[0], d[1], d[2]].map(function (n) { return n.toString(16).padStart(2, '0'); }).join('');
      var r = d[0] / 255, g = d[1] / 255, b = d[2] / 255, mx = Math.max(r, g, b), mn = Math.min(r, g, b), l = (mx + mn) / 2, h = 0, s = 0;
      if (mx !== mn) { var dd = mx - mn; s = l > .5 ? dd / (2 - mx - mn) : dd / (mx + mn); h = mx === r ? (g - b) / dd + (g < b ? 6 : 0) : mx === g ? (b - r) / dd + 2 : (r - g) / dd + 4; h *= 60; }
      var k = 1 - mx, cm = k < 1 ? [(1 - r - k) / (1 - k), (1 - g - k) / (1 - k), (1 - b - k) / (1 - k)] : [0, 0, 0];
      var vals = [['HEX', hex], ['RGB', 'rgb(' + d[0] + ', ' + d[1] + ', ' + d[2] + ')'], ['HSL', 'hsl(' + Math.round(h) + ', ' + Math.round(s * 100) + '%, ' + Math.round(l * 100) + '%)'],
                  ['CMYK', cm.concat([k]).map(function (x) { return Math.round(x * 100) + '%'; }).join(' ')]];
      readout.style.display = ''; readout.innerHTML = '';
      readout.appendChild(el('div', { className: 'row', style: { marginBottom: '6px' } }, [el('div', { style: { width: '44px', height: '44px', borderRadius: '8px', background: hex, border: '1px solid var(--border)' } }),
        el('div', { className: 'muted' }, 'At ' + Math.round(p.x / dens) + ', ' + Math.round(p.y / dens) + ' (CSS px)'),
        el('button', { onclick: function () { Fm.openColors(); } }, 'Color Studio')]));
      vals.forEach(function (v) { readout.appendChild(el('div', { className: 'ctl', style: { gridTemplateColumns: '4em 1fr 2.6em' } }, [el('span', {}, v[0]), el('code', {}, v[1]),
        el('button', { className: 'fa', onclick: function () { Fm.copyText(v[1], false); Fm.toastMsg('Copied ' + v[1]); } }, G('f0c5'))])); });
    }
    // Touch: tap = pick, drag = measure, pinch = zoom/pan.
    var pts = {}, startPinch = null, down = null, moved = false;
    cv.addEventListener('pointerdown', function (e) { cv.setPointerCapture(e.pointerId); pts[e.pointerId] = { x: e.offsetX, y: e.offsetY }; moved = false;
      var ids = Object.keys(pts);
      if (ids.length === 2) { var a = pts[ids[0]], b = pts[ids[1]]; startPinch = { d: Math.hypot(a.x - b.x, a.y - b.y), cx: (a.x + b.x) / 2, cy: (a.y + b.y) / 2, s: view.s, x: view.x, y: view.y }; down = null; }
      else { down = toImg(e.offsetX, e.offsetY); }
    });
    cv.addEventListener('pointermove', function (e) {
      if (!pts[e.pointerId]) return; pts[e.pointerId] = { x: e.offsetX, y: e.offsetY };
      var ids = Object.keys(pts);
      if (ids.length === 2 && startPinch) {
        var a = pts[ids[0]], b = pts[ids[1]], d = Math.hypot(a.x - b.x, a.y - b.y), cx = (a.x + b.x) / 2, cy = (a.y + b.y) / 2;
        var ns = Math.max(0.1, Math.min(40, startPinch.s * d / startPinch.d));
        var ix = (startPinch.cx * dpr - startPinch.x) / startPinch.s, iy = (startPinch.cy * dpr - startPinch.y) / startPinch.s;
        view.s = ns; view.x = cx * dpr - ix * ns; view.y = cy * dpr - iy * ns; draw(); return;
      }
      if (down) { var p = toImg(e.offsetX, e.offsetY); if (Math.hypot(p.x - down.x, p.y - down.y) * view.s > 8 * dpr) moved = true;
        if (moved) { line = { a: down, b: p }; pick = null; draw(); } }
    });
    function up(e) {
      delete pts[e.pointerId];
      if (Object.keys(pts).length < 2) startPinch = null;
      if (down && !moved) { pick = toImg(e.offsetX, e.offsetY); line = null; showColour(pick); draw(); }
      down = null;
    }
    cv.addEventListener('pointerup', up); cv.addEventListener('pointercancel', function (e) { delete pts[e.pointerId]; down = null; startPinch = null; });
    cv.addEventListener('wheel', function (e) { e.preventDefault(); var f = e.deltaY < 0 ? 1.15 : 1 / 1.15, ix = (e.offsetX * dpr - view.x) / view.s, iy = (e.offsetY * dpr - view.y) / view.s;
      view.s *= f; view.x = e.offsetX * dpr - ix * view.s; view.y = e.offsetY * dpr - iy * view.s; draw(); }, { passive: false });
    fit(); addEventListener('resize', fit);
  }
});
