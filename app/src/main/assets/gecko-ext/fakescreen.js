// Gecko version of the fake screen. Runs in the content-script world and patches the
// page through Xray wrappers (wrappedJSObject + exportFunction), which avoids page CSP.
//
// Config arrives from the app over a native port. Because that's async, the last config
// is also cached in sessionStorage so later loads in the same tab+site apply it instantly.
// (The very first load of a new site in a tab may let early page scripts see the real screen.)
(function () {
  const page = window.wrappedJSObject;
  let cfg = null;
  try { cfg = JSON.parse(sessionStorage.getItem("__fmScreen") || "null"); } catch (e) {}

  function def(obj, prop, fn) {
    try {
      Object.defineProperty(obj, prop, {
        configurable: true,
        get: exportFunction(fn, window),
      });
    } catch (e) {}
  }

  let patched = false;
  function patch() {
    if (patched || !cfg || !cfg.on) return;
    patched = true;
    const S = page.Screen.prototype;
    def(S, "width", () => cfg.w);
    def(S, "height", () => cfg.h);
    def(S, "availWidth", () => cfg.w);
    def(S, "availHeight", () => cfg.ah);
    def(S, "colorDepth", () => 24);
    def(page, "devicePixelRatio", () => cfg.dpr);
    def(page, "outerWidth", () => cfg.w);
    def(page, "outerHeight", () => cfg.ah);
    def(page.Navigator.prototype, "maxTouchPoints", () => 0);

    const T = "(min-width: 0px)", F = "(max-width: 0px)";
    const rewrite = (q) => String(q)
      .replace(/\(\s*(any-)?pointer\s*:\s*fine\s*\)/gi, T)
      .replace(/\(\s*(any-)?pointer\s*:\s*(coarse|none)\s*\)/gi, F)
      .replace(/\(\s*(any-)?hover\s*:\s*hover\s*\)/gi, T)
      .replace(/\(\s*(any-)?hover\s*:\s*none\s*\)/gi, F);
    const realMM = page.matchMedia;
    page.matchMedia = exportFunction((q) => realMM.call(page, rewrite(q)), window);
    fixViewport();
  }

  function vp() { return "width=" + cfg.w + (cfg.scrolled ? ", initial-scale=1" : "") + ", minimum-scale=0.05, maximum-scale=10, user-scalable=yes"; }
  function fixViewport() {
    if (!cfg || !cfg.on || !document.documentElement) return;
    const ms = document.querySelectorAll('meta[name="viewport" i]');
    if (ms.length) { ms.forEach((m) => { if (m.content !== vp()) m.content = vp(); }); return; }
    const m = document.createElement("meta");
    m.name = "viewport"; m.content = vp();
    (document.head || document.documentElement).appendChild(m);
  }
  new MutationObserver(fixViewport).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ["content"] });

  patch();

  // ---- Talk to the app ----
  const port = browser.runtime.connectNative("firmament");

  // YouTube changes videos with History API calls rather than full page loads.
  // Report those same-document URL changes over this existing native port.
  let lastReportedUrl = window.location.href;
  function reportUrl() {
    try {
      const current = window.location.href;
      if (current && current !== lastReportedUrl) {
        lastReportedUrl = current;
        port.postMessage({ type: "url", url: current });
      }
    } catch (e) {}
  }
  window.addEventListener("popstate", reportUrl, true);
  window.addEventListener("hashchange", reportUrl, true);
  try {
    const history = page.history;
    ["pushState", "replaceState"].forEach((name) => {
      const original = history[name];
      if (typeof original !== "function") return;
      const wrapped = exportFunction(function () {
        const result = original.apply(this, arguments);
        reportUrl();
        return result;
      }, window);
      Object.defineProperty(history, name, {
        configurable: true,
        writable: true,
        value: wrapped
      });
    });
  } catch (e) {}
  port.onMessage.addListener((m) => {
    if (m.type === "config") {
      const changed = JSON.stringify(m) !== JSON.stringify(cfg);
      cfg = m;
      try { sessionStorage.setItem("__fmScreen", JSON.stringify(m)); } catch (e) {}
      if (changed) { patched = false; patch(); }
    } else if (m.type === "pip") {
      // Pop-out player: the main video fills the page while the app is in picture-in-picture.
      let st = document.getElementById("__fmPipCss");
      document.querySelectorAll("[data-fm-pip]").forEach((v) => v.removeAttribute("data-fm-pip"));
      if (!m.on) { if (st) st.remove(); return; }
      const vids = [...document.querySelectorAll("video")].filter((v) => v.readyState > 0);
      const v = vids.find((x) => !x.paused) || vids.sort((a, b) => b.clientWidth * b.clientHeight - a.clientWidth * a.clientHeight)[0];
      if (!v) return;
      v.setAttribute("data-fm-pip", "1");
      if (!st) { st = document.createElement("style"); st.id = "__fmPipCss"; document.documentElement.appendChild(st); }
      st.textContent = "video[data-fm-pip]{position:fixed!important;left:0!important;top:0!important;width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;z-index:2147483647!important;background:#000!important;object-fit:contain!important;transform:none!important;margin:0!important}html,body{overflow:hidden!important}";
    } else if (m.type === "volume") {
      // The tab's speaker button: volume and mute for every video and audio on the page, now and later.
      const apply = () => document.querySelectorAll("video, audio").forEach((el) => { try { el.volume = m.v; el.muted = m.muted; } catch (e) {} });
      apply();
      if (!window.__fmVolObs) { window.__fmVolObs = new MutationObserver(() => apply()); window.__fmVolObs.observe(document.documentElement, { childList: true, subtree: true }); }
      else { window.__fmVolObs.disconnect(); window.__fmVolObs = new MutationObserver(() => apply()); window.__fmVolObs.observe(document.documentElement, { childList: true, subtree: true }); }
    } else if (m.type === "dom") {
      port.postMessage({ type: "dom", html: document.documentElement.outerHTML });
    } else if (m.type === "live") {
      if (/css/.test(m.mime) || /\.css(\?|$)/.test(m.url)) {
        let st = document.getElementById("__fmLiveCss");
        if (!st) { st = document.createElement("style"); st.id = "__fmLiveCss"; document.documentElement.appendChild(st); }
        st.textContent = m.text;
      } else if (/javascript/.test(m.mime) || /\.js(\?|$)/.test(m.url)) {
        const s = document.createElement("script"); s.textContent = m.text; document.documentElement.appendChild(s); s.remove();
      } else {
        document.open(); document.write(m.text); document.close();
      }
    } else if (m.type === "inspect") {
      if (window.__fmEruda) {
        eruda.destroy(); window.__fmEruda = false;
        const c = document.getElementById("__fmEruda"); if (c) c.remove();
      } else {
        const c = document.createElement("div");
        c.id = "__fmEruda"; c.style.zoom = String(m.zoom || 1);
        document.documentElement.appendChild(c);
        eruda.init({ container: c }); eruda.show(); window.__fmEruda = true;
      }
    }
  });
})();
