// Firmament: Android's WebView only spellchecks fields that say spellcheck="true" (desktop
// browsers assume it). Mark ordinary text fields as they appear, never at the moment of focus
// (changing a focused field makes the keyboard reconnect and lose the first keys typed).
(function () {
  if (window.__fmSpell) return; window.__fmSpell = 1;
  var skip = /user|login|email|e-mail|mail|url|code|otp|token|pass|pin|card|cvv|zip|postal|phone|tel/i;
  function mark(el) {
    if (!el || el.nodeType !== 1 || el.hasAttribute('spellcheck') || el === document.activeElement) return;
    var t = el.tagName, type = (el.getAttribute('type') || 'text').toLowerCase();
    var ok = t === 'TEXTAREA' || (el.isContentEditable && el.getAttribute('contenteditable') !== null) || (t === 'INPUT' && (type === 'text' || type === 'search'));
    if (!ok) return;
    if (t === 'INPUT' && skip.test([el.name, el.id, el.getAttribute('autocomplete'), el.getAttribute('inputmode'), el.placeholder].join(' '))) return;
    if (el.closest && el.closest('[spellcheck="false"], .cm-editor, .CodeMirror, .monaco-editor, .ace_editor')) return;
    el.setAttribute('spellcheck', 'true');
  }
  function scan(root) { (root || document).querySelectorAll && (root || document).querySelectorAll('textarea, input, [contenteditable]').forEach(mark); }
  var pending = 0;
  function later() { if (!pending) pending = setTimeout(function () { pending = 0; scan(); }, 300); }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', function () { scan(); }); else scan();
  try { new MutationObserver(later).observe(document.documentElement, { childList: true, subtree: true }); } catch (e) {}
  // A field touched before the scan reached it: mark it on the finger-down, before it takes focus.
  document.addEventListener('pointerdown', function (e) { var el = e.target && e.target.closest && e.target.closest('textarea, input, [contenteditable]'); if (el) mark(el); }, true);
})();
