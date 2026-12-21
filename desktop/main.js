// Firmament for Linux and Windows. A window with a tab strip and address bar on top;
// each tab is a web page or one of the bundled tool pages from the Android app.
const { app, BrowserWindow, WebContentsView, ipcMain, clipboard, shell } = require('electron');
const path = require('path');
const fs = require('fs');

const ASSETS = path.join(__dirname, 'assets');
const CHROME_H = 44;
const HOME = 'firmament://speeddial';

let win, chrome;
const tabs = [];           // { view, url, title }
let active = -1;
const storeFile = () => path.join(app.getPath('userData'), 'store.json');
let store = {};
try { store = JSON.parse(fs.readFileSync(storeFile(), 'utf8')); } catch (_) { /* first run */ }
const saveStore = () => fs.writeFileSync(storeFile(), JSON.stringify(store, null, 2));

// ---- addresses ----

function toolUrl(name) {
  const p = path.join(ASSETS, name, 'index.html');
  return fs.existsSync(p) ? 'file://' + p : null;
}

function resolveInput(input) {
  const s = (input || '').trim();
  if (!s) return HOME;
  if (/^firmament:\/\//i.test(s)) {
    const name = s.slice('firmament://'.length).split(/[/?#]/)[0].toLowerCase();
    return toolUrl(name) || toolUrl('speeddial');
  }
  if (/^(https?|file):\/\//i.test(s)) return s;
  if (!/\s/.test(s) && /^(localhost|[\w-]+(\.[\w-]+)+)(:\d+)?(\/|$)/.test(s)) return 'https://' + s;
  const template = store.searchTemplate || 'https://duckduckgo.com/?q=%s';
  return template.replace('%s', encodeURIComponent(s));
}

// ---- tabs ----

function layout() {
  if (!win) return;
  const [w, h] = win.getContentSize();
  chrome.setBounds({ x: 0, y: 0, width: w, height: CHROME_H });
  if (active >= 0) tabs[active].view.setBounds({ x: 0, y: CHROME_H, width: w, height: Math.max(0, h - CHROME_H) });
}

function pushState() {
  if (!chrome) return;
  chrome.webContents.send('state', {
    active,
    tabs: tabs.map((t) => ({ title: t.title, url: t.view.webContents.getURL() || t.url })),
  });
}

function newTab(input) {
  const url = resolveInput(input);
  const view = new WebContentsView({
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, sandbox: false },
  });
  const tab = { view, url, title: 'New tab' };
  const wc = view.webContents;
  wc.setWindowOpenHandler(({ url: u }) => { newTab(u); return { action: 'deny' }; });
  const sync = () => { tab.title = wc.getTitle() || tab.title; pushState(); };
  wc.on('page-title-updated', sync);
  wc.on('did-navigate', sync);
  wc.on('did-navigate-in-page', sync);
  tabs.push(tab);
  switchTo(tabs.length - 1);
  wc.loadURL(url);
}

function switchTo(i) {
  if (i < 0 || i >= tabs.length) return;
  if (active >= 0) win.contentView.removeChildView(tabs[active].view);
  active = i;
  win.contentView.addChildView(tabs[i].view);
  layout();
  pushState();
}

function closeTab(i) {
  if (i < 0 || i >= tabs.length) return;
  const [t] = tabs.splice(i, 1);
  win.contentView.removeChildView(t.view);
  t.view.webContents.close();
  if (!tabs.length) { active = -1; newTab(HOME); return; }
  if (active === i) active = -1;
  else if (active > i) active--;
  switchTo(Math.min(active < 0 ? i : active, tabs.length - 1));
}

function tabIndexOf(webContents) {
  return tabs.findIndex((t) => t.view.webContents.id === webContents.id);
}

// ---- the browser chrome (tab strip and address bar) ----

function createWindow() {
  win = new BrowserWindow({ width: 1200, height: 800, title: 'Firmament', backgroundColor: '#111111',
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, sandbox: false } });
  chrome = new WebContentsView({
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, sandbox: false },
  });
  win.contentView.addChildView(chrome);
  chrome.webContents.loadFile(path.join(__dirname, 'chrome', 'chrome.html'));
  chrome.webContents.on('did-finish-load', () => { pushState(); });
  win.on('resize', layout);
  win.on('closed', () => { win = null; chrome = null; });
  newTab(HOME);
  layout();
}

ipcMain.on('chrome', (e, action, arg) => {
  if (!chrome || e.sender.id !== chrome.webContents.id) return;   // only the chrome may drive tabs
  const cur = tabs[active];
  switch (action) {
    case 'new': newTab(HOME); break;
    case 'switch': switchTo(Number(arg)); break;
    case 'close': closeTab(Number(arg)); break;
    case 'go': if (cur) cur.view.webContents.loadURL(resolveInput(arg)); else newTab(arg); break;
    case 'back': if (cur && cur.view.webContents.canGoBack()) cur.view.webContents.goBack(); break;
    case 'forward': if (cur && cur.view.webContents.canGoForward()) cur.view.webContents.goForward(); break;
    case 'reload': if (cur) cur.view.webContents.reload(); break;
    case 'home': if (cur) cur.view.webContents.loadURL(HOME); break;
  }
});

// ---- the Fm bridge (what the pages call) ----

const notYet = (name) => { throw new Error(`${name} isn't on desktop yet`); };
const handlers = {
  toastMsg: (args) => { if (chrome) chrome.webContents.send('toast', String(args[0] ?? '')); },
  copyText: (args) => { clipboard.writeText(String(args[0] ?? '')); },
  close: (args, sender) => { const i = tabIndexOf(sender); if (i >= 0) closeTab(i); },
  openTool: (args) => { newTab('firmament://' + String(args[0] ?? 'speeddial')); },
  openUrl: (args) => { newTab(String(args[0] ?? '')); },
  openUrlInTab: (args) => { newTab(String(args[0] ?? '')); },
  openInTab: (args) => { newTab(String(args[0] ?? '')); },
  openExternal: (args) => { shell.openExternal(String(args[0] ?? '')); },
  inTab: () => true,
  scratchGet: (args) => store.scratch?.[args[0]] ?? null,
  scratchSet: (args) => { store.scratch = { ...(store.scratch || {}), [args[0]]: args[1] }; saveStore(); },
  theme: () => store.theme || 'dark',
  toolList: () => fs.readdirSync(ASSETS, { withFileTypes: true })
    .filter((d) => d.isDirectory() && fs.existsSync(path.join(ASSETS, d.name, 'index.html')))
    .map((d) => d.name),
  help: () => { newTab('firmament://help'); },
  openColors: () => { newTab('firmament://colors'); },
  browserUrl: () => { const cur = tabs[active]; return cur ? cur.view.webContents.getURL() : ''; },
};

ipcMain.on('fm', (e, name, args) => {
  const h = handlers[name];
  if (!h) {
    // Not built yet on desktop: say so in the page's own terms instead of breaking it.
    const cb = args[args.length - 1];
    if (typeof cb === 'string') e.sender.send('fm-done', cb, { ok: false, error: `${name} isn't on desktop yet` });
    e.returnValue = undefined;
    return;
  }
  try {
    e.returnValue = h(args, e.sender);
  } catch (err) {
    e.returnValue = undefined;
    console.error(name, err.message);
  }
});

app.whenReady().then(createWindow);
app.on('window-all-closed', () => app.quit());
