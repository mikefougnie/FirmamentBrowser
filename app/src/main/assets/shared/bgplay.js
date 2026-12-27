// Keep media playing when Firmament is in the background: pages are told they're still visible
// (YouTube and others pause when hidden), and play/pause is reported so Android shows a media
// notification and keeps Firmament running while sound plays.
(function () {
  if (window.__fmBgPlay) return; window.__fmBgPlay = true;
  if (window.__fmStayVisible) {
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
  }
  // The app's bridge (FmMedia) can arrive after this script runs, so it is checked when a report is sent.
  var isTop = window === window.top;
  var frames = [];   // on the page on top: which embedded frames (iframes) have media playing
  function mediaPlaying() {
    return [].slice.call(document.querySelectorAll('video, audio')).some(function (m) { return !m.paused && !m.ended && m.readyState > 2; });
  }
  if (!isTop) {
    // Inside an iframe (an embedded player, say): tell the page on top, which is the one the app sees.
    var sendFrame = function () { try { window.top.postMessage({ __fmMedia: mediaPlaying() }, '*'); } catch (e) {} };
    ['playing', 'play', 'pause', 'ended', 'emptied'].forEach(function (t) { document.addEventListener(t, sendFrame, true); });
    return;
  }
  window.addEventListener('message', function (e) {
    if (!e.data || typeof e.data !== 'object' || e.data.__fmMedia === undefined) return;
    var f = frames.filter(function (x) { return x.src === e.source; })[0];
    if (!f) { f = { src: e.source, on: false }; frames.push(f); }
    f.on = !!e.data.__fmMedia;
    frames = frames.filter(function (x) { return x.src && x.src.closed !== true; });
    report();
  });
  var last = null, timer = 0;
  function report() {
    clearTimeout(timer);
    timer = setTimeout(function () {
      var media = [].slice.call(document.querySelectorAll('video, audio'));
      var playing = media.some(function (m) { return !m.paused && !m.ended && m.readyState > 2; }) || frames.some(function (f) { return f.on; });
      var title = (navigator.mediaSession && navigator.mediaSession.metadata && navigator.mediaSession.metadata.title) || document.title;
      var state = playing + '|' + title;
      if (state !== last && (playing || last !== null) && window.FmMedia) { last = state; try { FmMedia.state(playing, title); } catch (e) {} }
    }, 150);
  }
  ['playing', 'play', 'pause', 'ended', 'emptied'].forEach(function (t) { document.addEventListener(t, report, true); });
  // The tab's speaker button: volume (0–1) and mute for all media on the page, including media added later.
  var vol = null;
  function applyVol(root) { if (!vol) return; [].slice.call((root || document).querySelectorAll('video, audio')).forEach(function (m) { m.volume = vol.v; m.muted = vol.muted; }); }
  window.__fmSetVolume = function (v, muted) {
    vol = { v: v, muted: muted }; applyVol();
    if (!window.__fmVolObs) { window.__fmVolObs = new MutationObserver(function () { applyVol(); }); window.__fmVolObs.observe(document.documentElement, { childList: true, subtree: true }); }
    document.addEventListener('play', function (e) { if (vol && e.target.tagName) { e.target.volume = vol.v; e.target.muted = vol.muted; } }, true);
  };
  // Pop-out player: the main video fills the page (the app then shrinks into picture-in-picture).
  window.__fmPip = function (on) {
    var st = document.getElementById('__fmPipCss');
    if (!on) { if (st) st.remove(); [].slice.call(document.querySelectorAll('[data-fm-pip]')).forEach(function (v) { v.removeAttribute('data-fm-pip'); }); return ''; }
    var vids = [].slice.call(document.querySelectorAll('video')).filter(function (v) { return v.readyState > 0; });
    var v = vids.filter(function (x) { return !x.paused; })[0] || vids.sort(function (a, b) { return b.clientWidth * b.clientHeight - a.clientWidth * a.clientHeight; })[0];
    if (!v) return '';
    v.setAttribute('data-fm-pip', '1');
    if (!st) { st = document.createElement('style'); st.id = '__fmPipCss'; document.documentElement.appendChild(st); }
    st.textContent = 'video[data-fm-pip]{position:fixed!important;left:0!important;top:0!important;width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;' +
      'z-index:2147483647!important;background:#000!important;object-fit:contain!important;transform:none!important;margin:0!important}html,body{overflow:hidden!important}';
    return (v.videoWidth || 16) + 'x' + (v.videoHeight || 9);
  };
  // Skip back or forward (seconds) in the page's playing video or audio.
  window.__fmMediaSkip = function (sec) {
    var media = [].slice.call(document.querySelectorAll('video, audio'));
    var t = media.filter(function (m) { return !m.paused; })[0] || media.filter(function (m) { return m.currentTime > 0; })[0] || media[0];
    if (t) t.currentTime = Math.max(0, Math.min(t.duration || Infinity, t.currentTime + sec));
  };
  // Restart the playing video or audio from the beginning.
  window.__fmMediaRestart = function () {
    var media = [].slice.call(document.querySelectorAll('video, audio'));
    var t = media.filter(function (m) { return !m.paused; })[0] || media.filter(function (m) { return m.currentTime > 0; })[0] || media[0];
    if (t) t.currentTime = 0;
  };
  // Next item: the page's own next button when it has one (YouTube), else its Shift+N shortcut.
  window.__fmMediaNext = function () {
    var b = document.querySelector('.ytp-next-button, [aria-label="Next"], [aria-label="Next track"], [title="Next"]');
    if (b && b.offsetParent !== null) { b.click(); return; }
    var k = { key: 'N', code: 'KeyN', shiftKey: true, bubbles: true };
    (document.activeElement || document.body).dispatchEvent(new KeyboardEvent('keydown', k));
  };
  window.__fmMediaToggle = function (cmd) {
    var media = [].slice.call(document.querySelectorAll('video, audio'));
    var on = media.filter(function (m) { return !m.paused; });
    if (cmd === 'pause' || (cmd === 'toggle' && on.length)) on.forEach(function (m) { m.pause(); });
    else { var t = media.filter(function (m) { return m.currentTime > 0; })[0] || media[0]; if (t) t.play(); }
  };
})();
