// Web Notifications for Blink tabs: Android's WebView has no Notification API, so Firmament
// provides one that shows real Android notifications (with the site's permission).
(function () {
  if (window !== window.top || !window.FmNotify || (window.Notification && window.Notification.__fm)) return;
  var B = window.FmNotify, all = {}, waits = {}, seq = 0;
  function Note(title, opts) {
    if (!(this instanceof Note)) throw new TypeError("Failed to construct 'Notification': Please use the 'new' operator.");
    opts = opts || {};
    var self = this, target = document.createElement('span');
    this.title = String(title); this.body = opts.body || ''; this.tag = opts.tag || ''; this.icon = opts.icon || ''; this.data = opts.data == null ? null : opts.data;
    this.dir = opts.dir || 'auto'; this.lang = opts.lang || ''; this.silent = !!opts.silent; this.requireInteraction = !!opts.requireInteraction;
    this.onclick = this.onclose = this.onshow = this.onerror = null;
    this.addEventListener = target.addEventListener.bind(target); this.removeEventListener = target.removeEventListener.bind(target);
    this._fire = function (type) { var e = new Event(type, { cancelable: true }); target.dispatchEvent(e); var h = self['on' + type]; if (typeof h === 'function') h.call(self, e); return e; };
    this._page = 'n' + (++seq);
    if (B.permission() !== 'granted') { setTimeout(function () { self._fire('error'); }); return; }
    this._id = B.show(this._page, this.title, this.body, this.tag);
    all[this._page] = this;
    setTimeout(function () { self._fire('show'); });
  }
  Note.prototype.close = function () { if (this._id) B.close(this._id); delete all[this._page]; this._fire('close'); };
  Object.defineProperty(Note, 'permission', { get: function () { return B.permission(); } });
  Note.maxActions = 0; Note.__fm = true;
  Note.requestPermission = function (cb) {
    return new Promise(function (ok) { var id = 'p' + (++seq); waits[id] = function (p) { if (typeof cb === 'function') cb(p); ok(p); }; B.request(id); });
  };
  window.__fmNotifyClick = function (pid) { var n = all[pid]; if (n) { var e = n._fire('click'); if (!e.defaultPrevented) window.focus(); } };
  window.__fmNotifyPerm = function (id, p) { var w = waits[id]; delete waits[id]; if (w) w(p); };
  try { Object.defineProperty(window, 'Notification', { value: Note, configurable: true, writable: true }); } catch (e) { window.Notification = Note; }
  // Permissions API: report notifications as the site's real setting.
  try {
    if (navigator.permissions && navigator.permissions.query) {
      var q = navigator.permissions.query.bind(navigator.permissions);
      navigator.permissions.query = function (d) {
        if (d && d.name === 'notifications') { var s = B.permission(); return Promise.resolve({ state: s === 'default' ? 'prompt' : s, name: 'notifications', onchange: null, addEventListener: function () {}, removeEventListener: function () {} }); }
        return q(d);
      };
    }
  } catch (e) {}
})();
