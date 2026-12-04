// chrome.* for Chrome extension pages (popup, options, tabs it opens, background) in Firmament.
// window.__FM_EXT = {id, origin, manifest, messages, isBackground} is set just before this runs.
(function () {
  var X = window.__FM_EXT, B = window.FmExt;
  if (!X || !B) return;
  var chrome = window.chrome = window.chrome || {};
  function ev() {
    var L = [];
    return { addListener: function (f) { L.push(f); }, removeListener: function (f) { var i = L.indexOf(f); if (i >= 0) L.splice(i, 1); },
      hasListener: function (f) { return L.indexOf(f) >= 0; }, hasListeners: function () { return L.length > 0; }, _L: L,
      _fire: function () { var a = arguments; L.slice().forEach(function (f) { try { f.apply(null, a); } catch (e) { console.error(e); } }); } };
  }
  function done(cb, v) { if (typeof cb === 'function') setTimeout(function () { cb(v); }); return Promise.resolve(v); }
  var url = function (p) { return new URL(String(p || ''), X.origin + '/').href; };
  var onChanged = ev();
  function area(name) {
    var a = {
      get: function (keys, cb) {
        if (typeof keys === 'function') { cb = keys; keys = null; }
        var all = JSON.parse(B.storageGet(name) || '{}'), out = {};
        if (keys == null) out = all;
        else if (typeof keys === 'string') { if (keys in all) out[keys] = all[keys]; }
        else if (Array.isArray(keys)) keys.forEach(function (k) { if (k in all) out[k] = all[k]; });
        else Object.keys(keys).forEach(function (k) { out[k] = k in all ? all[k] : keys[k]; });
        return done(cb, out);
      },
      set: function (items, cb) { var c = JSON.parse(B.storageSet(name, JSON.stringify(items || {}))); if (Object.keys(c).length) { onChanged._fire(c, name); a.onChanged._fire(c); } return done(cb); },
      remove: function (keys, cb) { B.storageRemove(name, JSON.stringify([].concat(keys))); return done(cb); },
      clear: function (cb) { B.storageClear(name); return done(cb); },
      getBytesInUse: function (k, cb) { return done(typeof k === 'function' ? k : cb, 0); },
      setAccessLevel: function () { return Promise.resolve(); },
      onChanged: ev(), QUOTA_BYTES: 10485760
    };
    return a;
  }
  chrome.storage = { local: area('local'), sync: area('sync'), session: area('session'), managed: area('managed'), onChanged: onChanged };

  var onMessage = ev(), replies = {}, rseq = 0;
  chrome.runtime = {
    id: X.id, getURL: url, getManifest: function () { return X.manifest; }, lastError: undefined,
    onMessage: onMessage, onInstalled: ev(), onStartup: ev(), onConnect: ev(), onMessageExternal: ev(), onSuspend: ev(), onUpdateAvailable: ev(),
    sendMessage: function (a, b, c, d) {
      var args = [].slice.call(arguments), cb = typeof args[args.length - 1] === 'function' ? args.pop() : null;
      var msg = args.length >= 2 && typeof args[0] === 'string' && args[0].length === 32 ? args[1] : args[0];
      return new Promise(function (res) { var id = 'r' + (++rseq); replies[id] = function (v) { if (cb) cb(v); res(v); }; B.sendMessage(JSON.stringify(msg === undefined ? null : msg), id); });
    },
    openOptionsPage: function (cb) { B.openOptions(); return done(cb); },
    getPlatformInfo: function (cb) { return done(cb, { os: 'android', arch: 'arm64', nacl_arch: 'arm' }); },
    setUninstallURL: function (u, cb) { return done(cb); }, reload: function () { location.reload(); }, requestUpdateCheck: function (cb) { return done(cb, ['no_update']); },
    connect: function () { return { name: '', postMessage: function () {}, onMessage: ev(), onDisconnect: ev(), disconnect: function () {} }; },
    getContexts: function () { return Promise.resolve([]); }
  };
  window.__fmReply = function (id, json) { var f = replies[id]; delete replies[id]; if (f) f(json == null || json === 'null' ? undefined : JSON.parse(json)); };
  window.__fmDeliver = function (json, token, senderJson) {
    var msg = JSON.parse(json), sender = JSON.parse(senderJson || '{}'), answered = false, keep = false;
    function respond(v) { if (answered) return; answered = true; B.reply(token, v === undefined ? 'null' : JSON.stringify(v)); }
    onMessage._L.slice().forEach(function (f) {
      try { var r = f(msg, sender, respond); if (r === true) keep = true; else if (r && typeof r.then === 'function') { keep = true; r.then(respond, function () { respond(); }); } } catch (e) { console.error(e); }
    });
    if (!keep) respond(undefined);
  };

  var action = {
    onClicked: ev(), setBadgeText: function (d, cb) { return done(cb); }, setBadgeBackgroundColor: function (d, cb) { return done(cb); }, setBadgeTextColor: function (d, cb) { return done(cb); },
    getBadgeText: function (d, cb) { return done(cb, ''); }, setTitle: function (d, cb) { return done(cb); }, getTitle: function (d, cb) { return done(cb, X.manifest.name); },
    setIcon: function (d, cb) { return done(cb); }, setPopup: function (d, cb) { B.setPopup((d && d.popup) || ''); return done(cb); },
    getPopup: function (d, cb) { return done(cb, ''); }, openPopup: function () { B.openPopup(); return Promise.resolve(); },
    enable: function (t, cb) { return done(cb); }, disable: function (t, cb) { return done(cb); }, isEnabled: function () { return Promise.resolve(true); },
    getUserSettings: function () { return Promise.resolve({ isOnToolbar: true }); }
  };
  chrome.action = chrome.browserAction = chrome.pageAction = action;
  window.__fmActionClicked = function (tabJson) { action.onClicked._fire(JSON.parse(tabJson)); return action.onClicked._L.length; };

  function tab() { return JSON.parse(B.activeTab()); }
  chrome.tabs = {
    TAB_ID_NONE: -1,
    create: function (p, cb) { p = p || {}; return done(cb, JSON.parse(B.tabsCreate(url(p.url || '/'), p.active !== false))); },
    query: function (q, cb) { return done(cb, [tab()]); }, get: function (id, cb) { return done(cb, tab()); },
    getCurrent: function (cb) { return done(cb, X.isTab ? tab() : undefined); },
    update: function (a, b, c) { var p = typeof a === 'object' && a ? a : b, cb = typeof a === 'object' && a ? b : c; if (p && p.url) B.tabsUpdate(url(p.url)); return done(cb, tab()); },
    sendMessage: function () { var cb = [].slice.call(arguments).filter(function (x) { return typeof x === 'function'; })[0]; return done(cb); },
    remove: function (id, cb) { return done(cb); }, reload: function (a, b, cb) { return done(typeof a === 'function' ? a : cb); },
    executeScript: function () { return Promise.resolve([]); }, insertCSS: function () { return Promise.resolve(); }, captureVisibleTab: function () { return Promise.resolve(''); },
    onUpdated: ev(), onActivated: ev(), onRemoved: ev(), onCreated: ev(), onReplaced: ev(), onHighlighted: ev()
  };
  chrome.windows = { WINDOW_ID_CURRENT: -2, WINDOW_ID_NONE: -1,
    getCurrent: function (a, b) { return done(typeof a === 'function' ? a : b, { id: 1, focused: true, type: 'normal', state: 'maximized' }); },
    getLastFocused: function (a, b) { return done(typeof a === 'function' ? a : b, { id: 1, focused: true }); },
    getAll: function (a, b) { return done(typeof a === 'function' ? a : b, [{ id: 1, focused: true }]); },
    create: function (p, cb) { return chrome.tabs.create({ url: p && [].concat(p.url || [])[0] }, cb); },
    update: function (id, p, cb) { return done(cb); }, onFocusChanged: ev(), onCreated: ev(), onRemoved: ev() };
  chrome.i18n = {
    getMessage: function (k, subs) { var m = X.messages[String(k).toLowerCase()]; if (m == null) return ''; [].concat(subs == null ? [] : subs).forEach(function (s, i) { m = m.split('$' + (i + 1)).join(s); }); return m; },
    getUILanguage: function () { return navigator.language; }, detectLanguage: function (t, cb) { return done(cb, { isReliable: false, languages: [] }); },
    getAcceptLanguages: function (cb) { return done(cb, [navigator.language]); }
  };
  var timers = {}, onAlarm = ev();
  chrome.alarms = {
    create: function (n, i) {
      if (typeof n === 'object') { i = n; n = ''; } i = i || {};
      clearTimeout(timers[n]);
      var ms = i.when ? i.when - Date.now() : (i.delayInMinutes != null ? i.delayInMinutes : (i.periodInMinutes || 1)) * 60000;
      var fire = function () { onAlarm._fire({ name: n, scheduledTime: Date.now(), periodInMinutes: i.periodInMinutes }); if (i.periodInMinutes) timers[n] = setTimeout(fire, i.periodInMinutes * 60000); };
      timers[n] = setTimeout(fire, Math.max(0, ms)); return Promise.resolve();
    },
    clear: function (n, cb) { if (typeof n === 'function') { cb = n; n = ''; } clearTimeout(timers[n || '']); delete timers[n || '']; return done(cb, true); },
    clearAll: function (cb) { Object.keys(timers).forEach(function (k) { clearTimeout(timers[k]); }); timers = {}; return done(cb, true); },
    get: function (n, cb) { return done(typeof n === 'function' ? n : cb, undefined); }, getAll: function (cb) { return done(cb, []); }, onAlarm: onAlarm };
  chrome.notifications = {
    create: function (a, b, c) { var o = typeof a === 'object' ? a : b, cb = typeof a === 'object' ? b : c; B.notify((o && o.title) || '', (o && o.message) || ''); return done(cb, typeof a === 'string' ? a : 'n' + Date.now()); },
    update: function (i, o, cb) { return done(cb, true); }, clear: function (i, cb) { return done(cb, true); }, getAll: function (cb) { return done(cb, {}); },
    onClicked: ev(), onClosed: ev(), onButtonClicked: ev() };
  chrome.contextMenus = chrome.menus = { create: function () { return 1; }, update: function () { return Promise.resolve(); }, remove: function () { return Promise.resolve(); }, removeAll: function (cb) { return done(cb); }, onClicked: ev() };
  chrome.permissions = { contains: function (p, cb) { return done(cb, true); }, request: function (p, cb) { return done(cb, true); }, remove: function (p, cb) { return done(cb, true); },
    getAll: function (cb) { return done(cb, { permissions: X.manifest.permissions || [], origins: X.manifest.host_permissions || [] }); }, onAdded: ev(), onRemoved: ev() };
  chrome.extension = { getURL: url, getBackgroundPage: function () { return null; }, getViews: function () { return [window]; }, isAllowedIncognitoAccess: function (cb) { return done(cb, false); }, inIncognitoContext: false };
  chrome.commands = { onCommand: ev(), getAll: function (cb) { return done(cb, []); } };
  chrome.scripting = { executeScript: function () { return Promise.resolve([]); }, insertCSS: function () { return Promise.resolve(); }, removeCSS: function () { return Promise.resolve(); },
    registerContentScripts: function () { return Promise.resolve(); }, unregisterContentScripts: function () { return Promise.resolve(); }, getRegisteredContentScripts: function () { return Promise.resolve([]); } };
  chrome.webNavigation = { onCompleted: ev(), onCommitted: ev(), onBeforeNavigate: ev(), onHistoryStateUpdated: ev(), onDOMContentLoaded: ev() };
  chrome.webRequest = { onBeforeRequest: ev(), onCompleted: ev(), onHeadersReceived: ev(), onBeforeSendHeaders: ev(), onErrorOccurred: ev() };
  chrome.declarativeNetRequest = { updateDynamicRules: function () { return Promise.resolve(); }, getDynamicRules: function () { return Promise.resolve([]); },
    updateSessionRules: function () { return Promise.resolve(); }, getSessionRules: function () { return Promise.resolve([]); }, updateEnabledRulesets: function () { return Promise.resolve(); } };
  chrome.offscreen = { createDocument: function () { return Promise.resolve(); }, closeDocument: function () { return Promise.resolve(); }, hasDocument: function () { return Promise.resolve(false); } };
  chrome.sidePanel = { setOptions: function () { return Promise.resolve(); }, setPanelBehavior: function () { return Promise.resolve(); }, open: function () { return Promise.resolve(); } };
  chrome.idle = { queryState: function (s, cb) { return done(cb, 'active'); }, onStateChanged: ev(), setDetectionInterval: function () {} };
  chrome.management = { getSelf: function (cb) { return done(cb, { id: X.id, name: X.manifest.name, version: X.manifest.version, enabled: true, installType: 'normal' }); } };
  if (!window.browser) window.browser = chrome;
})();
