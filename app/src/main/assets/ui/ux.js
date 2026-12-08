// Phần tử giao diện 447, 452, 451, 453 đã chuyển thành hàm nhận phần tử gốc (không dùng document.currentScript).
(function () {
  var RM = function () { return window.matchMedia('(prefers-reduced-motion: reduce)').matches; };
  var esc = function (s) { return String(s).replace(/[&<>"]/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]; }); };
  var uidOf = function () { return 'ux' + Math.random().toString(36).slice(2, 8); };
  var hueOf = function (s) { var h = 0; for (var i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) % 360; return h; };

  // ---- 447: công tắc sáng/tối ----
  window.mountTheme447 = function (root, opts) {
    var b = root.querySelector('.u447-b');
    b.setAttribute('aria-checked', String(!!opts.initial));
    b.addEventListener('click', function () {
      var on = b.getAttribute('aria-checked') !== 'true';
      b.setAttribute('aria-checked', String(on));
      opts.onChange(on);
    });
  };

  // ---- 452: ô nhập AI ----
  window.mountPrompt452 = function (root, opts) {
    var q = function (s) { return root.querySelector(s); };
    var box = q('.u452-box'), ta = q('.u452-ta'), send = q('.u452-send'), live = q('.u452-live');
    var LH = 24, MAX = 4 * 24, gen = false;
    var T = { send: 'Gửi', stop: 'Dừng trả lời', gen: 'Đang trả lời', done: 'Đã trả lời' };
    function grow() {
      var h0 = ta.offsetHeight;
      ta.style.transition = 'none';
      ta.style.height = '0px';
      var sh = ta.scrollHeight, h = Math.max(LH, Math.min(MAX, sh));
      ta.style.height = h0 + 'px';
      void ta.offsetHeight;
      ta.style.transition = '';
      ta.style.height = h + 'px';
      ta.style.overflowY = sh > MAX ? 'auto' : 'hidden';
    }
    function sync() {
      var can = !!ta.value.trim();
      send.setAttribute('aria-disabled', gen || can ? 'false' : 'true');
      send.setAttribute('aria-label', gen ? T.stop : T.send);
    }
    function fly(text) {
      if (RM()) return;
      var f = document.createElement('div');
      f.className = 'u452-fly';
      f.textContent = text;
      f.style.left = (box.offsetLeft + ta.offsetLeft) + 'px';
      f.style.top = (box.offsetTop + ta.offsetTop) + 'px';
      f.style.width = ta.clientWidth + 'px';
      root.appendChild(f);
      var a = f.animate([{ opacity: 1, transform: 'none', filter: 'blur(0)' }, { opacity: 0, transform: 'translateY(-22px) scale(.97)', filter: 'blur(3px)' }], { duration: 420, easing: 'cubic-bezier(.3,.6,.3,1)', fill: 'forwards' });
      a.onfinish = function () { f.remove(); };
    }
    function submit() {
      if (gen) { opts.onStop && opts.onStop(); return; }
      var text = ta.value.trim();
      if (!text) return;
      fly(text);
      ta.value = '';
      grow();
      sync();
      opts.onSubmit(text);
    }
    ta.addEventListener('input', function () { grow(); sync(); });
    ta.addEventListener('keydown', function (e) {
      if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) { e.preventDefault(); submit(); }
    });
    send.type = 'button';
    send.addEventListener('click', function (e) { e.preventDefault(); submit(); });
    ta.addEventListener('keyup', sync);
    ta.addEventListener('change', sync);
    box.addEventListener('mousedown', function (e) { if (e.target === box) { e.preventDefault(); ta.focus({ preventScroll: true }); } });
    sync();
    return {
      setGenerating: function (v) {
        gen = v;
        root.classList.toggle('is-gen', v);
        live.textContent = v ? T.gen : T.done;
        sync();
      }
    };
  };

  // ---- 451: ô nhắc tên (@) ----
  window.mountMention451 = function (root, opts) {
    var q = function (s) { return root.querySelector(s); };
    var box = q('.u451-box'), ed = q('.u451-ed'), ta = q('.u451-ta'), hl = q('.u451-hl'), mz = q('.u451-mz');
    var pop = q('.u451-pop'), pill = q('.u451-pill'), lb = q('.u451-lb'), live = q('.u451-live'), send = q('.u451-send'), atb = q('.u451-at');
    var uid = uidOf();
    lb.id = uid + 'l';
    ta.setAttribute('aria-controls', lb.id);
    var names = [], rows = [], vis = [], act = 0, open = false, anchor = -1, dismissed = -1, popAt = -1;
    var LH = 22, ROW = 38;
    var T = { count: '{n} thành viên', none: 'Không có thành viên khớp', added: 'Đã nhắc {name}' };
    var re = null;

    function build() {
      names = opts.getNames() || [];
      lb.innerHTML = names.map(function (n, i) {
        var h = hueOf(n);
        return '<div class="u451-o" role="option" id="' + uid + i + '" aria-selected="false"><span class="u451-av" aria-hidden="true" style="--u451-a:hsl(' + h + ' 85% 68%);--u451-b:hsl(' + ((h + 40) % 360) + ' 75% 52%)">' + esc(n.charAt(0).toUpperCase()) + '</span><span class="u451-nm">' + esc(n) + '</span><span class="u451-rl"></span></div>';
      }).join('');
      rows = [].slice.call(lb.children);
      var sorted = names.slice().sort(function (a, b) { return b.length - a.length; });
      re = sorted.length ? new RegExp('@(' + sorted.map(function (n) { return n.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'); }).join('|') + ')', 'g') : null;
    }
    function paintText() {
      var v = ta.value, out = '', last = 0, m;
      if (re) {
        re.lastIndex = 0;
        while ((m = re.exec(v))) {
          out += esc(v.slice(last, m.index)) + '<span class="u451-m' + (m.index === popAt ? ' is-pop' : '') + '">' + esc(m[0]) + '</span>';
          last = m.index + m[0].length;
        }
      }
      hl.innerHTML = out + esc(v.slice(last));
      popAt = -1;
      hl.scrollTop = ta.scrollTop;
      send.classList.toggle('is-on', !!v.trim());
    }
    function place() {
      mz.textContent = ta.value.slice(0, anchor);
      var mk = document.createElement('span');
      mk.textContent = '@';
      mz.appendChild(mk);
      var ax = box.offsetLeft + ed.offsetLeft + mk.offsetLeft;
      var ay = box.offsetTop + ed.offsetTop + mk.offsetTop - ta.scrollTop;
      var x = Math.max(10, Math.min(root.offsetWidth - pop.offsetWidth - 10, ax - 12));
      var h = 10 + vis.length * ROW, y = ay + LH + 6, up = y + h > root.offsetHeight - 6;
      if (up) y = ay - h - 6;
      pop.style.left = x + 'px';
      pop.style.top = y + 'px';
      pop.style.transformOrigin = (ax - x + 6) + 'px ' + (up ? '100%' : '0');
    }
    function paint(snap) {
      rows.forEach(function (r, i) { r.setAttribute('aria-selected', vis[act] === i ? 'true' : 'false'); });
      if (snap) pill.style.transition = 'none';
      pill.style.setProperty('--u451-py', act * ROW + 'px');
      if (snap) { void pill.offsetWidth; pill.style.transition = ''; }
      if (vis.length) ta.setAttribute('aria-activedescendant', uid + vis[act]);
    }
    function filter(query) {
      var t = query.toLowerCase();
      vis = [];
      rows.forEach(function (r, i) {
        var n = names[i], k = n.toLowerCase().indexOf(t), on = k >= 0;
        if (on) vis.push(i);
        r.classList.toggle('is-out', !on);
        r.setAttribute('aria-hidden', on ? 'false' : 'true');
        r.querySelector('.u451-nm').innerHTML = on && t ? esc(n.slice(0, k)) + '<mark>' + esc(n.slice(k, k + t.length)) + '</mark>' + esc(n.slice(k + t.length)) : esc(n);
      });
      return vis.length;
    }
    function setOpen(v) {
      open = v;
      root.classList.toggle('is-open', v);
      ta.setAttribute('aria-expanded', v ? 'true' : 'false');
      if (!v) ta.removeAttribute('aria-activedescendant');
    }
    function detect() {
      var c = ta.selectionStart, m = /(^|\s)@([^\s@]{0,16})$/.exec(ta.value.slice(0, c));
      if (!m || !names.length) { dismissed = -1; setOpen(false); return; }
      var a = c - m[2].length - 1;
      if (a === dismissed) return;
      var fresh = !open || a !== anchor;
      if (fresh) build();
      anchor = a;
      if (fresh) pop.classList.add('is-snap');
      var n = filter(m[2]);
      if (!n) { setOpen(false); live.textContent = T.none; pop.classList.remove('is-snap'); return; }
      act = fresh ? 0 : Math.min(act, n - 1);
      place();
      paint(fresh);
      if (fresh) { void pop.offsetWidth; pop.classList.remove('is-snap'); }
      setOpen(true);
      live.textContent = T.count.replace('{n}', n);
    }
    function pick(i) {
      var v = ta.value, c = ta.selectionStart, ins = '@' + names[i] + ' ';
      ta.value = v.slice(0, anchor) + ins + v.slice(c);
      var pos = anchor + ins.length;
      ta.setSelectionRange(pos, pos);
      popAt = anchor;
      setOpen(false);
      paintText();
      live.textContent = T.added.replace('{name}', names[i]);
    }

    ta.addEventListener('input', function () { paintText(); detect(); });
    ta.addEventListener('scroll', function () { hl.scrollTop = ta.scrollTop; if (open) place(); });
    ta.addEventListener('click', detect);
    ta.addEventListener('keyup', function (e) { if (/^(ArrowLeft|ArrowRight|Home|End)$/.test(e.key)) detect(); });
    ta.addEventListener('blur', function () { setOpen(false); });
    ta.addEventListener('keydown', function (e) {
      if (open && (e.key === 'ArrowDown' || e.key === 'ArrowUp')) {
        e.preventDefault();
        act = (act + (e.key === 'ArrowDown' ? 1 : -1) + vis.length) % vis.length;
        paint(false);
        return;
      }
      if (open && (e.key === 'Enter' || e.key === 'Tab')) { e.preventDefault(); pick(vis[act]); return; }
      if (open && e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); dismissed = anchor; setOpen(false); return; }
      if (e.key === 'Backspace' && ta.selectionStart === ta.selectionEnd && names.length) {
        var c = ta.selectionStart, before = ta.value.slice(0, c);
        for (var i = 0; i < names.length; i++) {
          var tok = '@' + names[i];
          if (before.slice(-tok.length) === tok) {
            e.preventDefault();
            ta.value = before.slice(0, -tok.length) + ta.value.slice(c);
            ta.setSelectionRange(c - tok.length, c - tok.length);
            paintText();
            detect();
            return;
          }
        }
      }
    });
    pop.addEventListener('mousedown', function (e) { e.preventDefault(); });
    lb.addEventListener('pointermove', function (e) {
      var o = e.target.closest('.u451-o');
      if (!o) return;
      var k = vis.indexOf(rows.indexOf(o));
      if (k >= 0 && k !== act) { act = k; paint(false); }
    });
    lb.addEventListener('click', function (e) {
      var o = e.target.closest('.u451-o');
      if (o && !o.classList.contains('is-out')) pick(rows.indexOf(o));
    });
    box.addEventListener('mousedown', function (e) { if (e.target === box || e.target === ed) { e.preventDefault(); ta.focus({ preventScroll: true }); } });
    atb.addEventListener('mousedown', function (e) { e.preventDefault(); });
    atb.addEventListener('click', function () {
      var v = ta.value, focused = document.activeElement === ta;
      var s = focused ? ta.selectionStart : v.length, en = focused ? ta.selectionEnd : v.length;
      var pre = v.slice(0, s), ins = (pre && !/\s$/.test(pre) ? ' ' : '') + '@';
      ta.value = pre + ins + v.slice(en);
      ta.focus({ preventScroll: true });
      ta.setSelectionRange(s + ins.length, s + ins.length);
      dismissed = -1;
      paintText();
      detect();
    });
    send.addEventListener('click', function () {
      var text = ta.value.trim();
      if (!text) return;
      setOpen(false);
      ta.value = '';
      paintText();
      opts.onSend(text);
    });

    build();
    paintText();
    return { clear: function () { ta.value = ''; paintText(); } };
  };

  // ---- 453: trạng thái đang suy nghĩ ----
  window.mountThinking453 = function (root) {
    var q = function (s) { return root.querySelector(s); };
    var h = q('.u453-h'), pn = q('.u453-pn'), ic = q('.u453-ic svg'), a = q('.u453-a'), b = q('.u453-b'), live = q('.u453-live'), ls = q('.u453-ls');
    var uid = uidOf();
    pn.id = uid;
    h.setAttribute('aria-controls', uid);
    h.setAttribute('aria-expanded', 'false');
    var t0 = Date.now(), spin = null;
    if (!RM() && ic.animate) spin = ic.animate([{ transform: 'rotate(0deg) scale(1)' }, { transform: 'rotate(180deg) scale(.78)' }, { transform: 'rotate(360deg) scale(1)' }], { duration: 2400, iterations: Infinity });
    function setOpen(v) { h.setAttribute('aria-expanded', v ? 'true' : 'false'); }
    function addLine(text) {
      var p = document.createElement('p');
      p.className = 'u453-ln';
      p.innerHTML = '<span><span></span></span>';
      p.querySelector('span > span').textContent = text;
      ls.appendChild(p);
      void p.offsetWidth;
      p.classList.add('is-on');
    }
    h.addEventListener('click', function () { setOpen(h.getAttribute('aria-expanded') !== 'true'); });
    h.addEventListener('keydown', function (e) {
      if (e.key === 'Escape' && h.getAttribute('aria-expanded') === 'true') { e.preventDefault(); e.stopPropagation(); setOpen(false); }
    });
    addLine('Đã gửi câu hỏi');
    return {
      step: function (text) { addLine(text); },
      done: function (error) {
        if (spin) { spin.cancel(); spin = null; }
        var sec = Math.max(1, Math.round((Date.now() - t0) / 1000));
        root.classList.add('is-done');
        a.setAttribute('aria-hidden', 'true');
        b.removeAttribute('aria-hidden');
        b.textContent = error ? 'Không nhận được phản hồi' : 'Đã suy nghĩ ' + sec + ' giây';
        addLine(error || 'Đã nhận câu trả lời');
        setOpen(false);
        live.textContent = b.textContent;
      }
    };
  };
})();

// ---- 041: thanh tab dưới có khía cong ----
(function () {
  window.mountTabbar041 = function (root, opts) {
    var tabs = [].slice.call(root.querySelectorAll('.u041-tab'));
    var rm = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    var x = 0, v = 0, target = 0, raf = 0;
    function center(t) { return t.parentNode.offsetLeft + t.offsetWidth / 2; }
    function step() {
      var a = (target - x) * 0.16 - v * 0.42;
      v += a; x += v;
      root.style.setProperty('--x', x.toFixed(2) + 'px');
      if (Math.abs(target - x) > 0.3 || Math.abs(v) > 0.3) raf = requestAnimationFrame(step);
      else { x = target; v = 0; root.style.setProperty('--x', x + 'px'); raf = 0; }
    }
    function select(i, focus) {
      tabs.forEach(function (t, k) { t.setAttribute('aria-selected', String(k === i)); t.tabIndex = k === i ? 0 : -1; });
      if (focus) tabs[i].focus();
      target = center(tabs[i]);
      if (rm) { x = target; root.style.setProperty('--x', x + 'px'); return; }
      if (!raf) raf = requestAnimationFrame(step);
    }
    tabs.forEach(function (t, i) {
      t.addEventListener('click', function () { select(i); opts.onSelect(i); });
      t.addEventListener('keydown', function (e) {
        var d = e.key === 'ArrowRight' ? 1 : e.key === 'ArrowLeft' ? -1 : 0;
        if (d) {
          e.preventDefault();
          var n = (i + d + tabs.length) % tabs.length;
          select(n, true);
          opts.onSelect(n);
        }
      });
    });
    x = target = center(tabs[0]);
    root.style.setProperty('--x', x + 'px');
    return { select: function (i) { select(i, false); } };
  };
})();

// ---- 447 dùng làm công tắc (mặc định nền tối) ----
window.mountToggle447 = function (slot, initial, onChange) {
  var tpl = document.getElementById('tog447');
  var wrap = document.createElement('div');
  wrap.className = 'ux u447';
  wrap.appendChild(tpl.content.firstElementChild.cloneNode(true));
  slot.appendChild(wrap);
  var node = wrap;
  var b = node.querySelector('.u447-b');
  b.setAttribute('aria-checked', String(!!initial));
  b.addEventListener('click', function () {
    var on = b.getAttribute('aria-checked') !== 'true';
    b.setAttribute('aria-checked', String(on));
    onChange(on);
  });
  return { set: function (on) { b.setAttribute('aria-checked', String(!!on)); } };
};
