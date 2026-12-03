// Shared file helpers for Design Tools: bytes <-> base64, ZIP (stored), ICO, saving.

function b64(bytes) {
  var s = '', CH = 0x8000;
  for (var i = 0; i < bytes.length; i += CH) s += String.fromCharCode.apply(null, bytes.subarray(i, i + CH));
  return btoa(s);
}
function utf8(text) { return new TextEncoder().encode(text); }
function dataUrlBytes(u) { var b = atob(u.split(',')[1]); var a = new Uint8Array(b.length); for (var i = 0; i < b.length; i++) a[i] = b.charCodeAt(i); return a; }
function blobBytes(blob) { return blob.arrayBuffer().then(function (b) { return new Uint8Array(b); }); }
function canvasBytes(c, type, q) { return new Promise(function (ok) { c.toBlob(function (b) { blobBytes(b).then(ok); }, type, q); }); }
function kb(n) { return n < 1024 ? n + ' B' : n < 1048576 ? (n / 1024).toFixed(1) + ' KB' : (n / 1048576).toFixed(2) + ' MB'; }

var CRC_T = (function () { var t = new Uint32Array(256); for (var n = 0; n < 256; n++) { var c = n; for (var k = 0; k < 8; k++) c = c & 1 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1; t[n] = c >>> 0; } return t; })();
function crc32(b) { var c = 0xFFFFFFFF; for (var i = 0; i < b.length; i++) c = CRC_T[(c ^ b[i]) & 255] ^ (c >>> 8); return (c ^ 0xFFFFFFFF) >>> 0; }

/** A ZIP of [{name, bytes}] (no compression; images are already compressed). */
function makeZip(files) {
  var parts = [], central = [], off = 0;
  files.forEach(function (f) {
    var name = utf8(f.name), crc = crc32(f.bytes), n = f.bytes.length;
    var h = new DataView(new ArrayBuffer(30));
    h.setUint32(0, 0x04034b50, true); h.setUint16(4, 20, true); h.setUint16(6, 0x0800, true); h.setUint16(8, 0, true);
    h.setUint16(10, 0, true); h.setUint16(12, 0x21, true); h.setUint32(14, crc, true); h.setUint32(18, n, true); h.setUint32(22, n, true);
    h.setUint16(26, name.length, true); h.setUint16(28, 0, true);
    parts.push(new Uint8Array(h.buffer), name, f.bytes);
    var c = new DataView(new ArrayBuffer(46));
    c.setUint32(0, 0x02014b50, true); c.setUint16(4, 20, true); c.setUint16(6, 20, true); c.setUint16(8, 0x0800, true); c.setUint16(10, 0, true);
    c.setUint16(12, 0, true); c.setUint16(14, 0x21, true); c.setUint32(16, crc, true); c.setUint32(20, n, true); c.setUint32(24, n, true);
    c.setUint16(28, name.length, true); c.setUint32(42, off, true);
    central.push(new Uint8Array(c.buffer), name);
    off += 30 + name.length + n;
  });
  var cSize = central.reduce(function (s, p) { return s + p.length; }, 0);
  var e = new DataView(new ArrayBuffer(22));
  e.setUint32(0, 0x06054b50, true); e.setUint16(8, files.length, true); e.setUint16(10, files.length, true);
  e.setUint32(12, cSize, true); e.setUint32(16, off, true);
  var all = parts.concat(central, [new Uint8Array(e.buffer)]);
  var out = new Uint8Array(all.reduce(function (s, p) { return s + p.length; }, 0)), at = 0;
  all.forEach(function (p) { out.set(p, at); at += p.length; });
  return out;
}

/** A .ico holding PNG images [{size, bytes}]. */
function makeIco(images) {
  var head = 6 + 16 * images.length, total = head + images.reduce(function (s, i) { return s + i.bytes.length; }, 0);
  var out = new Uint8Array(total), v = new DataView(out.buffer), off = head;
  v.setUint16(2, 1, true); v.setUint16(4, images.length, true);
  images.forEach(function (im, k) {
    var e = 6 + 16 * k;
    out[e] = im.size >= 256 ? 0 : im.size; out[e + 1] = im.size >= 256 ? 0 : im.size;
    v.setUint16(e + 4, 1, true); v.setUint16(e + 6, 32, true); v.setUint32(e + 8, im.bytes.length, true); v.setUint32(e + 12, off, true);
    out.set(im.bytes, off); off += im.bytes.length;
  });
  return out;
}

/** Save one file: to the phone (pick where) or into a site in /www. */
function saveFileMenu(name, bytes, folderHint) {
  var sites = []; try { sites = JSON.parse(Fm.sites()); } catch (e) {}
  var box = el('div', { className: 'row' });
  box.appendChild(el('button', { onclick: function () { call('saveBytes', [name, b64(bytes)], function (m) { Fm.toastMsg(m); }); } }, G('f019') + '  Save to phone'));
  if (sites.length) box.appendChild(el('button', { onclick: function () { saveToSiteAsk([{ name: name, bytes: bytes }], folderHint); } }, G('f233') + '  Save to a site'));
  box.querySelectorAll('button').forEach(function (b) { b.style.fontFamily = 'FA, system-ui, sans-serif'; });
  return box;
}

/** Ask which site and folder, then write [{name, bytes}] there. */
function saveToSiteAsk(files, folderHint) {
  var sites = []; try { sites = JSON.parse(Fm.sites()); } catch (e) {}
  if (!sites.length) { alert('There are no sites in /www yet.'); return; }
  var site = sites.length === 1 ? sites[0] : prompt('Which site?\n\n' + sites.map(function (s, i) { return (i + 1) + '. ' + s; }).join('\n') + '\n\nType its number:', '1');
  if (site == null) return;
  if (sites.length > 1) { site = sites[(+site || 1) - 1]; if (!site) return; }
  var dir = prompt('Folder inside ' + site + ' (leave empty for the top folder):', folderHint || '');
  if (dir == null) return;
  dir = dir.replace(/^\/+|\/+$/g, '');
  var done = files.map(function (f) { return Fm.saveToSite(site, (dir ? dir + '/' : '') + f.name, b64(f.bytes)); });
  Fm.toastMsg(files.length === 1 ? done[0] : 'Saved ' + files.length + ' files to /www/' + site + (dir ? '/' + dir : ''));
}

/** Load a script from lib/ once. */
var libLoaded = {};
function needLib(file) {
  if (libLoaded[file]) return libLoaded[file];
  return libLoaded[file] = new Promise(function (ok, bad) {
    var s = document.createElement('script'); s.src = 'lib/' + file; s.onload = ok; s.onerror = function () { bad('Couldn\'t load ' + file); };
    document.head.appendChild(s);
  });
}
/** call() as a promise. */
function callP(fn, args) { return new Promise(function (ok, bad) { call(fn, args, ok, bad); }); }
