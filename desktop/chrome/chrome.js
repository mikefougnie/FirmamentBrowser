// The browser chrome: tab strip and address bar. Talks to main.js through window.fmChrome.
const tabsEl = document.getElementById('tabs');
const url = document.getElementById('url');
let state = { tabs: [], active: -1 };
let editing = false;

const act = (a, arg) => window.fmChrome.act(a, arg);
document.getElementById('back').onclick = () => act('back');
document.getElementById('forward').onclick = () => act('forward');
document.getElementById('reload').onclick = () => act('reload');
document.getElementById('home').onclick = () => act('home');
document.getElementById('new').onclick = () => act('new');
url.addEventListener('keydown', (e) => {
  if (e.key === 'Enter') { act('go', url.value); editing = false; url.blur(); }
  if (e.key === 'Escape') { editing = false; url.blur(); render(); }
});
url.addEventListener('focus', () => { editing = true; url.select(); });
url.addEventListener('blur', () => { editing = false; render(); });

function render() {
  tabsEl.textContent = '';
  state.tabs.forEach((t, i) => {
    const el = document.createElement('div');
    el.className = 'tab' + (i === state.active ? ' on' : '');
    el.title = t.url;
    const label = document.createElement('span');
    label.textContent = t.title || t.url || 'New tab';
    const x = document.createElement('b');
    x.textContent = '\u2715';
    x.onclick = (e) => { e.stopPropagation(); act('close', i); };
    el.append(label, x);
    el.onclick = () => act('switch', i);
    tabsEl.append(el);
  });
  const cur = state.tabs[state.active];
  if (cur && !editing) url.value = cur.url.startsWith('file://') ? 'firmament://' + cur.url.split('/').slice(-2)[0] : cur.url;
}

window.fmChrome.onState((s) => { state = s; render(); });
window.fmChrome.onToast && window.fmChrome.onToast((m) => toast(m));
function toast(m) {
  const t = document.getElementById('toast');
  t.textContent = m; t.classList.add('show');
  clearTimeout(toast.t); toast.t = setTimeout(() => t.classList.remove('show'), 2200);
}
