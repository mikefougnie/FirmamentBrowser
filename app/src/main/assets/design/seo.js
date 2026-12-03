// Social & SEO: how a page looks in search and when shared, with a checklist; sitemap and robots.txt.

tool('seo', 'Social & SEO', function (m) {
  var cur = load('seo.tab', 'preview');
  var host = el('div');
  function head() { return tabs([['preview', 'Preview & checks'], ['sitemap', 'Sitemap'], ['robots', 'robots.txt']], cur, show); }
  function show(id) { cur = id; save('seo.tab', id); m.replaceChild(head(), m.firstChild); host.innerHTML = ''; SEO[id](host); }
  m.appendChild(head()); m.appendChild(host); SEO[cur](host);
});

var SEO = {};
function pageUrlDefault() { var u = ''; try { u = Fm.browserUrl(); } catch (e) {} return /^https?:/.test(u) ? u : load('seo.url', ''); }
function urlRow(onGo, label) {
  var i = el('input', { type: 'url', value: pageUrlDefault(), placeholder: 'https://example.com', style: { flex: '1', minWidth: '0' } });
  var b = el('button', { onclick: function () { var u = i.value.trim(); if (!u) return; if (!/^https?:\/\//.test(u)) u = 'https://' + u; i.value = u; save('seo.url', u); onGo(u); } }, label || 'Check');
  i.onkeydown = function (e) { if (e.key === 'Enter') b.onclick(); };
  return el('div', { className: 'row', style: { marginBottom: '10px' } }, [i, b]);
}
function parseHtml(html) { return new DOMParser().parseFromString(html, 'text/html'); }
function meta(d, key) {
  var n = d.querySelector('meta[property="' + key + '"]') || d.querySelector('meta[name="' + key + '"]');
  return n ? (n.getAttribute('content') || '').trim() : '';
}
function abs(u, base) { try { return new URL(u, base).href; } catch (e) { return u; } }

SEO.preview = function (h) {
  var out = el('div');
  h.appendChild(card('Page', [el('div', { className: 'muted', style: { marginBottom: '8px' } }, 'See how a page appears in Google and when shared on Facebook, X and messaging apps, and what to fix. Works with sites on this phone\'s server too.'),
    urlRow(go)]));
  h.appendChild(out);
  function go(u) {
    out.innerHTML = '<div class="muted">Loading…</div>';
    call('fetchUrl', [u, 'GET'], function (r) {
      if (!r.status) { out.innerHTML = ''; out.appendChild(card('Couldn\'t load', [el('div', { className: 'bad' }, r.error || 'No answer')])); return; }
      show(r.url, r.body, r.status);
    });
  }
  function show(url, html, status) {
    var d = parseHtml(html), host = new URL(url).hostname;
    var title = (d.querySelector('title') || {}).textContent || '';
    title = title.trim();
    var desc = meta(d, 'description');
    var ogT = meta(d, 'og:title') || title, ogD = meta(d, 'og:description') || desc, ogI = meta(d, 'og:image');
    var twC = meta(d, 'twitter:card'), twI = meta(d, 'twitter:image') || ogI, twT = meta(d, 'twitter:title') || ogT, twD = meta(d, 'twitter:description') || ogD;
    var site = meta(d, 'og:site_name') || host;
    var icon = d.querySelector('link[rel~="icon"]'); icon = icon ? abs(icon.getAttribute('href'), url) : abs('/favicon.ico', url);
    out.innerHTML = '';
    // Google
    var path = new URL(url).pathname.split('/').filter(Boolean);
    out.appendChild(card('Google search result', [el('div', { style: { background: '#fff', color: '#202124', borderRadius: '8px', padding: '12px', fontFamily: 'Arial, sans-serif' } }, [
      el('div', { className: 'row', style: { gap: '8px', flexWrap: 'nowrap' } }, [el('img', { src: icon, style: { width: '26px', height: '26px', borderRadius: '50%', background: '#f1f3f4', padding: '4px', boxSizing: 'border-box' } }),
        el('div', { style: { minWidth: '0' } }, [el('div', { style: { fontSize: '14px' } }, site), el('div', { style: { fontSize: '12px', color: '#4d5156', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' } }, url.split('/')[0] + '//' + host + (path.length ? ' › ' + path.join(' › ') : ''))])]),
      el('div', { style: { color: '#1a0dab', fontSize: '19px', margin: '6px 0 3px', lineHeight: '1.3' } }, cut(title || url, 60)),
      el('div', { style: { fontSize: '14px', color: '#4d5156', lineHeight: '1.45' } }, cut(desc || 'Google will pick some text from the page because there is no description.', 158))])]));
    // Facebook / LinkedIn / messaging
    out.appendChild(card('Facebook, LinkedIn, WhatsApp', [el('div', { style: { border: '1px solid #dadde1', borderRadius: '8px', overflow: 'hidden', background: '#f0f2f5', color: '#050505', fontFamily: 'Helvetica, Arial, sans-serif' } }, [
      ogI ? el('img', { src: abs(ogI, url), style: { width: '100%', aspectRatio: '1.91', objectFit: 'cover', display: 'block', background: '#ddd' } }) : el('div', { style: { aspectRatio: '1.91', display: 'flex', alignItems: 'center', justifyContent: 'center', color: '#65676b', fontSize: '13px', background: '#e4e6eb' } }, 'No image (og:image)'),
      el('div', { style: { padding: '10px 12px' } }, [el('div', { style: { fontSize: '12px', color: '#65676b', textTransform: 'uppercase' } }, host), el('div', { style: { fontWeight: '600', fontSize: '16px', margin: '3px 0' } }, cut(ogT, 88)), el('div', { style: { fontSize: '14px', color: '#65676b' } }, cut(ogD, 110))])])]));
    // X
    var large = twC === 'summary_large_image' || (!twC && twI);
    out.appendChild(card('X (Twitter)', [el('div', { style: { border: '1px solid #cfd9de', borderRadius: '16px', overflow: 'hidden', background: '#fff', color: '#0f1419', fontFamily: 'system-ui, sans-serif', display: large ? 'block' : 'flex' } }, [
      twI ? el('img', { src: abs(twI, url), style: large ? { width: '100%', aspectRatio: '1.91', objectFit: 'cover', display: 'block' } : { width: '110px', height: '110px', objectFit: 'cover', flex: 'none' } }) : null,
      el('div', { style: { padding: '10px 12px', minWidth: '0' } }, [el('div', { style: { fontSize: '13px', color: '#536471' } }, host), el('div', { style: { fontSize: '15px' } }, cut(twT, 70)), large ? null : el('div', { style: { fontSize: '14px', color: '#536471' } }, cut(twD, 100))])])]));
    // Checks
    var c = [];
    function chk(ok, level, text) { c.push([ok ? 'ok' : level, text]); }
    chk(status < 400, 'bad', 'Page answers HTTP ' + status);
    chk(title.length >= 10 && title.length <= 60, title ? 'warn' : 'bad', title ? 'Title is ' + title.length + ' characters (aim for 10 to 60)' : 'No <title>');
    chk(desc.length >= 50 && desc.length <= 160, desc ? 'warn' : 'bad', desc ? 'Description is ' + desc.length + ' characters (aim for 50 to 160)' : 'No meta description');
    var h1 = d.querySelectorAll('h1').length; chk(h1 === 1, 'warn', h1 + ' <h1> heading' + (h1 === 1 ? '' : 's') + ' (one is best)');
    chk(!!d.documentElement.getAttribute('lang'), 'warn', d.documentElement.getAttribute('lang') ? 'Language set: ' + d.documentElement.getAttribute('lang') : 'No lang on <html>');
    chk(!!d.querySelector('meta[name="viewport"]'), 'bad', d.querySelector('meta[name="viewport"]') ? 'Mobile viewport set' : 'No viewport tag: the page won\'t fit phones');
    var canon = d.querySelector('link[rel="canonical"]'); chk(!!canon, 'warn', canon ? 'Canonical: ' + canon.getAttribute('href') : 'No canonical link');
    var robots = meta(d, 'robots'); chk(!/noindex/i.test(robots), 'bad', /noindex/i.test(robots) ? 'robots says noindex: search engines will leave this page out' : 'Search engines may index it');
    chk(!!meta(d, 'og:title'), 'warn', meta(d, 'og:title') ? 'og:title set' : 'No og:title (shares use the page title)');
    chk(!!meta(d, 'og:description'), 'warn', meta(d, 'og:description') ? 'og:description set' : 'No og:description');
    chk(!!ogI, 'warn', ogI ? 'og:image set' : 'No og:image: shares have no picture');
    chk(!!twC, 'warn', twC ? 'twitter:card: ' + twC : 'No twitter:card');
    var imgs = d.querySelectorAll('img'), noAlt = [].filter.call(imgs, function (i) { return !i.hasAttribute('alt'); }).length;
    chk(noAlt === 0, 'warn', noAlt ? noAlt + ' of ' + imgs.length + ' images have no alt text' : 'All ' + imgs.length + ' images have alt text');
    chk(!!d.querySelector('link[rel~="icon"]'), 'warn', d.querySelector('link[rel~="icon"]') ? 'Favicon linked' : 'No favicon link (try the Favicon maker)');
    chk(!!d.querySelector('script[type="application/ld+json"]'), 'warn', d.querySelector('script[type="application/ld+json"]') ? 'Structured data (JSON-LD) found' : 'No structured data (JSON-LD)');
    var bad = c.filter(function (x) { return x[0] !== 'ok'; }).length;
    out.appendChild(card('Checklist · ' + (c.length - bad) + ' of ' + c.length + ' good', [el('div', { className: 'list' }, c.map(function (x) {
      return el('div', {}, [el('span', { className: 'fa ' + x[0], style: { marginRight: '8px' } }, G(x[0] === 'ok' ? 'f00c' : x[0] === 'bad' ? 'f057' : 'f071')), x[1]]);
    }))]));
    // Suggested tags
    var tags = '<title>' + (title || 'Page title') + '</title>\n<meta name="description" content="' + (desc || 'A sentence or two about this page.') + '">\n' +
      '<link rel="canonical" href="' + url + '">\n<meta property="og:type" content="website">\n<meta property="og:site_name" content="' + site + '">\n' +
      '<meta property="og:title" content="' + ogT + '">\n<meta property="og:description" content="' + (ogD || desc) + '">\n<meta property="og:url" content="' + url + '">\n' +
      '<meta property="og:image" content="' + (ogI ? abs(ogI, url) : new URL(url).origin + '/share.jpg') + '">\n<meta name="twitter:card" content="summary_large_image">';
    var cb = codeBox(function () { return tags; }); cb.set(tags.replace(/"/g, '"'));
    out.appendChild(card('Tags to paste in <head>', [el('div', { className: 'muted', style: { marginBottom: '6px' } }, 'Filled in from what the page has now. Edit the text, then paste. Share images look best at 1200 × 630.'), cb]));
  }
  function cut(s, n) { s = (s || '').replace(/\s+/g, ' ').trim(); return s.length > n ? s.slice(0, n - 1).trim() + '…' : s; }
  var u = pageUrlDefault(); if (u) go(u);
};

SEO.sitemap = function (h) {
  var max = range('Pages, at most', 10, 500, load('seo.smMax', 100), 10, '', function (v) { save('seo.smMax', v); });
  var log = el('div', { className: 'muted', style: { margin: '6px 0' } });
  var code = codeBox(function () { return xml; }), xml = '';
  var saveRow = el('div');
  h.appendChild(card('Make a sitemap', [el('div', { className: 'muted', style: { marginBottom: '8px' } }, 'Follows links from a page and lists every page of the site it finds, as sitemap.xml for search engines.'), urlRow(crawl, 'Start'), max.row, log]));
  h.appendChild(saveRow); h.appendChild(code);
  function crawl(start) {
    var origin = new URL(start).origin, seen = {}, queue = [start.split('#')[0]], pages = [], active = 0, limit = +max.input.value;
    seen[queue[0]] = 1;
    function next() {
      while (active < 4 && queue.length && pages.length + active < limit) {
        var u = queue.shift(); active++;
        call('fetchUrl', [u, 'GET'], (function (u) { return function (r) { active--; got(u, r); next(); }; })(u), function () { active--; next(); });
      }
      log.textContent = 'Found ' + pages.length + ' page' + (pages.length === 1 ? '' : 's') + (queue.length && pages.length < limit ? ', ' + queue.length + ' to check…' : '');
      if (!active && (!queue.length || pages.length >= limit)) done();
    }
    function got(u, r) {
      if (!r.status || r.status >= 400 || !/html/i.test(r.type || '')) return;
      var final = r.url.split('#')[0]; if (new URL(final).origin !== origin) return;
      var d = parseHtml(r.body);
      if (/noindex/i.test(meta(d, 'robots'))) return;
      if (pages.indexOf(final) < 0) pages.push(final);
      d.querySelectorAll('a[href]').forEach(function (a) {
        var l = abs(a.getAttribute('href'), final).split('#')[0];
        if (l.indexOf(origin) !== 0 || seen[l] || /\.(jpe?g|png|gif|webp|svg|pdf|zip|mp4|mp3|css|js|xml|ico)(\?|$)/i.test(l) || /^mailto:|^tel:/.test(l)) return;
        seen[l] = 1; queue.push(l);
      });
    }
    function done() {
      var day = new Date().toISOString().slice(0, 10);
      xml = '<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n' +
        pages.sort().map(function (p) { return '  <url><loc>' + p.replace(/&/g, '&amp;') + '</loc><lastmod>' + day + '</lastmod></url>'; }).join('\n') + '\n</urlset>\n';
      code.set(xml); log.textContent = 'Done: ' + pages.length + ' pages.';
      saveRow.innerHTML = ''; saveRow.appendChild(saveFileMenu('sitemap.xml', utf8(xml), ''));
    }
    next();
  }
};

SEO.robots = function (h) {
  var st = load('seo.robots', { block: '/admin/\n/private/', sitemap: '', ai: false, all: false });
  var code = codeBox(function () { return text(); });
  var blk = el('textarea', { value: st.block, style: { minHeight: '80px' }, oninput: function () { st.block = blk.value; upd(); } });
  var sm = el('input', { type: 'url', value: st.sitemap, placeholder: 'https://example.com/sitemap.xml', oninput: function () { st.sitemap = sm.value; upd(); } });
  var ai = el('label', { className: 'row muted' }, [el('input', { type: 'checkbox', checked: st.ai, onchange: function (e) { st.ai = e.target.checked; upd(); } }), ' Ask AI crawlers not to use the site']);
  var all = el('label', { className: 'row muted' }, [el('input', { type: 'checkbox', checked: st.all, onchange: function (e) { st.all = e.target.checked; upd(); } }), ' Keep the whole site out of search engines']);
  var saveRow = el('div');
  function text() {
    var lines = ['User-agent: *'];
    if (st.all) lines.push('Disallow: /');
    else { var b = st.block.split('\n').map(function (s) { return s.trim(); }).filter(Boolean); if (!b.length) lines.push('Disallow:'); b.forEach(function (p) { lines.push('Disallow: ' + (p[0] === '/' ? p : '/' + p)); }); }
    if (st.ai) ['GPTBot', 'ChatGPT-User', 'CCBot', 'Google-Extended', 'ClaudeBot', 'anthropic-ai', 'PerplexityBot', 'Bytespider', 'Applebot-Extended', 'meta-externalagent'].forEach(function (b) { lines.push('', 'User-agent: ' + b, 'Disallow: /'); });
    if (st.sitemap.trim()) lines.push('', 'Sitemap: ' + st.sitemap.trim());
    return lines.join('\n') + '\n';
  }
  function upd() { save('seo.robots', st); code.set(text()); saveRow.innerHTML = ''; saveRow.appendChild(saveFileMenu('robots.txt', utf8(text()), '')); }
  h.appendChild(card('Rules', [el('div', { className: 'muted', style: { marginBottom: '6px' } }, 'Folders search engines shouldn\'t crawl, one per line:'), blk, all, ai]));
  h.appendChild(card('Sitemap', [sm]));
  h.appendChild(saveRow); h.appendChild(code); upd();
};
