// Downloads a page builds in memory (blob: links, e.g. files made by Claude): the file is read here and
// handed to the app as a data: address, which Firmament saves.
// window.__fmBlobSave(href, name) is also called by the app when a blob: download arrives without a click.
(function () {
  if (window.__fmBlobDl) return;
  window.__fmBlobDl = 1;
  window.__fmBlobSave = function (href, name) {
    if (!window.FmBlob || !href || href.indexOf('blob:') !== 0) return false;
    // Start reading now, at the click: some pages revoke the blob address right after clicking.
    fetch(href).then(function (r) { return r.blob(); }).then(function (b) {
      var fr = new FileReader();
      fr.onload = function () {
        try { FmBlob.save(String(fr.result), name || '', b.type || ''); } catch (err) {}
      };
      fr.readAsDataURL(b);
    }).catch(function () {});
    return true;
  };
  document.addEventListener('click', function (e) {
    if (!window.FmBlob) return;
    var t = e.target;
    var a = t && t.closest ? t.closest('a[download]') : null;
    if (!a) return;
    var href = a.href || '';
    if (href.indexOf('blob:') !== 0) return;
    e.preventDefault();
    e.stopPropagation();
    window.__fmBlobSave(href, a.getAttribute('download') || '');
  }, true);
})();
