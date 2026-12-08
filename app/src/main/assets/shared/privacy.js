// Tell pages not to track: Global Privacy Control and Do Not Track, on every page.
(function () {
  try {
    Object.defineProperty(Navigator.prototype, 'globalPrivacyControl', { configurable: true, get: function () { return true; } });
    Object.defineProperty(Navigator.prototype, 'doNotTrack', { configurable: true, get: function () { return '1'; } });
  } catch (e) {}
})();
