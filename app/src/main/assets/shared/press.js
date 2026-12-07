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
      if (window !== window.top) frame = /^https?:/i.test(location.href) ? location.href : '';
      else {
        var at = document.elementFromPoint(t.clientX, t.clientY);
        if (at && at.tagName === 'IFRAME') frame = at.src || '';
      }
      var el = document.elementFromPoint(t.clientX, t.clientY);
      // On text: the caret position under the finger lands in a text node (works inside nested elements too).
      var caret = document.caretRangeFromPoint ? document.caretRangeFromPoint(t.clientX, t.clientY) : null;
      // The caret lands in the nearest text even when the finger is well away from it (a blank spot beside a
      // paragraph), so count it only when the finger is on a character itself.
      var text = false;
      if (el && caret && caret.startContainer && caret.startContainer.nodeType === 3 &&
          !/^(INPUT|TEXTAREA|SELECT|IMG|VIDEO|AUDIO)$/.test(el.tagName) && !el.isContentEditable) {
        var node = caret.startContainer, off = caret.startOffset, rg = document.createRange();
        if (node.length > 0 && node.textContent.trim()) {
          if (off < node.length) { rg.setStart(node, off); rg.setEnd(node, off + 1); }
          else { rg.setStart(node, node.length - 1); rg.setEnd(node, node.length); }
          var rc = rg.getBoundingClientRect();
          text = rc.width > 0 && t.clientX >= rc.left - 6 && t.clientX <= rc.right + 6 &&
                 t.clientY >= rc.top - 6 && t.clientY <= rc.bottom + 6;
        }
      }
      var a = el && el.closest ? el.closest('a[href]') : null;
      var link = a ? ((a.innerText || a.textContent || '').replace(/\s+/g, ' ').trim()) : '';
      // A list or other tool item that handles its own long press (data-own-press) keeps it.
      var own = !!(el && el.closest && el.closest('[data-own-press]'));
      window.FmPress.set(frame, text, link, own);
    } catch (_) {}
  }, { capture: true, passive: true });

  var selTimer = 0;
  document.addEventListener('selectionchange', function () {
    clearTimeout(selTimer);
    selTimer = setTimeout(function () {
      try {
        if (!window.FmPress || !window.FmPress.sel) return;
        var a = document.activeElement;
        var box = !!(a && /^(input|textarea)$/i.test(a.tagName) && typeof a.selectionStart === 'number');
        var editable = !!(a && (a.isContentEditable || box));
        var text = '';
        if (box) text = a.value.substring(a.selectionStart, a.selectionEnd);
        else {
          var s = window.getSelection();
          // Text inside a list row that handles its own long press (a mail subject, say) is not selectable here.
          var n = s && s.anchorNode, host = n && (n.nodeType === 1 ? n : n.parentElement);
          text = s && !(host && host.closest && host.closest('[data-own-press]')) ? s.toString() : '';
        }
        // Also from message frames (fromTop false): their selection is not the page's.
        window.FmPress.sel(text, editable, window === window.top);
      } catch (_) {}
    }, 250);
  });
})();
