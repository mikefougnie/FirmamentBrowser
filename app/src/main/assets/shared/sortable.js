// Firmament: press-and-hold drag-and-drop reordering for touch and mouse.
//
//   FmSort(container, {
//     items: '.tile',            // the draggable children (others, like an "Add" tile, stay put)
//     scroller: element|window,  // what to auto-scroll near the edges while dragging
//     enabled: function () {},   // optional: return false to turn dragging off (e.g. while searching)
//     onHold: function (el) {},  // optional: held and let go without moving (show a menu)
//     onDrop: function (from, to) {}  // moved from index `from` to index `to` (among `items`)
//   });
//
// Hold an item for a moment: it lifts. Let go to get its menu (onHold), or drag it to a new place.
(function () {
  var css = '.fm-lift{transition:transform .12s ease,box-shadow .12s ease;position:relative;z-index:50;transform:scale(1.06);' +
    'box-shadow:0 8px 22px rgba(0,0,0,.35);border-radius:12px}' +
    '.fm-drag{transition:none!important;z-index:60;opacity:.92}' +
    '.fm-sorting *{user-select:none!important;-webkit-user-select:none!important}' +
    '.fm-sortable a,.fm-sortable img{-webkit-user-drag:none;-webkit-touch-callout:none}';
  var st = document.createElement('style'); st.textContent = css; (document.head || document.documentElement).appendChild(st);

  window.FmSort = function (box, o) {
    var HOLD = 430, SLOP = 9;
    var el = null, timer = null, armed = false, dragging = false, from = -1, sx = 0, sy = 0, px = 0, py = 0;
    var gx = 0, gy = 0, tx = 0, ty = 0, raf = 0, ate = false;
    function list() { return Array.prototype.slice.call(box.querySelectorAll(o.items)).filter(function (n) { return n.parentNode === box; }); }
    function sc() { return o.scroller || window; }

    function down(e) {
      if (e.button > 0 || (o.enabled && !o.enabled())) return;
      var n = e.target.closest(o.items); if (!n || n.parentNode !== box) return;
      if (e.target.closest('button,input,select,textarea')) return;
      el = n; sx = px = e.clientX; sy = py = e.clientY; armed = dragging = false;
      clearTimeout(timer);
      timer = setTimeout(function () {
        timer = null; if (!el) return;
        armed = true; from = list().indexOf(el);
        if (navigator.vibrate) navigator.vibrate(12);
        try { window.FmScroll && FmScroll.t(true); } catch (x) {}   // no pull-to-refresh while dragging
        el.classList.add('fm-lift'); document.documentElement.classList.add('fm-sorting');
      }, HOLD);
      addEventListener('pointermove', move, { passive: false });
      addEventListener('pointerup', up); addEventListener('pointercancel', cancel);
      addEventListener('touchmove', tmove, { passive: false }); addEventListener('touchend', tend); addEventListener('touchcancel', tend);
    }
    function move(e) {
      if (!el) return;
      var p = e.touches ? e.touches[0] : e; if (!p) return;
      px = p.clientX; py = p.clientY;
      if (!armed) { if (Math.abs(px - sx) > SLOP || Math.abs(py - sy) > SLOP) end(); return; }   // a scroll, not a hold
      e.preventDefault();
      if (!dragging) {
        if (Math.abs(px - sx) < SLOP && Math.abs(py - sy) < SLOP) return;
        dragging = true; el.classList.add('fm-drag');
        var r = el.getBoundingClientRect(); gx = sx - r.left; gy = sy - r.top; tx = ty = 0;
        loop();
      }
      place();
    }
    function place() {
      // where the item sits without its drag offset, then offset it to follow the finger
      var r = el.getBoundingClientRect(), bl = r.left - tx, bt = r.top - ty;
      // reorder: find the item under the finger
      var hit = document.elementsFromPoint ? document.elementsFromPoint(px, py) : [document.elementFromPoint(px, py)];
      var items = list(), tgt = null;
      for (var i = 0; i < hit.length; i++) { var t = hit[i] && hit[i].closest && hit[i].closest(o.items); if (t && t !== el && t.parentNode === box) { tgt = t; break; } }
      if (tgt) {
        var a = items.indexOf(el), b = items.indexOf(tgt);
        box.insertBefore(el, b > a ? tgt.nextSibling : tgt);
        r = el.getBoundingClientRect(); bl = r.left - tx; bt = r.top - ty;
      }
      tx = px - gx - bl; ty = py - gy - bt;
      el.style.transform = 'translate(' + tx + 'px,' + ty + 'px) scale(1.06)';
    }
    function loop() {
      cancelAnimationFrame(raf);
      raf = requestAnimationFrame(function step() {
        if (!dragging) return;
        var s = sc(), top, bot;
        if (s === window) { top = 0; bot = innerHeight; } else { var r = s.getBoundingClientRect(); top = r.top; bot = r.bottom; }
        var edge = 48, d = 0;
        if (py < top + edge) d = -Math.ceil((top + edge - py) / 4); else if (py > bot - edge) d = Math.ceil((py - (bot - edge)) / 4);
        if (d) { if (s === window) scrollBy(0, d); else s.scrollTop += d; place(); }
        raf = requestAnimationFrame(step);
      });
    }
    function up() {
      if (!el) return end();
      var n = el, wasArmed = armed, wasDrag = dragging;
      if (wasArmed) ate = true;   // swallow the click that follows
      var to = list().indexOf(n);
      end();
      if (wasDrag) { if (to !== from && to >= 0 && o.onDrop) o.onDrop(from, to); }
      else if (wasArmed && o.onHold) o.onHold(n);
      setTimeout(function () { ate = false; }, 350);
    }
    // Android may cancel the pointer when a long press begins (its own link/image handling). Once an
    // item is held, carry on with the touch events, which keep coming.
    function cancel() { if (armed && el) return; end(); }
    function tmove(e) { if (el && armed) move(e); }
    function tend() { if (el && armed) up(); }
    function end() {
      clearTimeout(timer); timer = null; cancelAnimationFrame(raf);
      if (el) { el.classList.remove('fm-lift', 'fm-drag'); el.style.transform = ''; }
      document.documentElement.classList.remove('fm-sorting');
      el = null; armed = dragging = false;
      removeEventListener('pointermove', move); removeEventListener('pointerup', up); removeEventListener('pointercancel', cancel);
      removeEventListener('touchmove', tmove); removeEventListener('touchend', tend); removeEventListener('touchcancel', tend);
    }
    box.classList.add('fm-sortable');
    box.addEventListener('pointerdown', down);
    box.addEventListener('dragstart', function (e) { e.preventDefault(); });
    // keep the page from scrolling under a held item
    box.addEventListener('touchmove', function (e) { if (armed) e.preventDefault(); }, { passive: false });
    box.addEventListener('click', function (e) { if (ate) { e.preventDefault(); e.stopPropagation(); ate = false; } }, true);
    box.addEventListener('contextmenu', function (e) { if (e.target.closest(o.items)) e.preventDefault(); });
  };
})();
