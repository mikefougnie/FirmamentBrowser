// CSS generators: gradient, box shadow, border radius, flexbox, grid, easing, clip-path.
tool('css', 'CSS generators', function (m) {
  var cur = load('css.tab', 'gradient');
  var host = el('div');
  function show(id) { cur = id; save('css.tab', id); m.replaceChild(head(), m.firstChild); host.innerHTML = ''; GENS[id](host); }
  function head() { return tabs([['gradient', 'Gradient'], ['shadow', 'Shadow'], ['radius', 'Corners'], ['flex', 'Flexbox'], ['grid', 'Grid'], ['easing', 'Easing'], ['clip', 'Clip-path']], cur, show); }
  m.appendChild(head()); m.appendChild(host); GENS[cur](host);
});

var GENS = {};

// ---- gradient ----
GENS.gradient = function (h) {
  var st = load('css.grad', { type: 'linear', angle: 135, shape: 'circle', stops: [['#3daee9', 1, 0], ['#8e44ad', 1, 100]] });
  var fill = el('div', { style: { position: 'absolute', inset: '0' } });
  var pv = el('div', { className: 'preview', style: { height: '180px', position: 'relative' } }, fill), out = codeBox(function () { return css(); });
  function grad() {
    var s = st.stops.slice().sort(function (a, b) { return a[2] - b[2]; }).map(function (x) { return hexA(x[0], x[1]) + ' ' + x[2] + '%'; }).join(', ');
    return st.type === 'linear' ? 'linear-gradient(' + st.angle + 'deg, ' + s + ')' : st.type === 'radial' ? 'radial-gradient(' + st.shape + ', ' + s + ')' : 'conic-gradient(from ' + st.angle + 'deg, ' + s + ')';
  }
  function css() { return 'background: ' + grad() + ';'; }
  function upd() { fill.style.background = grad(); out.set(css()); save('css.grad', st); }
  var stops = el('div');
  function drawStops() {
    stops.innerHTML = '';
    st.stops.forEach(function (x, i) {
      var c = el('input', { type: 'color', className: 'swatch', value: x[0], oninput: function () { x[0] = c.value; upd(); } });
      var p = el('input', { type: 'range', min: 0, max: 100, value: x[2], oninput: function () { x[2] = +p.value; po.textContent = p.value + '%'; upd(); } });
      var po = el('span', { className: 'muted' }, x[2] + '%');
      var del = el('button', { className: 'fa', title: 'Remove', onclick: function () { if (st.stops.length > 2) { st.stops.splice(i, 1); drawStops(); upd(); } } }, G('f00d'));
      stops.appendChild(el('div', { className: 'stop' }, [c, p, po, del]));
      var a = range('Opacity', 0, 1, x[1], 0.05, '', function (v) { x[1] = v; upd(); }); a.row.style.margin = '0 0 6px 40px'; stops.appendChild(a.row);
    });
  }
  var type = select('Type', ['linear', 'radial', 'conic'], st.type, function (v) { st.type = v; upd(); });
  var ang = range('Angle', 0, 360, st.angle, 1, '°', function (v) { st.angle = v; upd(); });
  var shp = select('Radial shape', ['circle', 'ellipse'], st.shape, function (v) { st.shape = v; upd(); });
  drawStops();
  h.appendChild(pv);
  h.appendChild(card('Gradient', [type.row, ang.row, shp.row]));
  h.appendChild(card('Colour stops', [stops, el('button', { onclick: function () { st.stops.push(['#ffffff', 1, 50]); drawStops(); upd(); } }, '+ Add stop')]));
  h.appendChild(out); upd();
};

// ---- box shadow ----
GENS.shadow = function (h) {
  var st = load('css.shadow', { layers: [{ x: 0, y: 8, b: 24, s: -4, c: '#000000', a: 0.35, i: false }], bg: '#3daee9', r: 12 });
  var box = el('div', { style: { width: '140px', height: '100px', borderRadius: '12px' } });
  var pv = el('div', { className: 'preview', style: { height: '220px', background: 'var(--panel2)' } }, box), out = codeBox(function () { return css(); });
  function val() { return st.layers.map(function (l) { return (l.i ? 'inset ' : '') + l.x + 'px ' + l.y + 'px ' + l.b + 'px ' + l.s + 'px ' + hexA(l.c, l.a); }).join(',\n            '); }
  function css() { return 'box-shadow: ' + val() + ';'; }
  function upd() { box.style.boxShadow = val().replace(/\n\s+/g, ' '); box.style.background = st.bg; box.style.borderRadius = st.r + 'px'; out.set(css()); save('css.shadow', st); }
  var lay = el('div');
  function draw() {
    lay.innerHTML = '';
    st.layers.forEach(function (l, i) {
      var c = el('input', { type: 'color', className: 'swatch', value: l.c, oninput: function () { l.c = c.value; upd(); } });
      var ins = el('label', { className: 'row muted' }, [el('input', { type: 'checkbox', checked: l.i, onchange: function (e) { l.i = e.target.checked; upd(); } }), ' Inset']);
      var del = el('button', { onclick: function () { if (st.layers.length > 1) { st.layers.splice(i, 1); draw(); upd(); } } }, 'Remove');
      lay.appendChild(card('Layer ' + (i + 1), [
        range('X offset', -60, 60, l.x, 1, 'px', function (v) { l.x = v; upd(); }).row, range('Y offset', -60, 60, l.y, 1, 'px', function (v) { l.y = v; upd(); }).row,
        range('Blur', 0, 100, l.b, 1, 'px', function (v) { l.b = v; upd(); }).row, range('Spread', -40, 40, l.s, 1, 'px', function (v) { l.s = v; upd(); }).row,
        range('Opacity', 0, 1, l.a, 0.05, '', function (v) { l.a = v; upd(); }).row, el('div', { className: 'row' }, [c, ins, el('span', { style: { flex: 1 } }), del])]));
    });
  }
  draw();
  h.appendChild(pv);
  h.appendChild(card('Box', [el('div', { className: 'row' }, [el('span', { className: 'muted' }, 'Box colour'), el('input', { type: 'color', className: 'swatch', value: st.bg, oninput: function (e) { st.bg = e.target.value; upd(); } })]),
    range('Corners', 0, 60, st.r, 1, 'px', function (v) { st.r = v; upd(); }).row]));
  h.appendChild(lay);
  h.appendChild(el('div', { className: 'row', style: { marginBottom: '10px' } }, [el('button', { onclick: function () { st.layers.push({ x: 0, y: 2, b: 6, s: 0, c: '#000000', a: 0.2, i: false }); draw(); upd(); } }, '+ Add layer')]));
  h.appendChild(out); upd();
};

// ---- border radius ----
GENS.radius = function (h) {
  var st = load('css.radius', { tl: 24, tr: 24, br: 24, bl: 24, link: true, unit: 'px', w: 200, hgt: 140 });
  var box = el('div', { style: { background: 'linear-gradient(135deg,#3daee9,#8e44ad)' } });
  var pv = el('div', { className: 'preview', style: { height: '220px' } }, box), out = codeBox(function () { return css(); });
  function v() { var u = st.unit; return st.tl === st.tr && st.tr === st.br && st.br === st.bl ? st.tl + u : st.tl + u + ' ' + st.tr + u + ' ' + st.br + u + ' ' + st.bl + u; }
  function css() { return 'border-radius: ' + v() + ';'; }
  var rs = {};
  function upd() { box.style.width = st.w + 'px'; box.style.height = st.hgt + 'px'; box.style.borderRadius = v(); out.set(css()); save('css.radius', st); }
  function corner(k, label) { rs[k] = range(label, 0, st.unit === '%' ? 50 : 120, st[k], 1, st.unit, function (x) { if (st.link) ['tl', 'tr', 'br', 'bl'].forEach(function (q) { st[q] = x; rs[q].set(x); }); else st[k] = x; upd(); }); return rs[k].row; }
  h.appendChild(pv);
  h.appendChild(card('Corners', [
    el('label', { className: 'row muted' }, [el('input', { type: 'checkbox', checked: st.link, onchange: function (e) { st.link = e.target.checked; save('css.radius', st); } }), ' All corners together']),
    corner('tl', 'Top left'), corner('tr', 'Top right'), corner('br', 'Bottom right'), corner('bl', 'Bottom left'),
    select('Unit', ['px', '%', 'rem'], st.unit, function (u) { st.unit = u; ['tl', 'tr', 'br', 'bl'].forEach(function (q) { st[q] = Math.min(st[q], u === '%' ? 50 : 120); }); save('css.radius', st); h.innerHTML = ''; GENS.radius(h); }).row]));
  h.appendChild(card('Preview box', [range('Width', 60, 320, st.w, 1, 'px', function (x) { st.w = x; upd(); }).row, range('Height', 40, 200, st.hgt, 1, 'px', function (x) { st.hgt = x; upd(); }).row]));
  h.appendChild(out); upd();
};

// ---- flexbox ----
GENS.flex = function (h) {
  var st = load('css.flex', { dir: 'row', wrap: 'nowrap', jc: 'flex-start', ai: 'stretch', ac: 'normal', gap: 8, n: 5 });
  var box = el('div', { style: { width: '100%', minHeight: '200px', padding: '8px', boxSizing: 'border-box', display: 'flex', background: 'var(--panel)' } });
  var pv = el('div', { className: 'preview', style: { display: 'block', padding: '0' } }, box), out = codeBox(function () { return css(); });
  function css() { return '.container {\n  display: flex;\n  flex-direction: ' + st.dir + ';\n  flex-wrap: ' + st.wrap + ';\n  justify-content: ' + st.jc + ';\n  align-items: ' + st.ai + ';\n' + (st.wrap !== 'nowrap' ? '  align-content: ' + st.ac + ';\n' : '') + '  gap: ' + st.gap + 'px;\n}'; }
  function upd() {
    Object.assign(box.style, { flexDirection: st.dir, flexWrap: st.wrap, justifyContent: st.jc, alignItems: st.ai, alignContent: st.ac, gap: st.gap + 'px' });
    box.innerHTML = '';
    for (var i = 0; i < st.n; i++) box.appendChild(el('div', { style: { background: 'hsl(' + (200 + i * 25) + ',70%,55%)', color: '#fff', padding: (8 + (i % 3) * 6) + 'px ' + (14 + (i % 2) * 10) + 'px', borderRadius: '6px', font: '600 13px system-ui' } }, String(i + 1)));
    out.set(css()); save('css.flex', st);
  }
  h.appendChild(pv);
  h.appendChild(card('Container', [
    select('Direction', ['row', 'row-reverse', 'column', 'column-reverse'], st.dir, function (v) { st.dir = v; upd(); }).row,
    select('Wrap', ['nowrap', 'wrap', 'wrap-reverse'], st.wrap, function (v) { st.wrap = v; upd(); }).row,
    select('Justify', ['flex-start', 'center', 'flex-end', 'space-between', 'space-around', 'space-evenly'], st.jc, function (v) { st.jc = v; upd(); }).row,
    select('Align items', ['stretch', 'flex-start', 'center', 'flex-end', 'baseline'], st.ai, function (v) { st.ai = v; upd(); }).row,
    select('Align content', ['normal', 'flex-start', 'center', 'flex-end', 'space-between', 'space-around', 'stretch'], st.ac, function (v) { st.ac = v; upd(); }).row,
    range('Gap', 0, 40, st.gap, 1, 'px', function (v) { st.gap = v; upd(); }).row,
    range('Items', 1, 12, st.n, 1, '', function (v) { st.n = v; upd(); }).row]));
  h.appendChild(out); upd();
};

// ---- grid ----
GENS.grid = function (h) {
  var st = load('css.grid', { cols: 'repeat(3, 1fr)', rows: 'auto', gap: 8, n: 7, pi: 'stretch', span: true });
  var box = el('div', { style: { width: '100%', padding: '8px', boxSizing: 'border-box', display: 'grid', background: 'var(--panel)' } });
  var pv = el('div', { className: 'preview', style: { display: 'block', padding: '0', minHeight: '0' } }, box), out = codeBox(function () { return css(); });
  function css() { return '.container {\n  display: grid;\n  grid-template-columns: ' + st.cols + ';\n  grid-template-rows: ' + st.rows + ';\n  gap: ' + st.gap + 'px;\n  place-items: ' + st.pi + ';\n}' + (st.span ? '\n.container > :first-child {\n  grid-column: span 2;\n}' : ''); }
  function upd() {
    Object.assign(box.style, { gridTemplateColumns: st.cols, gridTemplateRows: st.rows, gap: st.gap + 'px', placeItems: st.pi });
    box.innerHTML = '';
    for (var i = 0; i < st.n; i++) box.appendChild(el('div', { style: { background: 'hsl(' + (160 + i * 22) + ',60%,50%)', color: '#fff', padding: '14px 10px', borderRadius: '6px', font: '600 13px system-ui', textAlign: 'center', gridColumn: i === 0 && st.span ? 'span 2' : '' } }, String(i + 1)));
    out.set(css()); save('css.grid', st);
  }
  var cols = el('input', { type: 'text', value: st.cols, oninput: function () { st.cols = cols.value; upd(); } });
  var rows = el('input', { type: 'text', value: st.rows, oninput: function () { st.rows = rows.value; upd(); } });
  function preset(c) { return el('button', { onclick: function () { st.cols = c; cols.value = c; upd(); } }, c); }
  h.appendChild(pv);
  h.appendChild(card('Template', [el('div', { className: 'ctl' }, [el('span', {}, 'Columns'), cols, el('span')]), el('div', { className: 'ctl' }, [el('span', {}, 'Rows'), rows, el('span')]),
    el('div', { className: 'row' }, [preset('repeat(3, 1fr)'), preset('repeat(auto-fit, minmax(120px, 1fr))'), preset('200px 1fr'), preset('1fr 2fr 1fr')])]));
  h.appendChild(card('Layout', [range('Gap', 0, 40, st.gap, 1, 'px', function (v) { st.gap = v; upd(); }).row, range('Items', 1, 16, st.n, 1, '', function (v) { st.n = v; upd(); }).row,
    select('Place items', ['stretch', 'center', 'start', 'end'], st.pi, function (v) { st.pi = v; upd(); }).row,
    el('label', { className: 'row muted' }, [el('input', { type: 'checkbox', checked: st.span, onchange: function (e) { st.span = e.target.checked; upd(); } }), ' First item spans 2 columns'])]));
  h.appendChild(out); upd();
};

// ---- easing (cubic-bezier) ----
GENS.easing = function (h) {
  var st = load('css.ease', { p: [0.25, 0.1, 0.25, 1], dur: 0.8 });
  var S = 260, cv = el('canvas', { width: S * 2, height: S * 2, style: { width: S + 'px', height: S + 'px', background: 'var(--panel)', borderRadius: '8px' } });
  var ball = el('div', { style: { width: '28px', height: '28px', borderRadius: '50%', background: '#3daee9', position: 'relative', left: '0' } });
  var track = el('div', { style: { padding: '10px', background: 'var(--panel)', borderRadius: '8px', margin: '10px 0' } }, ball);
  var out = codeBox(function () { return css(); });
  function bz() { return 'cubic-bezier(' + st.p.map(function (x) { return +x.toFixed(2); }).join(', ') + ')'; }
  function css() { return 'transition: transform ' + st.dur + 's ' + bz() + ';\n/* or */\nanimation-timing-function: ' + bz() + ';'; }
  var pad = 40, W = S * 2 - pad * 2, ctx = cv.getContext('2d');
  function X(t) { return pad + t * W; } function Y(v) { return S * 2 - pad - v * W * 0.75 - W * 0.125; }
  function draw() {
    ctx.clearRect(0, 0, S * 2, S * 2);
    ctx.strokeStyle = 'rgba(128,128,128,.35)'; ctx.lineWidth = 2; ctx.strokeRect(X(0), Y(1), W, Y(0) - Y(1));
    ctx.strokeStyle = '#888'; ctx.beginPath(); ctx.moveTo(X(0), Y(0)); ctx.lineTo(X(st.p[0]), Y(st.p[1])); ctx.moveTo(X(1), Y(1)); ctx.lineTo(X(st.p[2]), Y(st.p[3])); ctx.stroke();
    ctx.strokeStyle = '#3daee9'; ctx.lineWidth = 5; ctx.beginPath(); ctx.moveTo(X(0), Y(0)); ctx.bezierCurveTo(X(st.p[0]), Y(st.p[1]), X(st.p[2]), Y(st.p[3]), X(1), Y(1)); ctx.stroke();
    [[st.p[0], st.p[1], '#e5534b'], [st.p[2], st.p[3], '#8e44ad']].forEach(function (q) { ctx.fillStyle = q[2]; ctx.beginPath(); ctx.arc(X(q[0]), Y(q[1]), 14, 0, 7); ctx.fill(); });
    out.set(css()); save('css.ease', st);
  }
  var drag = -1;
  function pos(e) { var r = cv.getBoundingClientRect(); return [((e.clientX - r.left) * 2 - pad) / W, -(((e.clientY - r.top) * 2 - S * 2 + pad + W * 0.125) / (W * 0.75))]; }
  cv.onpointerdown = function (e) { var q = pos(e); drag = Math.hypot(q[0] - st.p[0], q[1] - st.p[1]) < Math.hypot(q[0] - st.p[2], q[1] - st.p[3]) ? 0 : 2; cv.setPointerCapture(e.pointerId); cv.onpointermove(e); };
  cv.onpointermove = function (e) { if (drag < 0) return; var q = pos(e); st.p[drag] = Math.min(1, Math.max(0, q[0])); st.p[drag + 1] = Math.min(1.6, Math.max(-0.6, q[1])); draw(); };
  cv.onpointerup = function () { drag = -1; };
  function play() {
    ball.style.transition = 'none'; ball.style.transform = 'translateX(0)'; void ball.offsetWidth;
    ball.style.transition = 'transform ' + st.dur + 's ' + bz(); ball.style.transform = 'translateX(' + (track.clientWidth - 48) + 'px)';
  }
  var PRE = { ease: [0.25, 0.1, 0.25, 1], linear: [0, 0, 1, 1], 'ease-in': [0.42, 0, 1, 1], 'ease-out': [0, 0, 0.58, 1], 'ease-in-out': [0.42, 0, 0.58, 1], 'back out': [0.34, 1.56, 0.64, 1], 'snappy': [0.2, 0.8, 0.2, 1] };
  var pre = el('div', { className: 'row' }); Object.keys(PRE).forEach(function (k) { pre.appendChild(el('button', { onclick: function () { st.p = PRE[k].slice(); draw(); play(); } }, k)); });
  h.appendChild(el('div', { style: { display: 'flex', justifyContent: 'center' } }, cv));
  h.appendChild(track);
  h.appendChild(card('Curve', [el('div', { className: 'muted', style: { marginBottom: '6px' } }, 'Drag the red and purple handles.'), pre,
    range('Duration', 0.1, 3, st.dur, 0.1, 's', function (v) { st.dur = v; save('css.ease', st); out.set(css()); }).row, el('button', { className: 'go', onclick: play }, '▶ Play')]));
  h.appendChild(out); draw();
};

// ---- clip-path ----
GENS.clip = function (h) {
  var SH = { Triangle: [[50, 0], [100, 100], [0, 100]], Rhombus: [[50, 0], [100, 50], [50, 100], [0, 50]], Pentagon: [[50, 0], [100, 38], [82, 100], [18, 100], [0, 38]],
    Hexagon: [[25, 0], [75, 0], [100, 50], [75, 100], [25, 100], [0, 50]], Star: [[50, 0], [61, 35], [98, 35], [68, 57], [79, 91], [50, 70], [21, 91], [32, 57], [2, 35], [39, 35]],
    Arrow: [[0, 20], [60, 20], [60, 0], [100, 50], [60, 100], [60, 80], [0, 80]], Message: [[0, 0], [100, 0], [100, 75], [75, 75], [75, 100], [50, 75], [0, 75]],
    Chevron: [[75, 0], [100, 50], [75, 100], [0, 100], [25, 50], [0, 0]] };
  var st = load('css.clip', { pts: SH.Hexagon, kind: 'polygon', circle: 50 });
  var S = 240, stage = el('div', { style: { position: 'relative', width: S + 'px', height: S + 'px', margin: '8px auto', touchAction: 'none' } });
  var img = el('div', { style: { position: 'absolute', inset: '0', background: 'linear-gradient(135deg,#3daee9,#8e44ad 60%,#e5534b)' } });
  var ghost = el('div', { style: { position: 'absolute', inset: '0', border: '1px dashed var(--border)' } });
  stage.appendChild(ghost); stage.appendChild(img);
  var out = codeBox(function () { return css(); });
  function val() { return st.kind === 'circle' ? 'circle(' + st.circle + '% at 50% 50%)' : 'polygon(' + st.pts.map(function (p) { return Math.round(p[0]) + '% ' + Math.round(p[1]) + '%'; }).join(', ') + ')'; }
  function css() { return 'clip-path: ' + val() + ';'; }
  var handles = [];
  function draw() {
    img.style.clipPath = val(); out.set(css()); save('css.clip', st);
    handles.forEach(function (x) { x.remove(); }); handles = [];
    if (st.kind !== 'polygon') return;
    st.pts.forEach(function (p, i) {
      var d = el('div', { style: { position: 'absolute', left: 'calc(' + p[0] + '% - 11px)', top: 'calc(' + p[1] + '% - 11px)', width: '22px', height: '22px', borderRadius: '50%', background: '#fff', border: '2px solid #3daee9', zIndex: 2 } });
      d.onpointerdown = function (e) { d.setPointerCapture(e.pointerId); d.onpointermove = function (ev) { var r = stage.getBoundingClientRect(); p[0] = Math.max(0, Math.min(100, (ev.clientX - r.left) / r.width * 100)); p[1] = Math.max(0, Math.min(100, (ev.clientY - r.top) / r.height * 100)); d.style.left = 'calc(' + p[0] + '% - 11px)'; d.style.top = 'calc(' + p[1] + '% - 11px)'; img.style.clipPath = val(); out.set(css()); }; };
      d.onpointerup = function () { d.onpointermove = null; save('css.clip', st); };
      stage.appendChild(d); handles.push(d);
    });
  }
  var pre = el('div', { className: 'row' });
  Object.keys(SH).forEach(function (k) { pre.appendChild(el('button', { onclick: function () { st.kind = 'polygon'; st.pts = SH[k].map(function (p) { return p.slice(); }); draw(); } }, k)); });
  pre.appendChild(el('button', { onclick: function () { st.kind = 'circle'; draw(); } }, 'Circle'));
  h.appendChild(el('div', { className: 'preview', style: { display: 'block' } }, stage));
  h.appendChild(card('Shape', [el('div', { className: 'muted', style: { marginBottom: '6px' } }, 'Pick a shape, then drag its points.'), pre,
    range('Circle size', 10, 70, st.circle, 1, '%', function (v) { st.circle = v; if (st.kind === 'circle') draw(); }).row]));
  h.appendChild(out); draw();
};
