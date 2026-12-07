// Firmament: when a finger goes down, tell the app which frame it is in (its address, for frames)
// and whether it is on text. The long-press menu reads this to offer the right rows.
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
      window.FmPress.set(frame, text);
    } catch (_) {}
  }, { capture: true, passive: true });
})();
