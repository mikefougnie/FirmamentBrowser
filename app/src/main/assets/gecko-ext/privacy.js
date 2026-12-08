// Gecko: Global Privacy Control and Do Not Track, on every page.
(function () {
  const page = window.wrappedJSObject;
  try {
    const nav = page.Navigator.prototype;
    Object.defineProperty(nav, 'globalPrivacyControl', { configurable: true, get: exportFunction(function () { return true; }, window) });
    Object.defineProperty(nav, 'doNotTrack', { configurable: true, get: exportFunction(function () { return '1'; }, window) });
  } catch (e) {}
})();
