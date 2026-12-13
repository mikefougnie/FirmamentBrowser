/* Action menus for the tool pages, drawn as the browser's context menu (native CtxMenu) when it is there.
   fmNativeMenu(title, sub, groups, bar) returns false when the native menu is not available, so the page
   falls back to its own HTML sheet. groups: [{h: heading, opts: [[glyph, label, fn, danger], ...]}];
   bar: [[glyph, label, fn], ...] (the icon row). */
(function () {
  function plain(s) {
    var d = document.createElement('textarea');
    d.innerHTML = String(s == null ? '' : s).replace(/<[^>]+>/g, '');
    return d.value;
  }
  window.fmNativeMenu = function (title, sub, groups, bar) {
    if (!window.Fm || !Fm.actionMenu) return false;
    var id = 'm' + Date.now().toString(36) + Math.random().toString(36).slice(2, 7);
    var fns = [], rows = [];
    var add = function (fn) { fns.push(fn); return fns.length - 1; };
    if (title) rows.push({ h: true, l: plain(title) });
    if (sub) rows.push({ h: true, l: plain(sub) });
    (groups || []).forEach(function (g) {
      if (!g.opts || !g.opts.length) return;
      if (g.h) rows.push({ h: true, l: plain(g.h) });
      g.opts.forEach(function (o) { rows.push({ g: plain(o[0]), l: plain(o[1]), d: !!o[3], i: add(o[2]) }); });
    });
    var barJ = (bar || []).map(function (b) { return { g: plain(b[0]), l: plain(b[1]), i: add(b[2]) }; });
    window.__fmMenus = window.__fmMenus || {};
    window.__fmMenus[id] = fns;
    Fm.actionMenu(JSON.stringify({ id: id, bar: barJ, rows: rows }));
    return true;
  };
  window.fmMenuPick = function (id, i) {
    var m = window.__fmMenus && window.__fmMenus[id];
    if (!m) return;
    delete window.__fmMenus[id];
    if (m[i]) m[i]();
  };
})();
