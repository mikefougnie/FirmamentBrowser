// Firmament password helper (Blink tabs). Reports login forms and submitted logins to the
// browser through a WebMessageListener (the browser learns the real origin itself), and fills
// a login only when the browser sends one after the user taps the key button.
(function () {
  if (window.__fmPw || !window.FirmamentPw) return; window.__fmPw = 1;
  var port = window.FirmamentPw;
  function vis(el) { return !!(el.offsetWidth || el.offsetHeight || el.getClientRects().length); }
  function pwFields() { return [].filter.call(document.querySelectorAll('input[type=password]'), function (i) { return vis(i) && !i.disabled; }); }
  function userFor(p) {
    var scope = p.form || document, ins = [].slice.call(scope.querySelectorAll('input')), idx = ins.indexOf(p);
    for (var i = idx - 1; i >= 0; i--) {
      var t = (ins[i].type || 'text').toLowerCase();
      if ((t === 'text' || t === 'email' || t === 'tel') && vis(ins[i]) && !ins[i].disabled) return ins[i];
    }
    return scope.querySelector('input[autocomplete~=username],input[type=email],input[name*=user i],input[name*=login i],input[name*=email i]');
  }
  var announced = false, pending = null;
  function scan() { pending = null; if (!announced && pwFields().length) { announced = true; port.postMessage(JSON.stringify({ t: 'form' })); } }
  function later() { if (!pending) pending = setTimeout(scan, 400); }
  var lastSent = '';
  function capture() {
    var p = pwFields().filter(function (x) { return x.value; }); if (!p.length) return;
    var u = userFor(p[0]);
    // Sign-up / change-password forms: the last filled field holds the new password.
    var msg = JSON.stringify({ t: 'submit', u: u ? u.value : '', p: p[p.length - 1].value });
    if (msg === lastSent) return; lastSent = msg; port.postMessage(msg);
  }
  document.addEventListener('submit', capture, true);
  document.addEventListener('click', function (e) {
    var b = e.target && e.target.closest && e.target.closest('button,input[type=submit],input[type=image],[role=button],a');
    if (b && pwFields().some(function (x) { return x.value; })) setTimeout(capture, 0);
  }, true);
  document.addEventListener('keydown', function (e) { if (e.key === 'Enter' && e.target && e.target.type === 'password') capture(); }, true);
  window.addEventListener('pagehide', capture);
  port.onmessage = function (ev) {
    var d; try { d = JSON.parse(ev.data); } catch (e) { return; }
    if (d.t !== 'fill') return;
    var p = pwFields()[0]; if (!p) return;
    var u = userFor(p), setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
    function set(el, v) { el.focus(); setter.call(el, v); el.dispatchEvent(new Event('input', { bubbles: true })); el.dispatchEvent(new Event('change', { bubbles: true })); }
    if (u && d.u) set(u, d.u);
    set(p, d.p); p.blur();
  };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', scan); else scan();
  try { new MutationObserver(later).observe(document.documentElement, { childList: true, subtree: true }); } catch (e) {}
})();
