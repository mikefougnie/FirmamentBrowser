// Element picker: tap an element to send its HTML and the CSS rules that style it
// to the Firmament playground. Injected on demand; removes itself after one pick.
(function () {
  if (window.__fmPicker) return;
  window.__fmPicker = true;

  var box = document.createElement('div');
  box.style.cssText = 'position:fixed;z-index:2147483647;pointer-events:none;' +
    'border:2px solid #4af;background:rgba(68,170,255,.15);transition:all .05s;';
  var tip = document.createElement('div');
  tip.style.cssText = 'position:fixed;z-index:2147483647;left:8px;top:8px;padding:6px 10px;' +
    'font:14px system-ui;background:#123;color:#fff;border-radius:6px;pointer-events:none';
  tip.textContent = 'Tap an element to send it to the Full Stack Sandbox (tap twice on the same one to confirm)';
  document.documentElement.appendChild(box);
  document.documentElement.appendChild(tip);

  var current = null;
  function label(el) {
    var s = el.tagName.toLowerCase();
    if (el.id) s += '#' + el.id;
    if (el.classList.length) s += '.' + Array.prototype.slice.call(el.classList, 0, 3).join('.');
    return s;
  }
  function highlight(el) {
    current = el;
    var r = el.getBoundingClientRect();
    box.style.left = r.left + 'px'; box.style.top = r.top + 'px';
    box.style.width = r.width + 'px'; box.style.height = r.height + 'px';
    tip.textContent = label(el) + '  ' + Math.round(r.width) + '×' + Math.round(r.height) + ' — tap again to send';
  }

  function matchesTree(el, sel) {
    try { return el.matches(sel) || !!el.querySelector(sel); } catch (e) { return false; }
  }
  function collectRules(el, rules, out, skipped) {
    for (var i = 0; i < rules.length; i++) {
      var r = rules[i];
      if (r.type === 1) { // style rule
        if (matchesTree(el, r.selectorText)) out.push(r.cssText);
      } else if (r.type === 4 || r.type === 12) { // @media / @supports
        var inner = []; collectRules(el, r.cssRules, inner, skipped);
        if (inner.length) out.push((r.type === 4 ? '@media ' + r.conditionText : '@supports ' + r.conditionText) +
          ' {\n  ' + inner.join('\n  ') + '\n}');
      } else if (r.type === 7) { // @keyframes: keep if referenced
        out.push(r.cssText);
      } else if (r.type === 5) { // @font-face
        out.push(r.cssText);
      }
    }
  }
  function cssFor(el) {
    var out = [], skipped = [];
    // custom properties set on :root are often needed
    out.push('/* Picked from ' + location.href + ' */');
    for (var i = 0; i < document.styleSheets.length; i++) {
      var sh = document.styleSheets[i], rules;
      try { rules = sh.cssRules; } catch (e) { skipped.push(sh.href); continue; }
      if (rules) collectRules(el, rules, out, skipped);
    }
    var rootVars = [];
    var cs = getComputedStyle(document.documentElement);
    for (var j = 0; j < cs.length; j++) if (cs[j].indexOf('--') === 0) rootVars.push(cs[j] + ': ' + cs.getPropertyValue(cs[j]).trim() + ';');
    if (rootVars.length) out.splice(1, 0, ':root {\n  ' + rootVars.join('\n  ') + '\n}');
    if (skipped.length) out.push('/* Not readable (cross-origin): ' + skipped.join(', ') + ' */');
    return out.join('\n\n');
  }

  function stop() {
    document.removeEventListener('click', onClick, true);
    box.remove(); tip.remove(); window.__fmPicker = false;
  }
  function onClick(e) {
    e.preventDefault(); e.stopPropagation();
    var el = e.target;
    if (el === current) {
      var html = el.outerHTML.replace(/\s(src|href)="(?!https?:|data:|#|mailto:)([^"]*)"/g, function (m, a, v) {
        try { return ' ' + a + '="' + new URL(v, location.href).href + '"'; } catch (x) { return m; }
      });
      stop();
      FirmamentPicker.picked(JSON.stringify({ html: html, css: cssFor(el), url: location.href }));
    } else highlight(el);
  }
  document.addEventListener('click', onClick, true);
})();
