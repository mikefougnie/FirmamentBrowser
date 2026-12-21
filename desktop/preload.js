// Runs in every desktop page. Exposes window.Fm (the same bridge the Android pages use)
// and, on the browser's own chrome, window.fmChrome. Calls are forwarded to main.js.
const { contextBridge, ipcRenderer, webFrame } = require('electron');
const NAMES = require('./fm-names.js');

const Fm = {};
for (const name of NAMES) {
  Fm[name] = (...args) => ipcRenderer.sendSync('fm', name, args);
}
contextBridge.exposeInMainWorld('Fm', Fm);

contextBridge.exposeInMainWorld('fmChrome', {
  act: (action, arg) => ipcRenderer.send('chrome', action, arg),
  onState: (fn) => ipcRenderer.on('state', (_e, s) => fn(s)),
  onToast: (fn) => ipcRenderer.on('toast', (_e, m) => fn(m)),
});

// Results of async bridge calls come back here and are handed to the page's fmDone(id, result).
ipcRenderer.on('fm-done', (_e, cb, result) => {
  webFrame.executeJavaScript(`window.fmDone && window.fmDone(${JSON.stringify(cb)}, ${JSON.stringify(result)})`);
});
