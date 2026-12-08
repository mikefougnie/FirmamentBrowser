// Page helpers for the Claude connector. Installed on demand as window.__fmAgent.
// Every interactive element gets a stable ref (data-fm-ref) so Claude can say "click ref_12".
(function () {
  if (window.__fmAgent) return;
  var next = 1;
  function ref(el) {
    var r = el.getAttribute('data-fm-ref');
    if (!r) { r = 'ref_' + (next++); el.setAttribute('data-fm-ref', r); }
    return r;
  }
  function byRef(r) { return document.querySelector('[data-fm-ref="' + r + '"]'); }
  function visible(el) {
    var s = getComputedStyle(el);
    if (s.display === 'none' || s.visibility === 'hidden' || +s.opacity === 0) return false;
    var b = el.getBoundingClientRect();
    return b.width > 0 && b.height > 0;
  }
  function inView(el) {
    var b = el.getBoundingClientRect(), vv = window.visualViewport || { width: innerWidth, height: innerHeight, offsetTop: 0, offsetLeft: 0 };
    return b.bottom > vv.offsetTop && b.top < vv.offsetTop + vv.height && b.right > vv.offsetLeft && b.left < vv.offsetLeft + vv.width;
  }
  function name(el) {
    var n = el.getAttribute('aria-label') || el.getAttribute('alt') || el.getAttribute('title') || '';
    if (!n && el.id) { var l = document.querySelector('label[for="' + CSS.escape(el.id) + '"]'); if (l) n = l.innerText || l.textContent || ''; }
    if (!n && el.closest('label')) n = el.closest('label').innerText || el.closest('label').textContent || '';
    if (!n) n = el.getAttribute('placeholder') || '';
    if (!n && !/^(INPUT|SELECT|TEXTAREA)$/.test(el.tagName)) n = el.innerText || el.textContent || '';
    return n.replace(/\s+/g, ' ').trim().slice(0, 120);
  }
  function role(el) {
    var r = el.getAttribute('role'); if (r) return r;
    var t = el.tagName.toLowerCase();
    if (t === 'a') return 'link';
    if (t === 'input') return 'input[' + (el.type || 'text') + ']';
    if (t === 'select') return 'select';
    if (t === 'textarea') return 'textarea';
    if (/^h[1-6]$/.test(t)) return 'heading ' + t;
    if (el.isContentEditable) return 'editable';
    return t;
  }
  var INTERACTIVE = 'a[href],button,input:not([type=hidden]),select,textarea,summary,[role=button],[role=link],[role=tab],' +
    '[role=menuitem],[role=checkbox],[role=radio],[role=switch],[role=combobox],[role=textbox],[contenteditable=""],[contenteditable=true],[onclick],[tabindex]:not([tabindex="-1"])';
  function sensitive(el) {
    var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
    return el.type === 'password' || /cc-|card|cvc|cvv|current-password|new-password|one-time-code/.test(ac) ||
      /card.?number|cvv|cvc|ssn|security.?code/i.test(el.name || '');
  }
  function value(el) {
    if (sensitive(el)) return el.value ? '«hidden»' : '';
    if (el.type === 'checkbox' || el.type === 'radio') return el.checked ? 'checked' : 'unchecked';
    if (el.tagName === 'SELECT') return Array.prototype.map.call(el.options, function (o) { return (o.selected ? '*' : '') + o.text.trim(); }).join(' | ');
    return (el.value || '').slice(0, 200);
  }

  function readPage(filter) {
    var out = [], els = document.querySelectorAll(filter === 'all' ? INTERACTIVE + ',h1,h2,h3,h4,p,li,td,th,img[alt]' : INTERACTIVE);
    for (var i = 0; i < els.length && out.length < 600; i++) {
      var el = els[i];
      if (!visible(el)) continue;
      if (filter === 'viewport' && !inView(el)) continue;
      var r = role(el), n = name(el), v = /^(INPUT|SELECT|TEXTAREA)$/.test(el.tagName) ? value(el) : '';
      if (!n && !v && /^(p|li|td|th|div|span)$/.test(r)) continue;
      out.push(ref(el) + ' ' + r + (n ? ' "' + n + '"' : '') + (v ? ' value=' + JSON.stringify(v) : '') +
        (el.disabled ? ' (disabled)' : '') + (el.tagName === 'A' ? ' -> ' + el.getAttribute('href').slice(0, 100) : ''));
    }
    return out.join('\n');
  }

  function point(el) {
    el.scrollIntoView({ block: 'center', inline: 'center' });
    var b = el.getBoundingClientRect(), vv = window.visualViewport || { width: innerWidth, offsetLeft: 0, offsetTop: 0 };
    return { x: b.left + b.width / 2 - vv.offsetLeft, y: b.top + b.height / 2 - vv.offsetTop, vw: vv.width };
  }

  // Does acting on this element look consequential (submit, buy, send, delete, sign in…)?
  function risky(el, kind) {
    if (kind === 'type' && sensitive(el)) return 'entering a password or payment detail';
    var txt = (name(el) + ' ' + (el.value || '') + ' ' + (el.getAttribute('formaction') || '')).toLowerCase();
    if (kind === 'submit') return 'submitting a form';
    if (el.type === 'submit' || (el.tagName === 'BUTTON' && el.form && (el.type || 'submit') === 'submit')) return 'submitting a form';
    if (/\b(buy|pay|purchase|order|checkout|place order|subscribe|donate|send|post|publish|delete|remove|confirm|transfer|sign up|log ?in|sign in|submit)\b/.test(txt))
      return 'clicking "' + name(el).slice(0, 60) + '"';
    return '';
  }

  function setValue(el, text) {
    el.focus();
    if (el.isContentEditable) { document.execCommand('selectAll'); document.execCommand('insertText', false, text); return; }
    var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : el.tagName === 'SELECT' ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
    var setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
    setter.call(el, text);
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
  }
  function formInput(el, v) {
    if (el.type === 'checkbox' || el.type === 'radio') {
      var want = v === true || v === 'true' || v === 'checked' || v === 'on';
      if (el.checked !== want) el.click();
      return;
    }
    if (el.tagName === 'SELECT') {
      for (var i = 0; i < el.options.length; i++) {
        var o = el.options[i];
        if (o.value === v || o.text.trim() === v) { setValue(el, o.value); return; }
      }
      throw new Error('No option "' + v + '"');
    }
    setValue(el, String(v));
  }

  window.__fmAgent = {
    readPage: readPage, byRef: byRef, point: point, risky: risky, setValue: setValue, formInput: formInput,
    secret: function (el) { return !!el && sensitive(el); },
    text: function () { return (document.body ? document.body.innerText : '').slice(0, 60000); }
  };
})();
