// Firmament: when a finger goes down, tell the app which frame it is in (its address, for frames),
// whether it is on text, and the text of the link under it. The long-press menu reads this to offer
// the right rows. Also tells the app whenever the selected text changes (so the selection menu
// follows the selection as it's adjusted, not only the first time).
(function () {
  if (window.__fmPress) return;
  window.__fmPress = true;
  document.addEventListener('touchstart', function (e) {
    try {
      var t = e.touches && e.touches[0];
      if (!t || !window.FmPress) return;
      var frame = '';
      if (window !== window.top) frame = location.href;
      else {
        var at = document.elementFromPoint(t.clientX, t.clientY);
        if (at && at.tagName === 'IFRAME') frame = at.src || '';
      }
      var el = document.elementFromPoint(t.clientX, t.clientY);
      var text = !!(el && el.children.length === 0 && (el.innerText || '').trim() &&
                    !/^(INPUT|TEXTAREA|SELECT)$/.test(el.tagName) && !el.isContentEditable);
      var a = el && el.closest ? el.closest('a[href]') : null;
      var link = a ? ((a.innerText || a.textContent || '').replace(/\s+/g, ' ').trim()) : '';
      window.FmPress.set(frame, text, link);
    } catch (_) {}
  }, { capture: true, passive: true });

  var selTimer = 0;
  document.addEventListener('selectionchange', function () {
    if (window !== window.top) return;
    clearTimeout(selTimer);
    selTimer = setTimeout(function () {
      try {
        if (!window.FmPress || !window.FmPress.sel) return;
        var a = document.activeElement;
        var box = !!(a && /^(input|textarea)$/i.test(a.tagName) && typeof a.selectionStart === 'number');
        var editable = !!(a && (a.isContentEditable || box));
        var text = '';
        if (box) text = a.value.substring(a.selectionStart, a.selectionEnd);
        else { var s = window.getSelection(); text = s ? s.toString() : ''; }
        window.FmPress.sel(text, editable);
      } catch (_) {}
    }, 250);
  });
})();
