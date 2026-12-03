// Code checks: W3C validation, beautify, minify, broken links.

tool('code', 'Code checks', function (m) {
  var cur = load('code.tab', 'validate');
  var host = el('div');
  function head() { return tabs([['validate', 'Validate'], ['beautify', 'Beautify'], ['minify', 'Minify'], ['links', 'Broken links']], cur, show); }
  function show(id) { cur = id; save('code.tab', id); m.replaceChild(head(), m.firstChild); host.innerHTML = ''; CODE[id](host); }
  m.appendChild(head()); m.appendChild(host); CODE[cur](host);
});

var CODE = {};

/** Source box shared by Validate / Beautify / Minify: paste, or load from a page or file. */
function sourceCard(onChange) {
  var st = load('code.src', { lang: 'html', text: '' });
  var ta = el('textarea', { value: st.text, placeholder: 'Paste HTML, CSS or JavaScript, or load it below', style: { minHeight: '160px' }, spellcheck: false });
  var lang = select('Language', ['html', 'css', 'js'], st.lang, function (v) { st.lang = v; keep(); });
  function keep() { st.text = ta.value; try { save('code.src', st); } catch (e) {} if (onChange) onChange(); }
  ta.oninput = function () { if (!st.text && ta.value) { st.lang = guess(ta.value); lang.input.value = st.lang; } keep(); };
  function guess(t) { t = t.trim(); return /^</.test(t) ? 'html' : /^[\w.#\[:*@][^{]*\{[^}]*:[^}]*\}/.test(t) && !/function|=>|const |let |var /.test(t) ? 'css' : 'js'; }
  var url = el('input', { type: 'url', placeholder: 'Page or file address', value: (function () { try { var u = Fm.browserUrl(); return /^https?:/.test(u) ? u : ''; } catch (e) { return ''; } })(), style: { flex: '1', minWidth: '0' } });
  var fetchBtn = el('button', { onclick: function () {
    var u = url.value.trim(); if (!u) return; if (!/^https?:\/\//.test(u)) u = 'https://' + u;
    call('fetchUrl', [u, 'GET'], function (r) {
      if (!r.status) { alert(r.error || 'Couldn\'t load it'); return; }
      ta.value = r.body; st.lang = /css/.test(r.type) || /\.css(\?|$)/.test(u) ? 'css' : /javascript/.test(r.type) || /\.m?js(\?|$)/.test(u) ? 'js' : 'html';
      lang.input.value = st.lang; keep();
    });
  } }, 'Load');
  var c = card('Code', [lang.row, ta, el('div', { className: 'row', style: { marginTop: '8px' } }, [url, fetchBtn])]);
  return { card: c, get: function () { return ta.value; }, lang: function () { return lang.input.value; }, set: function (t) { ta.value = t; keep(); } };
}

function resultCode(name) {
  var text = '';
  var box = codeBox(function () { return text; });
  var info = el('div', { className: 'muted', style: { margin: '6px 2px' } });
  var row = el('div', { className: 'row', style: { margin: '6px 0' } });
  var wrap = el('div', {}, [info, row, box]); wrap.style.display = 'none';
  return { el: wrap, set: function (t, note, ext, src) {
    text = t; box.set(t.length > 200000 ? t.slice(0, 200000) + '\n…' : t); info.textContent = note || ''; wrap.style.display = '';
    row.innerHTML = ''; row.appendChild(el('button', { onclick: function () { src.set(text); } }, 'Use as the code above'));
    row.appendChild(el('button', { onclick: function () { call('saveBytes', [name + '.' + ext, b64(utf8(text))], function (r) { Fm.toastMsg(r); }); } }, 'Save file'));
  } };
}

CODE.validate = function (h) {
  var src = sourceCard(), out = el('div');
  h.appendChild(src.card);
  h.appendChild(el('button', { style: { marginBottom: '10px' }, onclick: run }, 'Check'));
  h.appendChild(out);
  function show(list, title) {
    out.innerHTML = '';
    var errs = list.filter(function (x) { return x.type === 'error'; }).length, warns = list.length - errs;
    out.appendChild(card(title + ' · ' + (list.length ? errs + ' error' + (errs === 1 ? '' : 's') + ', ' + warns + ' warning' + (warns === 1 ? '' : 's') : 'no problems'),
      [list.length ? el('div', { className: 'list' }, list.slice(0, 300).map(function (x) {
        return el('div', {}, [el('span', { className: 'fa ' + (x.type === 'error' ? 'bad' : 'warn'), style: { marginRight: '8px' } }, G(x.type === 'error' ? 'f057' : 'f071')),
          x.line ? el('span', { className: 'pill' }, 'line ' + x.line) : null, x.msg,
          x.extract ? el('div', { className: 'code', style: { marginTop: '4px', padding: '6px', fontSize: '11px' } }, x.extract) : null]);
      })) : el('div', { className: 'ok' }, [el('span', { className: 'fa' }, G('f00c')), '  Valid.'])]));
  }
  function run() {
    var t = src.get(), lang = src.lang();
    if (!t.trim()) return;
    out.innerHTML = '<div class="muted">Checking…</div>';
    if (lang === 'html') {
      call('postText', ['https://validator.w3.org/nu/?out=json', 'text/html; charset=utf-8', t], function (r) {
        var j; try { j = JSON.parse(r.body); } catch (e) { out.innerHTML = ''; out.appendChild(el('div', { className: 'bad' }, 'The W3C validator didn\'t answer (HTTP ' + r.status + ').')); return; }
        show(j.messages.filter(function (x) { return x.type === 'error' || x.subType === 'warning'; }).map(function (x) { return { type: x.type === 'error' ? 'error' : 'warning', line: x.lastLine, msg: x.message, extract: x.extract }; }), 'HTML (W3C Nu validator)');
      });
    } else if (lang === 'css') {
      if (t.length > 6000) { out.innerHTML = '<div class="warn">That\'s long for the W3C CSS checker; checking the first 6,000 characters.</div>'; t = t.slice(0, 6000); }
      call('fetchUrl', ['https://jigsaw.w3.org/css-validator/validator?output=json&warning=1&profile=css3svg&text=' + encodeURIComponent(t), 'GET'], function (r) {
        var j; try { j = JSON.parse(r.body).cssvalidation; } catch (e) { out.innerHTML = '<div class="bad">The W3C CSS validator didn\'t answer.</div>'; return; }
        var list = (j.errors || []).map(function (x) { return { type: 'error', line: x.line, msg: (x.message || '').trim() + (x.context ? ' (' + x.context.trim() + ')' : '') }; })
          .concat((j.warnings || []).map(function (x) { return { type: 'warning', line: x.line, msg: (x.message || '').trim() }; }));
        show(list, 'CSS (W3C validator)');
      });
    } else {
      needLib('terser.min.js').then(function () {
        return Terser.minify(t, { compress: false, mangle: false }).then(function () { show([], 'JavaScript syntax'); });
      }).catch(function (e) {
        show([{ type: 'error', line: e && e.line, msg: (e && e.message) || String(e) }], 'JavaScript syntax');
      });
    }
  }
};

CODE.beautify = function (h) {
  var src = sourceCard(), res = resultCode('beautified');
  var ind = select('Indent', ['2 spaces', '4 spaces', 'tabs'], load('code.indent', '2 spaces'), function (v) { save('code.indent', v); });
  h.appendChild(src.card); h.appendChild(card('Options', [ind.row]));
  h.appendChild(el('button', { style: { marginBottom: '10px' }, onclick: function () {
    var t = src.get(); if (!t.trim()) return;
    needLib('beautifier.min.js').then(function () {
      var v = ind.input.value, o = { indent_size: v === '4 spaces' ? 4 : 2, indent_char: v === 'tabs' ? '\t' : ' ', indent_with_tabs: v === 'tabs', wrap_line_length: 0, end_with_newline: true };
      var lang = src.lang(), out = lang === 'css' ? beautifier.css(t, o) : lang === 'js' ? beautifier.js(t, o) : beautifier.html(t, Object.assign({ indent_inner_html: false, extra_liners: [] }, o));
      res.set(out, (out.split('\n').length) + ' lines', lang, src);
    }).catch(function (e) { alert(String(e)); });
  } }, 'Beautify'));
  h.appendChild(res.el);
};

CODE.minify = function (h) {
  var src = sourceCard(), res = resultCode('min');
  h.appendChild(src.card);
  h.appendChild(el('button', { style: { marginBottom: '10px' }, onclick: function () {
    var t = src.get(), lang = src.lang(); if (!t.trim()) return;
    var note = function (out) { var a = utf8(t).length, b = utf8(out).length; return kb(a) + ' → ' + kb(b) + ' (' + Math.round((1 - b / a) * 100) + '% smaller)'; };
    if (lang === 'js') needLib('terser.min.js').then(function () { return Terser.minify(t, { compress: true, mangle: true }); })
      .then(function (r) { res.set(r.code, note(r.code), 'js', src); }).catch(function (e) { alert('Couldn\'t minify: ' + (e.message || e) + (e.line ? ' (line ' + e.line + ')' : '')); });
    else { var out = lang === 'css' ? minCss(t) : minHtml(t); res.set(out, note(out), lang, src); }
  } }, 'Minify'));
  h.appendChild(res.el);
};
function minCss(s) {
  return s.replace(/\/\*[\s\S]*?\*\//g, '').replace(/\s+/g, ' ').replace(/\s*([{}:;,>~+])\s*/g, '$1').replace(/;}/g, '}')
    .replace(/(^|[^\w-])0(px|em|rem|%)/g, '$10').replace(/:\s*0 0 0 0([;}])/g, ':0$1').trim();
}
function minHtml(s) {
  // Leave <pre>, <textarea>, <script> and <style> contents alone (except trimming), squash whitespace elsewhere.
  var keep = [];
  s = s.replace(/<(pre|textarea|script|style)\b[\s\S]*?<\/\1>/gi, function (m) {
    var t = m;
    if (/^<style/i.test(m)) t = m.replace(/(<style[^>]*>)([\s\S]*?)(<\/style>)/i, function (_, a, b, c) { return a + minCss(b) + c; });
    keep.push(t); return '\u0000' + (keep.length - 1) + '\u0000';
  });
  s = s.replace(/<!--(?!\[if)[\s\S]*?-->/g, '').replace(/\s+/g, ' ').replace(/>\s+</g, '><').trim();
  return s.replace(/\u0000(\d+)\u0000/g, function (_, i) { return keep[+i]; });
}

CODE.links = function (h) {
  var out = el('div'), log = el('div', { className: 'muted', style: { margin: '6px 0' } });
  var row = urlRow(run, 'Check links');
  h.appendChild(card('Find broken links', [el('div', { className: 'muted', style: { marginBottom: '8px' } }, 'Checks every link, image, script and stylesheet on a page.'), row, log]));
  h.appendChild(out);
  function run(u) {
    out.innerHTML = ''; log.textContent = 'Loading the page…';
    call('fetchUrl', [u, 'GET'], function (r) {
      if (!r.status) { log.textContent = r.error || 'Couldn\'t load the page'; return; }
      var d = parseHtml(r.body), base = r.url, seen = {}, list = [];
      [['a[href]', 'href', 'Link'], ['img[src]', 'src', 'Image'], ['script[src]', 'src', 'Script'], ['link[rel~="stylesheet"][href]', 'href', 'CSS'], ['link[rel~="icon"][href]', 'href', 'Icon'], ['source[src]', 'src', 'Media']].forEach(function (q) {
        d.querySelectorAll(q[0]).forEach(function (n) {
          var v = n.getAttribute(q[1]); if (!v || /^(#|mailto:|tel:|javascript:|data:)/i.test(v)) return;
          var a = abs(v, base).split('#')[0]; if (!/^https?:/.test(a) || seen[a]) return;
          seen[a] = 1; list.push({ url: a, kind: q[2], text: (n.textContent || n.getAttribute('alt') || '').trim().slice(0, 60) });
        });
      });
      list = list.slice(0, 200);
      var done = 0, active = 0, i = 0;
      function next() {
        while (active < 5 && i < list.length) {
          (function (item) {
            active++;
            call('fetchUrl', [item.url, 'HEAD'], function (r) {
              if (r.status === 405 || r.status === 501 || r.status === 403) call('fetchUrl', [item.url, 'GET'], function (r2) { fin(item, r2); }, function () { fin(item, { status: 0 }); });
              else fin(item, r);
            }, function (e) { fin(item, { status: 0, error: e }); });
          })(list[i++]);
        }
      }
      function fin(item, r) { item.status = r.status; item.final = r.url; item.error = r.error; active--; done++; log.textContent = 'Checked ' + done + ' of ' + list.length + '…'; if (done === list.length) show(); else next(); }
      function show() {
        var broken = list.filter(function (x) { return !x.status || x.status >= 400; });
        var moved = list.filter(function (x) { return x.status && x.status < 400 && x.final && x.final.split('#')[0] !== x.url; });
        log.textContent = list.length + ' checked: ' + broken.length + ' broken, ' + moved.length + ' redirected.';
        function rows(arr, cls) { return el('div', { className: 'list' }, arr.map(function (x) {
          return el('div', {}, [el('span', { className: 'pill' }, x.kind), el('b', { className: cls }, x.status ? String(x.status) : 'no answer'), ' ', x.text ? el('span', {}, '“' + x.text + '” ') : null,
            el('div', { className: 'muted', style: { overflowWrap: 'anywhere' } }, x.url + (cls === 'warn' ? ' → ' + x.final : '') + (x.error ? ' (' + x.error + ')' : ''))]);
        })); }
        if (broken.length) out.appendChild(card('Broken', [rows(broken, 'bad')]));
        if (moved.length) out.appendChild(card('Redirected (update these links)', [rows(moved, 'warn')]));
        if (!broken.length && !moved.length) out.appendChild(card('All good', [el('div', { className: 'ok' }, 'Every link answered.')]));
      }
      if (!list.length) log.textContent = 'No links on that page.'; else next();
    });
  }
};
