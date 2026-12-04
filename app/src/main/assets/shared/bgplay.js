// Keep media playing when Firmament is in the background: pages are told they're still visible
// (YouTube and others pause when hidden), and play/pause is reported so Android shows a media
// notification and keeps Firmament running while sound plays.
(function () {
  if (window.__fmBgPlay) return; window.__fmBgPlay = true;
  try {
    Object.defineProperty(Document.prototype, 'hidden', { configurable: true, get: function () { return false; } });
    Object.defineProperty(Document.prototype, 'visibilityState', { configurable: true, get: function () { return 'visible'; } });
    Object.defineProperty(Document.prototype, 'webkitHidden', { configurable: true, get: function () { return false; } });
    Object.defineProperty(Document.prototype, 'webkitVisibilityState', { configurable: true, get: function () { return 'visible'; } });
  } catch (e) {}
  var stop = function (e) { e.stopImmediatePropagation(); };
  window.addEventListener('visibilitychange', stop, true);
  window.addEventListener('webkitvisibilitychange', stop, true);
  document.addEventListener('visibilitychange', stop, true);
  if (window !== window.top || !window.FmMedia) return;
  var last = null, timer = 0;
  function report() {
    clearTimeout(timer);
    timer = setTimeout(function () {
      var media = [].slice.call(document.querySelectorAll('video, audio'));
      var playing = media.some(function (m) { return !m.paused && !m.ended && m.readyState > 2; });
      var title = (navigator.mediaSession && navigator.mediaSession.metadata && navigator.mediaSession.metadata.title) || document.title;
      var state = playing + '|' + title;
      if (state !== last && (playing || last !== null)) { last = state; try { FmMedia.state(playing, title); } catch (e) {} }
    }, 150);
  }
  ['playing', 'play', 'pause', 'ended', 'emptied'].forEach(function (t) { document.addEventListener(t, report, true); });
  window.__fmMediaToggle = function (cmd) {
    var media = [].slice.call(document.querySelectorAll('video, audio'));
    var on = media.filter(function (m) { return !m.paused; });
    if (cmd === 'pause' || (cmd === 'toggle' && on.length)) on.forEach(function (m) { m.pause(); });
    else { var t = media.filter(function (m) { return m.currentTime > 0; })[0] || media[0]; if (t) t.play(); }
  };
})();
