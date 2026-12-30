// Downloads a page builds in memory (blob: links, e.g. files made by Claude): the file is read here and
// handed to the app as a data: address, which Firmament saves. Only links with a download attribute.
(function () {
  if (window.__fmBlobDl) return;
  window.__fmBlobDl = 1;
  document.addEventListener('click', function (e) {
    if (!window.FmBlob) return;
    var t = e.target;
    var a = t && t.closest ? t.closest('a[download]') : null;
    if (!a) return;
    var href = a.href || '';
    if (href.indexOf('blob:') !== 0) return;
    e.preventDefault();
    e.stopPropagation();
    // Start reading now, at the click: some pages revoke the blob address right after clicking.
    var name = a.getAttribute('download') || 'download';
    fetch(href).then(function (r) { return r.blob(); }).then(function (b) {
      var fr = new FileReader();
      fr.onload = function () {
        try { FmBlob.save(String(fr.result), name, b.type || ''); } catch (err) {}
      };
      fr.readAsDataURL(b);
    }).catch(function () {});
  }, true);
})();
