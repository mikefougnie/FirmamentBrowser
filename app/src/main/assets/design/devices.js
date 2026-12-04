// Device screenshots: one page at phone, tablet, laptop and desktop sizes, as a single mockup picture.

var DEVICES = [
  { id: 'phone', name: 'Phone', w: 390, h: 844, mobile: true },
  { id: 'phoneL', name: 'Small phone', w: 360, h: 740, mobile: true },
  { id: 'tablet', name: 'Tablet', w: 820, h: 1180, mobile: true },
  { id: 'laptop', name: 'Laptop', w: 1366, h: 768, mobile: false },
  { id: 'desktop', name: 'Desktop', w: 1920, h: 1080, mobile: false }
];

tool('devices', 'Device screenshots', function (m) {
  var chosen = load('dev.chosen', ['phone', 'tablet', 'laptop']);
  var bg = load('dev.bg', '#1d2731');
  var out = el('div'), shots = null;
  var boxes = DEVICES.map(function (d) {
    return el('label', { className: 'row muted', style: { margin: '4px 0' } }, [el('input', { type: 'checkbox', checked: chosen.indexOf(d.id) >= 0, onchange: function (e) {
      chosen = chosen.filter(function (x) { return x !== d.id; }); if (e.target.checked) chosen.push(d.id); save('dev.chosen', chosen);
    } }), ' ' + d.name + ' · ' + d.w + ' × ' + d.h]);
  });
  var bgIn = el('input', { type: 'color', className: 'swatch', value: bg, oninput: function () { bg = bgIn.value; save('dev.bg', bg); if (shots) compose(); } });
  m.appendChild(card('Page', [el('div', { className: 'muted', style: { marginBottom: '8px' } }, 'Takes the page at several screen sizes, each with the right phone or desktop browser, and puts them together in one picture, ready for a portfolio or to show a client.'),
    urlRow(go, 'Take screenshots')]));
  m.appendChild(card('Screens', boxes.concat([el('div', { className: 'ctl' }, [el('span', {}, 'Background'), bgIn, el('span')])])));
  m.appendChild(out);
  function go(u) {
    var list = DEVICES.filter(function (d) { return chosen.indexOf(d.id) >= 0; });
    if (!list.length) { alert('Choose at least one screen'); return; }
    out.innerHTML = '<div class="muted">Loading the page at ' + list.length + ' sizes… (about ' + (list.length * 3) + ' s)</div>';
    call('deviceShots', [u, JSON.stringify(list)], function (r) {
      shots = (typeof r === 'string' ? JSON.parse(r) : r).map(function (s) { s.dev = DEVICES.filter(function (d) { return d.name === s.name; })[0]; return s; });
      if (!shots.length) { out.innerHTML = '<div class="bad">Couldn\'t take the screenshots.</div>'; return; }
      Promise.all(shots.map(function (s) { return loadImage(s.data).then(function (i) { s.img = i; }); })).then(compose);
    });
  }
  function compose() {
    // Lay the devices out on one row, scaled to a common height, each in a simple frame.
    var H = 900, gap = 60, pad = 70;
    var items = shots.map(function (s) {
      var desk = !s.dev.mobile, frameW, frameH, sx;
      var scH = desk ? H * 0.62 : (s.dev.id === 'tablet' ? H * 0.86 : H * 0.78);
      sx = scH / s.h;
      var sw = s.w * sx, sh = scH;
      frameW = desk ? sw + 24 : sw + (s.dev.id === 'tablet' ? 40 : 24); frameH = desk ? sh + 24 : sh + (s.dev.id === 'tablet' ? 40 : 60);
      return { s: s, sw: sw, sh: sh, fw: frameW, fh: frameH + (desk ? 70 : 0), desk: desk };
    });
    var W = pad * 2 + items.reduce(function (t, i) { return t + i.fw; }, 0) + gap * (items.length - 1);
    var c = document.createElement('canvas'); c.width = Math.round(W); c.height = H + pad * 2;
    var x = c.getContext('2d');
    x.fillStyle = bg; x.fillRect(0, 0, c.width, c.height);
    var cx = pad, base = pad + H;
    items.forEach(function (it) {
      var top = base - it.fh;
      x.save(); x.shadowColor = 'rgba(0,0,0,.45)'; x.shadowBlur = 40; x.shadowOffsetY = 18;
      x.fillStyle = '#0d0f11'; roundRect(x, cx, top, it.fw, it.fh - (it.desk ? 70 : 0), it.desk ? 14 : 34); x.fill(); x.restore();
      var ix = cx + (it.fw - it.sw) / 2, iy = top + (it.desk ? 12 : (it.s.dev.id === 'tablet' ? 20 : 30));
      x.save(); roundRect(x, ix, iy, it.sw, it.sh, it.desk ? 4 : 18); x.clip(); x.drawImage(it.s.img, ix, iy, it.sw, it.sh); x.restore();
      if (it.desk) {
        // stand
        x.fillStyle = '#c7ccd1'; x.beginPath(); x.moveTo(cx + it.fw / 2 - 40, top + it.fh - 70); x.lineTo(cx + it.fw / 2 + 40, top + it.fh - 70); x.lineTo(cx + it.fw / 2 + 60, top + it.fh - 8); x.lineTo(cx + it.fw / 2 - 60, top + it.fh - 8); x.fill();
        x.fillStyle = '#aeb4ba'; roundRect(x, cx + it.fw / 2 - 110, top + it.fh - 10, 220, 10, 5); x.fill();
      }
      cx += it.fw + gap;
    });
    var url = c.toDataURL('image/png');
    out.innerHTML = '';
    out.appendChild(card('Mockup', [el('img', { src: url, style: { width: '100%', borderRadius: '8px' } }),
      el('div', { className: 'row', style: { marginTop: '8px' } }, [
        el('button', { onclick: function () { canvasBytes(c, 'image/png').then(function (b) { call('saveBytes', ['device-mockup.png', b64(b)], function (r) { Fm.toastMsg(r); }); }); } }, 'Save mockup'),
        el('button', { onclick: function () { saveToSiteAsk(shots.map(function (s) { return { name: 'screenshot-' + s.dev.id + '.jpg', bytes: dataUrlBytes(s.data) }; }), 'screenshots'); } }, 'Save screenshots to a site'),
        el('button', { onclick: function () { call('saveBytes', ['screenshots.zip', b64(makeZip(shots.map(function (s) { return { name: 'screenshot-' + s.dev.id + '-' + s.w + 'x' + s.h + '.jpg', bytes: dataUrlBytes(s.data) }; })))], function (r) { Fm.toastMsg(r); }); } }, 'Save each as a zip')])]));
    shots.forEach(function (s) { out.appendChild(card(s.dev.name + ' · ' + s.w + ' × ' + s.h, [el('img', { src: s.data, style: { width: '100%', borderRadius: '6px', border: '1px solid var(--line)' } })])); });
  }
  function roundRect(x, a, b, w, h, r) { x.beginPath(); if (x.roundRect) x.roundRect(a, b, w, h, r); else x.rect(a, b, w, h); }
});
