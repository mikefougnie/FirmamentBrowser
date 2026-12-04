// Runs inside the page being audited, after axe-core is loaded. Leaves the result in window.__fmAudit.
axe.run(document, { resultTypes: ['violations', 'incomplete'] }).then(function (r) {
  var nav = (performance.getEntriesByType('navigation') || [])[0] || {};
  var res = performance.getEntriesByType('resource') || [];
  var size = function (e) { return e.transferSize || e.encodedBodySize || 0; };
  var byType = {};
  res.forEach(function (e) { var t = e.initiatorType || 'other'; byType[t] = byType[t] || { n: 0, bytes: 0 }; byType[t].n++; byType[t].bytes += size(e); });
  var fcp = (performance.getEntriesByName('first-contentful-paint') || [])[0];
  var imgs = [].slice.call(document.images);
  var perf = {
    ttfb: Math.round(nav.responseStart || 0), dcl: Math.round(nav.domContentLoadedEventEnd || 0), load: Math.round(nav.loadEventEnd || 0),
    fcp: fcp ? Math.round(fcp.startTime) : 0, requests: res.length + 1,
    bytes: res.reduce(function (s, e) { return s + size(e); }, 0) + (nav.transferSize || nav.encodedBodySize || 0),
    html: nav.transferSize || nav.encodedBodySize || 0, byType: byType,
    big: res.filter(function (e) { return size(e) > 150000; }).sort(function (a, b) { return size(b) - size(a); }).slice(0, 8).map(function (e) { return { url: e.name, size: size(e), type: e.initiatorType }; }),
    oversized: imgs.filter(function (i) { return i.naturalWidth > 0 && i.clientWidth > 0 && i.naturalWidth > i.clientWidth * (window.devicePixelRatio || 1) * 1.6; })
      .slice(0, 8).map(function (i) { return { url: i.currentSrc || i.src, natural: i.naturalWidth + '×' + i.naturalHeight, shown: i.clientWidth + '×' + i.clientHeight }; }),
    noLazy: imgs.filter(function (i) { return i.getBoundingClientRect().top > innerHeight * 1.5 && i.loading !== 'lazy'; }).length,
    dom: document.getElementsByTagName('*').length
  };
  window.__fmAudit = JSON.stringify({
    url: location.href, title: document.title, when: Date.now(),
    violations: r.violations.map(function (v) {
      return { id: v.id, impact: v.impact, help: v.help, helpUrl: v.helpUrl, description: v.description, tags: v.tags.filter(function (t) { return /^wcag/.test(t); }),
        nodes: v.nodes.slice(0, 8).map(function (n) { return { target: [].concat(n.target).join(' '), html: (n.html || '').slice(0, 300), summary: n.failureSummary || '' }; }), count: v.nodes.length };
    }),
    incomplete: r.incomplete.length, passes: (r.passes || []).length, perf: perf
  });
}).catch(function (e) { window.__fmAudit = JSON.stringify({ error: String(e && e.message || e) }); });
