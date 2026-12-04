// Gecko: tell pages they're still visible when Firmament is in the background, so videos keep
// playing (play state reaches the app through GeckoView's MediaSession).
(function () {
  const page = window.wrappedJSObject;
  const no = exportFunction(function () { return false; }, window), vis = exportFunction(function () { return 'visible'; }, window);
  try {
    const proto = page.Document.prototype;
    Object.defineProperty(proto, 'hidden', { configurable: true, get: no });
    Object.defineProperty(proto, 'visibilityState', { configurable: true, get: vis });
  } catch (e) {}
  const stop = (e) => e.stopImmediatePropagation();
  window.addEventListener('visibilitychange', stop, true);
  document.addEventListener('visibilitychange', stop, true);
})();
