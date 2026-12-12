// Firmament: tells the browser whether a touch starts inside something already scrolled down
// (Gmail's message list, chat panes, an iframe…), so pulling down there scrolls it back up
// instead of starting pull-to-refresh.
(function () {
  if (window.__fmIS || !window.FmScroll) return; window.__fmIS = 1;
  function scrolledUp(el) {
    if (window !== top) { var se = document.scrollingElement; if (se && se.scrollTop > 0) return true; }
    for (; el && el.nodeType === 1; el = el.parentElement) {
      if (el === document.documentElement || el === document.body) break;
      if (el.scrollTop > 0) { var o = getComputedStyle(el).overflowY; if (o === 'auto' || o === 'scroll' || o === 'overlay') return true; }
    }
    return false;
  }
  // Things you drag (draggable items, touch-action:none boards, canvases) never start a pull-to-refresh.
  // The page's own scrolling is left alone: blocking moves on these elements stalled scrolling on video and results pages.
  function dragLike(el) {
    for (; el && el.nodeType === 1; el = el.parentElement) {
      if (el.draggable || el.getAttribute('draggable') === 'true' || el.tagName === 'CANVAS') return true;
      if (getComputedStyle(el).touchAction === 'none') return true;
      if (el === document.documentElement || el === document.body) break;
    }
    return false;
  }
  addEventListener('touchstart', function (e) {
    try { FmScroll.t(dragLike(e.target) || scrolledUp(e.target)); } catch (x) {}
  }, { capture: true, passive: true });
})();
