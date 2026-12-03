// Firmament: Android's WebView only spellchecks fields that say spellcheck="true" (desktop
// browsers assume it). Turn it on for ordinary text fields when you start typing, unless the
// page chose otherwise or the field is a login, email, address, code or password box.
(function () {
  if (window.__fmSpell) return; window.__fmSpell = 1;
  var skip = /user|login|email|e-mail|mail|url|code|otp|token|pass|pin|card|cvv|zip|postal|phone|tel/i;
  function on(el) {
    if (!el || el.nodeType !== 1 || el.hasAttribute('spellcheck')) return;
    var t = el.tagName, type = (el.getAttribute('type') || 'text').toLowerCase();
    var ok = t === 'TEXTAREA' || el.isContentEditable || (t === 'INPUT' && (type === 'text' || type === 'search'));
    if (!ok) return;
    if (t === 'INPUT' && skip.test([el.name, el.id, el.getAttribute('autocomplete'), el.getAttribute('inputmode'), el.placeholder].join(' '))) return;
    if (el.closest && el.closest('[spellcheck="false"], .cm-editor, .CodeMirror, .monaco-editor, .ace_editor')) return;
    el.setAttribute('spellcheck', 'true');
  }
  document.addEventListener('focusin', function (e) { on(e.target); }, true);
  document.addEventListener('pointerdown', function (e) { var a = document.activeElement; if (a) on(a); }, true);
})();
