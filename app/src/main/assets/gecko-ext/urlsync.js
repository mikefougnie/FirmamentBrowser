// Report same-document URL changes (YouTube and other single-page apps) to the
// Android host. GeckoView's native location callback does not reliably cover
// History API changes, so observe pushState/replaceState and history traversal here.
(function () {
  let port = null;
  let lastUrl = "";

  function reportUrl() {
    try {
      const current = window.location.href;
      if (current && current !== lastUrl) {
        lastUrl = current;
        if (port) port.postMessage({ type: "url", url: current });
      }
    } catch (e) {}
  }

  window.addEventListener("popstate", reportUrl, true);
  window.addEventListener("hashchange", reportUrl, true);
  window.addEventListener("pageshow", reportUrl, true);

  // Patch the page's own History object through Gecko's Xray/exportFunction
  // bridge so calls made by site scripts are observed without changing behavior.
  try {
    const page = window.wrappedJSObject;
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

  port = browser.runtime.connectNative("firmament");
  port.onMessage.addListener(() => {});
  reportUrl();
})();
