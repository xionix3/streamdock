/*
 * StreamDock im Browser des Fernsehers (LG webOS, Samsung Tizen, Hisense VIDAA, jeder andere Browser).
 * Bewusst ES5 ohne Hilfsbibliotheken (außer mpegts.js für die Wiedergabe), damit es auch in älteren TV-Browsern läuft.
 * Bedienung nur mit Pfeiltasten, OK und Zurück; Farbtasten und CH+/CH− zusätzlich, wo der Browser sie durchreicht.
 */
(function () {
  'use strict';

  // ---------------------------------------------------------------- Grundlagen
  function $(id) { return document.getElementById(id); }
  function store(k, v) {
    try {
      if (v === undefined) { return window.localStorage.getItem(k); }
      if (v === null) { window.localStorage.removeItem(k); } else { window.localStorage.setItem(k, v); }
    } catch (e) { /* privater Modus */ }
    return null;
  }
  var ESC = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
  var VERSION = (function () { var m = document.querySelector('meta[name="sd-version"]'); return m ? m.getAttribute('content') : ''; })();
  // Weg zur Verwaltung (Konto-Menü und unten) nur, wenn beides stimmt: der Benutzer hat in der Verwaltung den Haken
  // „Link zur Verwaltung“ (S.adminLink, vom Server) UND das ist der Browser des Admins – gültige Admin-Sitzung (setzt der Server)
  // oder hier schon einmal in der Verwaltung angemeldet (Merker von admin.js). Die Verwaltung selbst verlangt weiter Passwort + 2FA.
  var ADMIN_BROWSER = (function () {
    var m = document.querySelector('meta[name="sd-admin"]');
    if (m && m.getAttribute('content') === '1') { return true; }
    try { return window.localStorage.getItem('sd.adminBrowser') === '1'; } catch (e) { return false; }
  })();
  // Fernseher (dort nützt ein Download-Link nichts) – sonst Hinweis auf die Apps für Windows, macOS und Linux
  var IS_TV = /SmartTV|SMART-TV|Web0S|WebOS|Tizen|VIDAA|HbbTV|BRAVIA|NetCast|AFT[A-Z]|Android TV|GoogleTV|CrKey|Viera|Philips|Hisense/i.test(navigator.userAgent || '');
  var APPS_URL = 'https://xionix3.github.io/streamdock/#download';
  function esc(s) { return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) { return ESC[c]; }); }
  function pad(n) { return (n < 10 ? '0' : '') + n; }
  function hhmm(t) { var d = new Date(t * 1000); return pad(d.getHours()) + ':' + pad(d.getMinutes()); }
  function now() { return Date.now() / 1000; }
  function mins(sec) {
    var m = Math.max(0, Math.round(sec / 60));
    return m >= 60 ? (Math.floor(m / 60) + ' Std. ' + pad(m % 60) + ' Min.') : (m + ' Min.');
  }
  function qs(o) {
    var a = [];
    for (var k in o) { if (o.hasOwnProperty(k)) { a.push(encodeURIComponent(k) + '=' + encodeURIComponent(o[k])); } }
    return a.join('&');
  }
  function show(id, on) { $(id).classList[on ? 'remove' : 'add']('hidden'); }
  function adminLinkOn() { return ADMIN_BROWSER && !!S.adminLink; }
  function showAdminLink() {
    var a = document.querySelectorAll('.sdadmin'), on = !!(S.token && adminLinkOn());
    for (var i = 0; i < a.length; i++) { a[i].classList[on ? 'remove' : 'add']('hidden'); }
  }
  function visible(id) { return !$(id).classList.contains('hidden'); }

  /** 754 → „12:34“, 5025 → „1:23:45“ */
  function clock(sec) {
    sec = Math.max(0, Math.floor(sec || 0));
    var h = Math.floor(sec / 3600), m = Math.floor(sec / 60) % 60, s = sec % 60;
    return h ? h + ':' + pad(m) + ':' + pad(s) : m + ':' + pad(s);
  }
  var DAYS = ['So', 'Mo', 'Di', 'Mi', 'Do', 'Fr', 'Sa'];
  /** „Heute“, „Gestern“, „Mo 28.12.“ */
  function dayName(t) {
    var d = new Date(t * 1000), a = new Date(), b = new Date();
    b.setDate(b.getDate() - 1);
    if (d.toDateString() === a.toDateString()) { return 'Heute'; }
    if (d.toDateString() === b.toDateString()) { return 'Gestern'; }
    return DAYS[d.getDay()] + ' ' + d.getDate() + '.' + (d.getMonth() + 1) + '.';
  }

  var S = {
    token: store('sd.token'), source: store('sd.source'), sources: [], section: 'live', focus: 'list',
    groups: [], gi: 0, nn: {}, nnAsked: {}, playing: null, playList: [], playIdx: 0, watching: false,
    marked: {}, markOrder: [], cats: [], cat: null, chans: [], results: [], query: '', railIdx: 1,
    seen: [], since: 0      // die letzten beiden Sender (▶ springt zurück); seit wann der laufende spielt
  };
  var L = {};            // Listen des aktuellen Bereichs
  var player = null;

  // ---------------------------------------------------------------- Server
  function api(method, path, body) {
    return new Promise(function (resolve, reject) {
      var x = new XMLHttpRequest();
      x.open(method, path, true);
      x.setRequestHeader('Accept', 'application/json');
      if (S.token) { x.setRequestHeader('Authorization', 'Bearer ' + S.token); }
      if (body !== undefined) { x.setRequestHeader('Content-Type', 'application/json'); }
      x.timeout = 90000;
      x.onload = function () {
        var data = null;
        try { data = x.responseText ? JSON.parse(x.responseText) : null; } catch (e) { data = null; }
        if (x.status >= 200 && x.status < 300) { resolve(data); return; }
        if (x.status === 401 && path.indexOf('/auth/login') < 0) { logout(true); }
        reject(new Error((data && data.detail) || ('Fehler ' + x.status)));
      };
      x.onerror = x.ontimeout = function () { reject(new Error('Server nicht erreichbar')); };
      x.send(body !== undefined ? JSON.stringify(body) : null);
    });
  }

  // ---------------------------------------------------------------- Anzeige-Bausteine
  var toastTimer = null;
  function toast(text, sec) {
    $('toast').textContent = text;
    show('toast', true);
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { show('toast', false); }, (sec || 5) * 1000);
  }
  function busy(text) { $('busy').textContent = text || ''; show('busy', !!text); }

  function shortName(n) { return (n || '').replace(/^[A-Z]{2,3}\s*[:|]\s*/, '').replace(/\s+(HD|FHD|UHD|4K|SD)$/i, '').slice(0, 9).replace(/\s+$/, ''); }
  function logoHtml(ch) {
    return ch && ch.l ? '<img src="' + esc(ch.l) + '" alt="" data-n="' + esc(shortName(ch.n)) + '">' : esc(shortName(ch && ch.n));
  }
  // Logos, die nicht laden: Kürzel statt kaputtem Bild (ohne Inline-Skript wegen CSP)
  document.addEventListener('error', function (e) {
    var t = e.target;
    if (t && t.tagName === 'IMG' && t.parentNode) {
      var row = t.parentNode;
      row.textContent = t.getAttribute('data-n') || '';
    }
  }, true);

  function progs(ch) { return (ch && S.nn[ch.i]) || []; }
  function curNext(list) {
    var t = now(), cur = null, nxt = null;
    for (var i = 0; i < list.length; i++) {
      var p = list[i];
      if (p[0] <= t && t < p[1]) { cur = p; } else if (p[0] > t && !nxt) { nxt = p; }
    }
    return [cur, nxt];
  }
  function pct(p) { var t = now(); return Math.max(0, Math.min(100, (t - p[0]) * 100 / Math.max(60, p[1] - p[0]))); }

  function keys(red, green, yellow, blue, hint, back) {
    var h = [], cols = [['#e53935', red, 'red'], ['#43a047', green, 'green'], ['#fbc02d', yellow, 'yellow'], ['#1e88e5', blue, 'blue']];
    for (var i = 0; i < cols.length; i++) {
      if (cols[i][1]) { h.push('<span class="k" data-key="' + cols[i][2] + '"><i style="background:' + cols[i][0] + '"></i>' + esc(cols[i][1]) + '</span>'); }
    }
    if (back) { h.push('<span class="k" data-key="back">' + esc(back) + '</span>'); }        // für die Maus
    h.push('<span class="hint">' + esc(hint || '') + '</span>');
    $('keys').innerHTML = h.join('');
  }
  function posHint(list, text) {
    return (list && list.items.length > list.rows ? (list.index + 1) + '/' + list.items.length + '  ·  ' : '') + text;
  }

  // ---------------------------------------------------------------- Liste (nur sichtbare Zeilen werden gezeichnet)
  // gehaltene Taste (siehe keydown): Listen laufen dann nicht rundherum
  var keyRepeat = false, lastKeyCode = 0, lastKeyAt = 0;
  function List(el, rowH, render, opts) {
    this.el = el; this.rowH = rowH; this.render = render; this.opts = opts || {};
    this.items = []; this.index = 0; this.top = 0; this.active = true;
    this.rows = Math.max(1, Math.floor((this.opts.height || el.offsetHeight || 400) / rowH));
    el.sdList = this;                                  // fürs Mausrad
    var self = this, holdTimer = null, held = false;
    function rowOf(e) {
      var t = e.target;
      while (t && t !== el && !t.getAttribute('data-i')) { t = t.parentNode; }
      return t && t !== el ? +t.getAttribute('data-i') : -1;
    }
    function menuAt(i) {
      if (i < 0 || !self.opts.onMenu) { return false; }
      self.index = i;
      self.draw();
      self.moved();
      self.opts.onMenu(self.cur(), self.index);
      return true;
    }
    el.onclick = function (e) {                       // Zeiger der Fernbedienung (LG Magic Remote) / Maus
      if (held) { held = false; return; }             // war ein langes Drücken -> Menü ist schon offen
      var i = rowOf(e);
      if (i >= 0) {
        self.index = i;
        self.draw();
        self.moved();
        if (self.opts.onClick) { self.opts.onClick(self.cur(), self.index); }
      }
    };
    // Rechtsklick bzw. lange drücken (Maus, Finger, Magic Remote): Menü wie langes OK
    el.oncontextmenu = function (e) { if (menuAt(rowOf(e))) { e.preventDefault(); } };
    function holdStart(e) {
      var i = rowOf(e);
      held = false;
      clearTimeout(holdTimer);
      if (i < 0 || !self.opts.onMenu || (e.button && e.button !== 0)) { return; }
      holdTimer = setTimeout(function () { held = menuAt(i); }, 650);
    }
    function holdEnd() { clearTimeout(holdTimer); }
    el.addEventListener('mousedown', holdStart);
    el.addEventListener('touchstart', holdStart);
    el.addEventListener('mouseup', holdEnd);
    el.addEventListener('mouseleave', holdEnd);
    el.addEventListener('touchend', holdEnd);
    el.addEventListener('touchmove', holdEnd);
  }
  List.prototype.set = function (items, keep) {
    this.items = items || [];
    if (!keep) { this.index = 0; this.top = 0; }
    this.index = Math.max(0, Math.min(this.index, this.items.length - 1));
    this.draw();
    this.moved();
  };
  List.prototype.cur = function () { return this.items[this.index]; };
  List.prototype.move = function (d) {
    if (!this.items.length) { return false; }
    var n = Math.max(0, Math.min(this.items.length - 1, this.index + d));
    if (n === this.index) { return false; }
    this.index = n;
    this.draw();
    this.moved();
    return true;
  };
  // Ein Schritt mit der Fernbedienung: ganz oben ▲ → letzter Eintrag, ganz unten ▼ → erster (wie in den Apps).
  // Nur beim einzelnen Drücken – wer die Taste hält, bleibt oben bzw. unten stehen.
  List.prototype.step = function (d) {
    var last = this.items.length - 1;
    if (keyRepeat || last < 1) { return this.move(d); }
    if (d < 0 && this.index === 0) { return this.move(last); }
    if (d > 0 && this.index === last) { return this.move(-last); }
    return this.move(d);
  };
  List.prototype.page = function (d) { return this.move(d * this.rows); };
  List.prototype.moved = function () { if (this.opts.onMove) { this.opts.onMove(this.cur(), this.index); } };
  List.prototype.setActive = function (a) { this.active = a; this.draw(); };
  List.prototype.draw = function () {
    var n = this.items.length, rows = this.rows, h = [];
    if (this.index < this.top) { this.top = this.index; }
    if (this.index >= this.top + rows) { this.top = this.index - rows + 1; }
    this.top = Math.max(0, Math.min(this.top, Math.max(0, n - rows)));
    for (var i = this.top; i < Math.min(n, this.top + rows); i++) {
      var sel = i === this.index;
      h.push('<div class="row' + (sel ? ' sel' + (this.active ? '' : ' off') : '') + '" data-i="' + i + '" style="top:' +
        ((i - this.top) * this.rowH) + 'px;height:' + this.rowH + 'px">' + this.render(this.items[i], i, sel) + '</div>');
    }
    if (!n && this.opts.empty) { h.push('<div class="empty">' + esc(this.opts.empty) + '</div>'); }
    if (n > rows) {
      var H = rows * this.rowH, sh = Math.max(30, H * rows / n);
      h.push('<div class="scroll" style="top:' + Math.round((H - sh) * this.top / (n - rows)) + 'px;height:' + Math.round(sh) + 'px"></div>');
    }
    this.el.innerHTML = h.join('');
  };

  // ---------------------------------------------------------------- Zeilen
  /** Von diesem Sender speichert der Anbieter vergangene Sendungen. */
  function past(ch, left, top) {
    return ch.a ? '<svg class="arch" style="left:' + left + 'px;top:' + top + 'px" viewBox="0 0 24 24"><path d="M4.5 9 A8.5 8.5 0 1 1 3.6 13"/><path d="M4 3.5 V9 H9.5"/><path d="M12 8 V12.6 L15 14.4"/></svg>' : '';
  }
  function rowLive(ch, i) {
    var cn = curNext(progs(ch)), p = cn[0], x = cn[1], h = [];
    h.push('<span class="num" style="top:20px">' + (i + 1) + '</span>');
    h.push('<span class="lg logo" style="left:76px;top:5px">' + logoHtml(ch) + '</span>');
    h.push('<span class="nm" style="left:190px;top:13px;width:' + (ch.a ? 486 : 520) + 'px">' + esc(ch.n) + '</span>' + past(ch, 684, 19));
    if (p) {
      h.push('<span class="pt" style="left:740px;top:2px;width:980px">' + esc(p[2]) + '</span>');
      h.push('<span class="bar" style="left:740px;top:44px"><i style="width:' + pct(p) + '%"></i></span>');
      h.push('<span class="sm" style="left:906px;top:33px;width:820px">bis ' + hhmm(p[1]) + (x ? '  ·  danach ' + hhmm(x[0]) + ' ' + esc(x[2]) : '') + '</span>');
    } else if (ch.c) {
      h.push('<span class="sm" style="left:740px;top:20px;width:980px">' + esc(ch.c) + '</span>');
    }
    return h.join('');
  }
  function rowCat(c) {
    var m = 0;
    for (var k in S.marked) { if (S.marked.hasOwnProperty(k) && S.marked[k].c === c.n) { m++; } }
    var cur = S.cat === c.n;
    return '<span class="nm' + (cur ? ' acc' : '') + '" style="left:20px;top:8px;width:360px;font-size:27px">' + esc(c.n) + '</span>' +
      (m ? '<span class="sm acc" style="left:380px;top:12px;width:60px;text-align:right">✓' + m + '</span>' : '') +
      '<span class="sm" style="left:440px;top:12px;width:60px;text-align:right;color:#626b75">' + c.k + '</span>';
  }
  function rowMark(ch) {
    var p = curNext(progs(ch))[0];
    return '<span class="chk' + (S.marked[ch.i] ? ' on' : '') + '" style="left:14px;top:14px"></span>' +
      '<span class="lg logo" style="left:62px;top:5px">' + logoHtml(ch) + '</span>' +
      '<span class="nm" style="left:172px;top:2px;width:' + ((ch.g ? 580 : 630) - (ch.a ? 40 : 0) - 40) + 'px;font-size:28px">' + esc(ch.n) + '</span>' + past(ch, ch.g ? 730 : 772, 19) +
      (p ? '<span class="sm" style="left:172px;top:36px;width:580px">' + esc(p[2]) + '  ·  bis ' + hhmm(p[1]) + '</span>' : '') +
      (ch.g ? '<span class="star" style="left:770px;top:14px">★</span>' : '');
  }
  function rowResult(ch) {
    var p = curNext(progs(ch))[0];
    return '<span class="lg logo" style="left:16px;top:5px">' + logoHtml(ch) + '</span>' +
      '<span class="nm" style="left:128px;top:2px;width:' + (ch.a ? 530 : 560) + 'px;font-size:28px">' + esc(ch.n) + '</span>' + past(ch, 668, 5) +
      '<span class="sm" style="left:128px;top:36px;width:560px">' + esc(ch.c) + '</span>' +
      (p ? '<span class="pt" style="left:720px;top:13px;width:560px;font-size:25px">' + esc(p[2]) + '  ·  bis ' + hhmm(p[1]) + '</span>' : '') +
      (ch.g ? '<span class="star" style="left:1300px;top:14px">★</span>' : '');
  }
  function rowText(it) {
    return '<span class="nm" style="left:22px;top:10px;width:96%;font-size:28px">' + esc(typeof it.label === 'function' ? it.label() : it.label) + '</span>';
  }

  // ---------------------------------------------------------------- Programm (Jetzt & Danach)
  var nnTimer = null, nnWant = [];
  function needNN(items) {
    var t = now();
    for (var i = 0; i < items.length && i < 300; i++) {
      var id = items[i].i;
      if (!S.nnAsked[id] || t - S.nnAsked[id] > 600) { S.nnAsked[id] = t; nnWant.push(id); }
    }
    if (nnWant.length && !nnTimer) { nnTimer = setTimeout(fetchNN, 120); }
  }
  function fetchNN() {
    nnTimer = null;
    var ids = nnWant.splice(0, 200);
    if (!ids.length || !S.source) { return; }
    api('GET', '/api/v1/epg/nownext?' + qs({ s: S.source, ids: ids.join(',') })).then(function (r) {
      for (var k in r) { if (r.hasOwnProperty(k)) { S.nn[k] = r[k]; } }
      redraw();
    }, function () { /* ohne Programm geht es auch */ });
    if (nnWant.length) { nnTimer = setTimeout(fetchNN, 300); }
  }
  function redraw() {
    for (var k in L) { if (L.hasOwnProperty(k) && L[k]) { L[k].draw(); } }
    if (S.heroCh) { hero(S.heroCh); }
    if (S.watching && S.playing) { osdFill(); }
  }

  // ---------------------------------------------------------------- Infofläche oben
  function hero(ch) {
    S.heroCh = ch;
    if (!ch) {
      $('hlogo').innerHTML = ''; $('htitle').textContent = ''; $('hsub').textContent = ''; $('hwhen').textContent = '';
      $('hnow').textContent = ''; $('hnext').textContent = ''; $('hpast').textContent = ''; show('hbar', false);
      return;
    }
    $('hlogo').innerHTML = logoHtml(ch);
    $('htitle').textContent = ch.n;
    $('hsub').textContent = [ch.c, ch.g && ch.g.length ? '★ in ' + ch.g.join(', ') : ''].filter(function (x) { return x; }).join('  ·  ');
    var cn = curNext(progs(ch)), p = cn[0], x = cn[1];
    if (p) {
      $('hwhen').textContent = 'JETZT  ·  ' + hhmm(p[0]) + ' – ' + hhmm(p[1]) + '  ·  noch ' + mins(p[1] - now());
      $('hnow').textContent = p[2];
      $('hbar').firstChild.style.width = pct(p) + '%';
      show('hbar', true);
    } else {
      $('hwhen').textContent = ''; $('hnow').textContent = S.nn[ch.i] ? 'Kein Programm verfügbar' : ''; show('hbar', false);
    }
    $('hnext').textContent = x ? 'Danach  ' + hhmm(x[0]) + '  ' + x[2] : '';
    $('hpast').textContent = ch.a ? 'Vergangene Sendungen' + (p ? ' und „von Anfang an“' : '') + ': OK lang drücken' : '';
  }

  // ---------------------------------------------------------------- Seitenleiste
  var ICONS = {
    search: '<circle cx="19" cy="19" r="12"/><line x1="28" y1="28" x2="40" y2="40"/>',
    live: '<rect x="4" y="13" width="36" height="24" rx="3"/><line x1="14" y1="4" x2="22" y2="12"/><line x1="30" y1="4" x2="22" y2="12"/>',
    all: '<rect x="5" y="5" width="15" height="15" rx="3"/><rect x="24" y="5" width="15" height="15" rx="3"/><rect x="5" y="24" width="15" height="15" rx="3"/><rect x="24" y="24" width="15" height="15" rx="3"/>',
    movie: '<rect x="4" y="9" width="36" height="26" rx="3"/><line x1="12" y1="9" x2="12" y2="35"/><line x1="32" y1="9" x2="32" y2="35"/><line x1="4" y1="18" x2="12" y2="18"/><line x1="4" y1="26" x2="12" y2="26"/><line x1="32" y1="18" x2="40" y2="18"/><line x1="32" y1="26" x2="40" y2="26"/>',
    series: '<rect x="4" y="15" width="30" height="22" rx="3"/><path d="M10 10 H36 a3 3 0 0 1 3 3 V31"/><path d="M15 21 L25 26 L15 31 Z"/>',
    sources: '<rect x="5" y="6" width="34" height="12" rx="3"/><rect x="5" y="26" width="34" height="12" rx="3"/><circle cx="12" cy="12" r="1.5"/><circle cx="12" cy="32" r="1.5"/>',
    account: '<circle cx="22" cy="15" r="8"/><path d="M7 39 C9 29 15 26 22 26 C29 26 35 29 37 39"/>'
  };
  var RAIL = [['search', 'Suche'], ['live', 'Live-TV'], ['all', 'Alle Sender'], ['movie', 'Filme'], ['series', 'Serien'], ['sources', 'Anbieter'],
    ['account', 'Konto']];
  function drawRail() {
    var h = [], open = S.focus === 'rail';
    for (var i = 0; i < RAIL.length; i++) {
      var key = RAIL[i][0], cur = key === S.section;
      h.push('<div class="ritem' + (cur ? ' cur' : '') + (open && i === S.railIdx ? ' sel' : '') + '" data-r="' + i + '" style="top:' +
        (150 + i * 84) + 'px">' + (cur ? '<i class="dot"></i>' : '') + '<svg viewBox="0 0 44 44">' + ICONS[key] +
        '</svg><span>' + RAIL[i][1] + '</span></div>');
    }
    $('rail').innerHTML = h.join('');
    $('rail').className = open ? 'open' : '';
  }
  $('rail').onclick = function (e) {
    var t = e.target;
    while (t && t.getAttribute && !t.getAttribute('data-r')) { t = t.parentNode; }
    if (t && t.getAttribute) { S.railIdx = +t.getAttribute('data-r'); openSection(RAIL[S.railIdx][0]); }
  };
  function railOpen() {
    S.railFrom = S.focus;
    for (var i = 0; i < RAIL.length; i++) { if (RAIL[i][0] === S.section) { S.railIdx = i; } }
    S.focus = 'rail';
    drawRail();
    keys('', '', '', '', '▲▼ Bereich  ·  OK öffnen  ·  ▶ zurück');
  }
  function railKey(k) {
    var n = RAIL.length;
    if (k === 'up') { S.railIdx = S.railIdx > 0 ? S.railIdx - 1 : (keyRepeat ? 0 : n - 1); drawRail(); }
    else if (k === 'down') { S.railIdx = S.railIdx < n - 1 ? S.railIdx + 1 : (keyRepeat ? n - 1 : 0); drawRail(); }
    else if (k === 'ok') { openSection(RAIL[S.railIdx][0]); }
    else if (k === 'right' || k === 'back') { S.focus = S.railFrom || 'list'; drawRail(); focusChanged(); }
  }
  function openSection(key) {
    if (key !== 'account') { S.focus = 'list'; }       // Seitenleiste schließen
    if (key === 'live') { showLive(S.gi); }
    else if (key === 'all') { showAll(); }
    else if (key === 'search') { showSearch(); }
    else if (key === 'movie' || key === 'series') { showVod(key); }
    else if (key === 'sources') { showSources(); }
    else if (key === 'account') { accountMenu(); }
  }

  // ---------------------------------------------------------------- Konto: Jugendschutz, Passwort ändern, Abmelden
  function accountMenu() {
    busy('Lade …');
    api('GET', '/api/v1/tv/adult').then(function (a) { busy(false); accountMenuWith(a); },
      function () { busy(false); accountMenuWith(null); });
  }
  function accountMenuWith(a) {
    var items = [];
    if (a) {
      items.push(a.visible
        ? { label: 'Erwachsenen-Inhalte wieder ausblenden', v: 'lock' }
        : { label: 'Erwachsenen-Inhalte zeigen …' + (a.pin ? ' (PIN)' : ''), v: 'unlock' });
    }
    items.push({ label: 'Passwort ändern', v: 'pw' }, { label: 'Apps für Windows, macOS und Linux …', v: 'apps' });
    if (adminLinkOn()) { items.push({ label: 'Verwaltung (Admin)', v: 'admin' }); }
    items.push({ label: 'Abmelden', v: 'out' });
    var text = !a ? 'Gilt für die Anmeldung auf allen Geräten.'
      : a.visible ? ('Erwachsenen-Inhalte werden gezeigt' + (a.until ? ' bis ' + hhmm(a.until) + ' Uhr.' : ' (auf diesem Fernseher dauerhaft).'))
      : 'Erwachsenen-Inhalte sind ausgeblendet' + (a.pin ? ' – Freischalten mit der PIN aus den Apps.' : '.');
    choose('Konto: ' + (store('sd.user') || '') + (VERSION ? '  ·  StreamDock ' + VERSION : ''), items, function (it) {
      if (!it) { return; }
      if (it.v === 'admin') { window.location.href = '/admin'; return; }
      if (it.v === 'apps') {
        if (!IS_TV) { window.open(APPS_URL, '_blank'); }
        toast('StreamDock als App für Windows, macOS und Linux (alle Formate, flüssiger): xionix3.github.io/streamdock', 12);
        return;
      }
      if (it.v === 'out') {
        later(function () { confirmBox('Abmelden?', 'Dieser Fernseher wird vom Konto abgemeldet.', function (yes) { if (yes) { logout(false); } }); });
      } else if (it.v === 'pw') { later(changePassword); }
      else if (it.v === 'lock') { setAdult({ visible: false }); }
      else if (it.v === 'unlock') { later(function () { unlockAdult(a.pin); }); }
    }, text);
  }
  // Jugendschutz wie in den Apps: Erwachsenen-Kategorien ausgeblendet, Freischalten mit der PIN (falls gesetzt)
  function unlockAdult(needPin) {
    var ask = function (pin) {
      later(function () {
        choose('Wie lange zeigen?', [{ label: '1 Stunde', v: 60 }, { label: '4 Stunden', v: 240 },
          { label: 'Dauerhaft auf diesem Fernseher', v: -1 }], function (it) {
          if (!it) { return; }
          setAdult({ visible: true, pin: pin, minutes: it.v < 0 ? null : it.v });
        }, 'Danach wird automatisch wieder ausgeblendet.');
      });
    };
    if (!needPin) { ask(null); return; }
    promptText('Jugendschutz-PIN', function (v) {
      if (!v) { return; }
      ask(v);
    }, { secret: true, text: 'PIN (4–8 Ziffern) eingeben und OK drücken – dieselbe wie in den Apps.' });
  }
  function setAdult(body) {
    busy('Speichere …');
    api('POST', '/api/v1/tv/adult', body).then(function (a) {
      busy(false);
      toast(a.visible ? 'Erwachsenen-Inhalte werden gezeigt' + (a.until ? ' bis ' + hhmm(a.until) + ' Uhr.' : '.') : 'Erwachsenen-Inhalte ausgeblendet.', 6);
      reloadAfterAdult();
      clearTimeout(S.relock);
      if (a.visible && a.until) { S.relock = setTimeout(reloadAfterAdult, Math.max(1, a.until - now()) * 1000 + 2000); }
    }, function (e) { busy(false); toast(e.message, 8); });
  }
  function reloadAfterAdult() {
    S.cat = null;
    loadHome().then(function () { openSection(S.section === 'account' ? 'live' : S.section); }, function () { /* egal */ });
  }
  function later(fn) { setTimeout(fn, 30); }
  function changePassword() {
    var old, nw;
    promptText('Passwort ändern (1/3)', function (v) {
      if (!v) { return; }
      old = v;
      later(function () {
        promptText('Passwort ändern (2/3)', function (v2) {
          if (!v2) { return; }
          if (v2.length < 6) { toast('Das neue Passwort braucht mindestens 6 Zeichen.', 6); return; }
          nw = v2;
          later(function () {
            promptText('Passwort ändern (3/3)', function (v3) {
              if (v3 === null) { return; }
              if (v3 !== nw) { toast('Die beiden Eingaben stimmen nicht überein – bitte nochmal.', 6); return; }
              later(function () {
                confirmBox('Andere Geräte abmelden?', 'Nein = Handy, PC, Box usw. bleiben angemeldet.', function (yes) {
                  busy('Speichere …');
                  api('POST', '/api/v1/me/password', { old: old, new: nw, logoutOthers: !!yes }).then(function () {
                    busy(false);
                    toast('Passwort geändert' + (yes ? ' – andere Geräte abgemeldet.' : '.'), 6);
                  }, function (e) { busy(false); toast(e.message, 8); });
                });
              });
            }, { secret: true, text: 'Neues Passwort wiederholen und OK drücken.' });
          });
        }, { secret: true, text: 'Neues Passwort (mind. 6 Zeichen) eingeben und OK drücken.' });
      });
    }, { secret: true, text: 'Bisheriges Passwort eingeben und OK drücken.' });
  }

  // ---------------------------------------------------------------- Kopf, Uhr
  function updateHead() {
    var src = null;
    for (var i = 0; i < S.sources.length; i++) { if (S.sources[i].id === S.source) { src = S.sources[i]; } }
    $('acct').textContent = (store('sd.user') || '') + (src ? '  ·  Anbieter: ' + src.name + (S.sources.length > 1 ? '  (' + S.sources.length + ' im Konto)' : '') : '') +
      (VERSION ? '  ·  ' + VERSION : '');
    show('apps', !IS_TV);
  }
  function tick() { var d = new Date(); $('clock').textContent = pad(d.getHours()) + ':' + pad(d.getMinutes()); }
  setInterval(tick, 15000);
  setInterval(function () { if (S.token) { redraw(); for (var k in L) { if (L.hasOwnProperty(k) && L[k] && L[k].opts.nn) { needNN(L[k].items); } } } }, 60000);

  // ---------------------------------------------------------------- Bereiche: Aufbau
  function layout(kind) {
    L = {};
    var c = $('content'), h;
    $('tabs').innerHTML = '';
    $('main').className = kind === 'vod' ? 'vod' : '';
    if (kind === 'live' || kind === 'sources') {
      h = '<div class="glass" style="left:0;top:0;width:1760px;height:464px"></div>' +
          '<div class="list" id="L1" style="left:10px;top:8px;width:1740px;height:448px"></div>';
      c.innerHTML = h;
    } else if (kind === 'all') {
      h = '<div class="coltitle" id="ctitle" style="left:20px;width:500px"></div>' +
          '<div class="glass" style="left:0;top:0;width:540px;height:464px"></div>' +
          '<div class="list" id="Lc" style="left:10px;top:8px;width:520px;height:448px"></div>' +
          '<div class="coltitle" id="htitle2" style="left:580px;width:800px"></div>' +
          '<div class="glass" style="left:560px;top:0;width:840px;height:464px"></div>' +
          '<div class="list" id="Lh" style="left:570px;top:8px;width:820px;height:448px"></div>' +
          '<div class="glass" style="left:1420px;top:0;width:340px;height:464px"></div>' +
          '<div class="list" id="La" style="left:1420px;top:14px;width:340px;height:280px"></div>' +
          '<div class="marked" id="mk" style="left:1440px;top:300px;width:300px;height:160px;overflow:hidden"></div>';
      c.innerHTML = h;
    } else if (kind === 'search') {
      $('tabs').innerHTML = '<input id="q" class="field" style="width:1300px;margin:0;padding:6px 20px;font-size:28px" placeholder="Sender suchen …">';
      h = '<div class="glass" style="left:0;top:0;width:1400px;height:464px"></div>' +
          '<div class="list" id="Lr" style="left:10px;top:8px;width:1380px;height:448px"></div>' +
          '<div class="glass" style="left:1420px;top:0;width:340px;height:464px"></div>' +
          '<div class="list" id="La" style="left:1420px;top:14px;width:340px;height:440px"></div>';
      c.innerHTML = h;
    } else if (kind === 'vod') {
      c.innerHTML = '<div id="vl"><div class="glass" id="vg" style="left:0;top:0;width:420px;height:926px"></div>' +
          '<div class="list" id="Vc" style="left:10px;top:8px;width:400px;height:910px"></div>' +
          '<div id="vt"></div><div class="list" id="Vg"></div></div>' +
          '<div id="vd" class="hidden"><div id="vp" class="poster"></div><div id="vr"><div id="vn"></div><div id="vf"></div><div id="vtext"></div><div id="vc"></div>' +
          '<div id="vb"></div></div><div id="vs"></div><div class="glass" id="veg"></div><div class="list" id="Ve"></div></div>';
    }
    placeVideo();
    drawRail();
  }
  function drawTabs(names, cur) {
    var h = [], start = Math.max(0, Math.min(cur - 2, names.length - 5));
    for (var i = start; i < Math.min(names.length, start + 5); i++) {
      h.push('<span class="tab' + (i === cur ? ' cur' : '') + '" data-g="' + i + '">' + esc(names[i]) + '</span>');
    }
    if (names.length > 5) { h.push('<span class="tabmore">' + (cur + 1) + ' / ' + names.length + '</span>'); }
    $('tabs').innerHTML = h.join('');
  }
  function focusChanged() {
    if (S.section === 'live') { liveKeys(); }
    else if (S.section === 'all') { allFocus(S.focus); }
    else if (S.section === 'search') { searchFocus(S.focus); }
    else if (inVod()) { vodFocus(S.focus); }
    else if (S.section === 'sources') { keys('', '', '', '', 'OK = diesen Anbieter verwenden  ·  ◀ Seitenleiste'); }
  }

  // ---------------------------------------------------------------- Live-TV (Favoriten-Gruppen)
  function showLive(gi) {
    S.section = 'live'; S.focus = 'list';
    layout('live');
    $('brand').textContent = 'STREAMDOCK  ·  LIVE-TV';
    L.list = new List($('L1'), 64, rowLive, { nn: true, onMove: function (ch) { hero(ch); liveKeys(); },
      onClick: function (ch, i) { if (ch) { play(ch, L.list.items, i); } },
      onMenu: function (ch, i) { channelMenu(ch, L.list.items, i, S.groups[S.gi]); },
      empty: 'Diese Gruppe ist leer – unter „Alle Sender“ Sender markieren und mit GRÜN hinzufügen.' });
    selectGroup(Math.max(0, Math.min(gi || 0, S.groups.length - 1)));
  }
  function selectGroup(gi) {
    S.gi = gi;
    var g = S.groups[gi];
    store('sd.group', g ? g.name : '');
    drawTabs(S.groups.map(function (x) { return x.name; }), gi);
    $('brand').textContent = 'STREAMDOCK  ·  LIVE-TV' + (g ? '  ·  ' + g.name.toUpperCase() : '');
    L.list.set(g ? g.items : []);
    needNN(L.list.items);
    if (!S.groups.length) { hero(null); toast('Noch keine Favoriten – unter „Alle Sender“ (Seitenleiste) welche hinzufügen.'); }
  }
  function liveKeys() {
    keys('', 'Entfernen', '', '', posHint(L.list, 'OK Ansehen  ·  OK lang: Menü  ·  ◀▶ Gruppe'));
  }
  function liveKey(k) {
    var l = L.list;
    if (k === 'up') { l.step(-1); } else if (k === 'down') { l.step(1); }
    else if (k === 'pgup') { l.page(-1); } else if (k === 'pgdn') { l.page(1); }
    else if (k === 'left') { if (S.gi > 0) { selectGroup(S.gi - 1); } else { railOpen(); } }
    else if (k === 'right') { if (S.gi < S.groups.length - 1) { selectGroup(S.gi + 1); } }
    else if (k === 'ok') { if (l.cur()) { play(l.cur(), l.items, l.index); } }
    else if (k === 'green') { removeFavorite(l.cur()); }
    else if (k === 'menu') { if (l.cur()) { channelMenu(l.cur(), l.items, l.index, S.groups[S.gi]); } }
    else if (k === 'back') { railOpen(); }
  }
  function removeFavorite(ch) {
    var g = S.groups[S.gi];
    if (!ch || !g || !ch.f) { return; }
    confirmBox('Entfernen?', '„' + ch.n + '“ aus „' + g.name + '“ entfernen? (Gilt für alle Geräte des Kontos.)', function (yes) {
      if (!yes) { return; }
      api('POST', '/api/v1/tv/favorites/remove', { group: g.name, ids: [ch.f] }).then(function () {
        return loadHome();
      }).then(function () { showLive(S.gi); toast('„' + ch.n + '“ entfernt'); }, function (e) { toast(e.message); });
    });
  }

  // ---------------------------------------------------------------- Alle Sender: Kategorien | Sender | Aktionen
  var ACTS = [
    { t: 'add', label: function () { var n = S.markOrder.length; return 'Zu Favoriten' + (n ? ' (' + n + ')' : '') + ' …'; } },
    { t: 'preview', label: 'Vorschau' },
    { t: 'allnone', label: 'Alle / keine hier' },
    { t: 'clear', label: 'Markierungen aufheben' }
  ];
  var catTimer = null;
  function showAll() {
    S.section = 'all';
    layout('all');
    $('brand').textContent = 'STREAMDOCK  ·  ALLE SENDER';
    L.cats = new List($('Lc'), 52, rowCat, { onMove: function () { clearTimeout(catTimer); catTimer = setTimeout(loadCat, 250); allFocus(S.focus); },
      onClick: function () { loadCat(); allFocus('chans'); } });
    L.chans = new List($('Lh'), 64, rowMark, { nn: true, onMove: function (ch) { hero(ch); allFocus(S.focus); },
      onClick: function (ch) { if (ch) { toggleMark(ch); } }, empty: 'Kategorie links wählen',
      onMenu: function (ch, i) { channelMenu(ch, L.chans.items, i, null); } });
    L.acts = new List($('La'), 66, rowText, { height: 280, onClick: function (a) { runAct(a); } });
    L.acts.set(ACTS);
    allFocus('cats');
    drawMarked();
    busy('Lade Kategorien …');
    var src = S.source;
    api('GET', '/api/v1/tv/categories?' + qs({ s: src })).then(function (cats) {
      busy(false);
      if (S.section !== 'all' || S.source !== src) { return; }        // inzwischen woanders
      S.cats = cats;
      var want = store('sd.cat'), idx = 0;
      for (var i = 0; i < cats.length; i++) { if (cats[i].n === want) { idx = i; } }
      L.cats.set(cats);
      L.cats.index = idx;
      L.cats.draw();
      S.cat = null;
      loadCat();
    }, function (e) { busy(false); toast(e.message); });
  }
  function loadCat() {
    clearTimeout(catTimer);
    if (S.section !== 'all') { return; }
    var c = L.cats.cur();
    if (!c) { return; }
    $('ctitle').innerHTML = 'Kategorien <span class="dim">(' + S.cats.length + ')</span>';
    if (S.cat === c.n) { return; }
    S.cat = c.n;
    store('sd.cat', c.n);
    $('htitle2').innerHTML = esc(c.n) + ' <span class="dim">· lädt …</span>';
    api('GET', '/api/v1/tv/category?' + qs({ s: S.source, c: c.n })).then(function (chans) {
      if (S.section !== 'all' || S.cat !== c.n) { return; }
      S.chans = chans;
      $('htitle2').innerHTML = esc(c.n) + ' <span class="dim">· ' + chans.length + ' Sender</span>';
      L.chans.set(chans);
      L.cats.draw();
      needNN(chans);
      if (S.focus === 'cats') { hero(chans[0] || null); }
    }, function (e) { toast(e.message); });
  }
  function allFocus(f) {
    S.focus = f;
    if (L.cats) {
      L.cats.active = f === 'cats'; L.cats.draw();
      L.chans.active = f === 'chans'; L.chans.draw();
      L.acts.active = f === 'acts'; L.acts.draw();
    }
    var hint = f === 'cats' ? posHint(L.cats, '▶ / OK Sender  ·  CH± Seite') :
      f === 'chans' ? posHint(L.chans, 'OK markieren  ·  ◀ Kategorien  ·  ▶ Aktionen') : 'OK ausführen  ·  ◀ Sender';
    keys('', 'Hinzufügen' + (S.markOrder.length ? ' (' + S.markOrder.length + ')' : ''), 'Vorschau', 'Alle / keine', hint);
  }
  function toggleMark(ch) {
    if (S.marked[ch.i]) {
      delete S.marked[ch.i];
      S.markOrder = S.markOrder.filter(function (x) { return x !== ch.i; });
    } else {
      S.marked[ch.i] = ch;
      S.markOrder.push(ch.i);
    }
    marksChanged();
  }
  function marksChanged() {
    if (L.chans) { L.chans.draw(); L.cats.draw(); L.acts.draw(); }
    drawMarked();
    allFocus(S.focus);
  }
  function drawMarked() {
    var el = $('mk');
    if (!el) { return; }
    var n = S.markOrder.length;
    if (!n) { el.innerHTML = '<span class="dim">OK markiert Sender – auch aus mehreren Kategorien. Dann „Zu Favoriten hinzufügen“.</span>'; return; }
    var names = S.markOrder.slice(0, 4).map(function (id) { return esc(S.marked[id].n); });
    el.innerHTML = '<span class="acc">Markiert: ' + n + '</span><br>' + names.join('<br>') + (n > 4 ? '<br>… und ' + (n - 4) + ' weitere' : '');
  }
  function allNone() {
    if (!S.chans.length) { return; }
    var all = S.chans.every(function (ch) { return S.marked[ch.i]; });
    S.chans.forEach(function (ch) {
      if (all) { delete S.marked[ch.i]; } else if (!S.marked[ch.i]) { S.marked[ch.i] = ch; S.markOrder.push(ch.i); }
    });
    if (all) { S.markOrder = S.markOrder.filter(function (id) { return S.marked[id]; }); }
    marksChanged();
  }
  function markedList() { return S.markOrder.map(function (id) { return S.marked[id]; }); }
  function runAct(a) {
    if (!a) { return; }
    if (a.t === 'add') {
      var lst = markedList();
      if (!lst.length && L.chans.cur()) { lst = [L.chans.cur()]; }
      addToFavorites(lst);
    } else if (a.t === 'preview') {
      var ch = L.chans.cur();
      if (ch) { play(ch, L.chans.items, L.chans.index); }
    } else if (a.t === 'allnone') { allNone(); }
    else if (a.t === 'clear') { S.marked = {}; S.markOrder = []; marksChanged(); }
  }
  function allKey(k) {
    var f = S.focus;
    if (k === 'green') { runAct(ACTS[0]); return; }
    if (k === 'yellow') { runAct(ACTS[1]); return; }
    if (k === 'blue') { allNone(); return; }
    if (k === 'menu') { if (f === 'chans' && L.chans.cur()) { channelMenu(L.chans.cur(), L.chans.items, L.chans.index, null); } return; }
    var l = f === 'cats' ? L.cats : f === 'chans' ? L.chans : L.acts;
    if (k === 'up') { l.step(-1); } else if (k === 'down') { l.step(1); }
    else if (k === 'pgup') { l.page(-1); } else if (k === 'pgdn') { l.page(1); }
    else if (k === 'left') { if (f === 'cats') { railOpen(); } else { allFocus(f === 'acts' ? 'chans' : 'cats'); } }
    else if (k === 'right') {
      if (f === 'cats') { loadCat(); if (S.chans.length) { allFocus('chans'); hero(L.chans.cur()); } }
      else if (f === 'chans') { allFocus('acts'); }
    }
    else if (k === 'ok') {
      if (f === 'cats') { loadCat(); allFocus('chans'); }
      else if (f === 'chans') { var ch = L.chans.cur(); if (ch) { toggleMark(ch); L.chans.move(1); } }
      else { runAct(L.acts.cur()); }
    }
    else if (k === 'back') {
      if (f !== 'cats') { allFocus('cats'); }
      else if (S.markOrder.length) {
        confirmBox('Markierte Sender', S.markOrder.length + ' markierte Sender noch nicht hinzugefügt – Markierungen verwerfen?', function (yes) {
          if (yes) { S.marked = {}; S.markOrder = []; showLive(S.gi); }
        });
      } else { showLive(S.gi); }
    }
  }

  // ---------------------------------------------------------------- Suche
  var SACTS = [{ t: 'watch', label: 'Ansehen' }, { t: 'source', label: 'Andere Quelle wählen …' }, { t: 'add', label: 'Zu Favoriten …' },
    { t: 'new', label: 'Neue Suche' }];
  function showSearch() {
    S.section = 'search';
    layout('search');
    $('brand').textContent = 'STREAMDOCK  ·  SUCHE';
    L.res = new List($('Lr'), 64, rowResult, { nn: true, onMove: function (ch) { hero(ch); searchFocus(S.focus); },
      onClick: function (ch, i) { if (ch) { play(ch, L.res.items, i); } }, empty: 'Sendername eingeben und OK drücken. Filme und Serien haben in ihrem Bereich eine eigene Suche.',
      onMenu: function (ch, i) { channelMenu(ch, L.res.items, i, null); } });
    L.acts = new List($('La'), 66, rowText, { height: 440, onClick: function (a) { runSearchAct(a); } });
    L.acts.set(SACTS);
    var q = $('q');
    q.value = S.query || '';
    q.onkeydown = function (e) { if (e.keyCode === 13) { e.preventDefault(); doSearch(q.value); } };
    if (S.results.length && S.query) { L.res.set(S.results); needNN(S.results); searchFocus('results'); }
    else { searchFocus('input'); }
  }
  function searchFocus(f) {
    S.focus = f;
    var q = $('q');
    if (f === 'input') { q.classList.add('focus'); try { q.focus(); } catch (e) { /* manche TV-Browser */ } }
    else { q.classList.remove('focus'); q.blur(); }
    if (L.res) { L.res.active = f === 'results'; L.res.draw(); L.acts.active = f === 'acts'; L.acts.draw(); }
    keys('', 'Zu Favoriten', '', '', f === 'input' ? 'Text eingeben · OK suchen · ▼ Treffer' :
      f === 'results' ? posHint(L.res, 'OK Ansehen  ·  OK lang: Menü  ·  ▶ Aktionen') : 'OK ausführen  ·  ◀ Treffer');
  }
  function doSearch(text) {
    text = (text || '').replace(/^\s+|\s+$/g, '');
    if (!text) { return; }
    S.query = text;
    busy('Suche …');
    api('GET', '/api/v1/tv/search?' + qs({ s: S.source, q: text })).then(function (r) {
      busy(false);
      if (S.query !== text) { return; }                               // schon etwas Neues gesucht
      S.results = r;
      if (S.section !== 'search') { return; }                         // beim Zurückkommen stehen die Treffer da
      L.res.set(r);
      needNN(r);
      $('brand').textContent = 'STREAMDOCK  ·  SUCHE  ·  „' + text + '“  ·  ' + r.length + ' Treffer';
      searchFocus(r.length ? 'results' : 'input');
      if (!r.length) { toast('Keine Sender gefunden'); }
    }, function (e) { busy(false); toast(e.message); });
  }
  function runSearchAct(a) {
    var ch = L.res.cur();
    if (!a) { return; }
    if (a.t === 'watch' && ch) { play(ch, L.res.items, L.res.index); }
    else if (a.t === 'source' && ch) { chooseSource(ch, L.res.items, L.res.index, null); }
    else if (a.t === 'add' && ch) { addToFavorites([ch]); }
    else if (a.t === 'new') { $('q').value = ''; searchFocus('input'); }
  }
  function searchKey(k) {
    var f = S.focus;
    if (k === 'green') { if (L.res.cur()) { addToFavorites([L.res.cur()]); } return; }
    if (k === 'menu') { if (f === 'results' && L.res.cur()) { channelMenu(L.res.cur(), L.res.items, L.res.index, null); } return; }
    if (f === 'input') {
      if (k === 'ok') { doSearch($('q').value); }
      else if (k === 'down' && S.results.length) { searchFocus('results'); }
      else if (k === 'back') { searchFocus(S.results.length ? 'results' : 'input'); if (!S.results.length) { railOpen(); } }
      return;
    }
    var l = f === 'results' ? L.res : L.acts;
    if (k === 'up') { if (f === 'results' && l.index === 0) { searchFocus('input'); } else { l.step(-1); } }
    else if (k === 'down') { l.step(1); }
    else if (k === 'pgup') { l.page(-1); } else if (k === 'pgdn') { l.page(1); }
    else if (k === 'left') { if (f === 'acts') { searchFocus('results'); } else { railOpen(); } }
    else if (k === 'right') { if (f === 'results') { searchFocus('acts'); } }
    else if (k === 'ok') { if (f === 'results') { var ch = l.cur(); if (ch) { play(ch, l.items, l.index); } } else { runSearchAct(l.cur()); } }
    else if (k === 'back') { if (f === 'acts') { searchFocus('results'); } else { searchFocus('input'); } }
  }

  // ---------------------------------------------------------------- Menü zum Sender (OK lang / Rechtsklick / lange drücken)
  function channelMenu(ch, list, idx, group) {
    if (!ch) { return; }
    var items = [{ label: 'Ansehen', v: 'watch' }, { label: 'Andere Quelle wählen …', v: 'source' }, { label: 'Zu Favoriten …', v: 'add' }];
    var cur = ch.a ? curNext(progs(ch))[0] : null;
    if (cur && now() - cur[0] > 60) { items.splice(1, 0, { label: 'Sendung von Anfang an  ·  ' + cur[2], v: 'restart' }); }
    if (ch.a) { items.splice(cur ? 2 : 1, 0, { label: 'Vergangene Sendungen …', v: 'past' }); }
    if (group && ch.f) { items.push({ label: 'Aus „' + group.name + '“ entfernen', v: 'remove' }); }
    choose(ch.n, items, function (it) {
      if (!it) { return; }
      if (it.v === 'watch') { play(ch, list, idx); }
      else if (it.v === 'restart') { playPast(ch, cur, list, idx, group, 0); }
      else if (it.v === 'past') { later(function () { pastList(ch, list, idx, group); }); }
      else if (it.v === 'source') { later(function () { chooseSource(ch, list, idx, group); }); }
      else if (it.v === 'add') { later(function () { addToFavorites([ch]); }); }
      else if (it.v === 'remove') { later(function () { removeFavorite(ch); }); }
    }, ch.f ? 'Favorit' + (group ? ' in „' + group.name + '“' : '') + ' – eine andere Quelle gilt auf allen Geräten.' : (ch.c || ''));
  }
  function alternativesOf(ch, auto) {
    var q = ch.f ? { s: S.source, i: ch.i, f: ch.f } : { s: S.source, i: ch.i };
    if (auto) { q.auto = 1; }                            // automatisch nur derselbe Sender, keine Suchtreffer
    return api('GET', '/api/v1/tv/alternatives?' + qs(q));
  }
  /** Andere Quelle desselben Senders – bei Favoriten gespeichert (alle Geräte), sonst nur abspielen. */
  function chooseSource(ch, list, idx, group) {
    busy('Suche andere Quellen …');
    alternativesOf(ch).then(function (alts) {
      busy(false);
      if (!alts.length) { toast('Keine anderen Quellen für „' + ch.n + '“ gefunden'); return; }
      var items = alts.map(function (a) {
        return { label: (a.cur ? '✓ ' : '') + a.n + (a.c ? '  ·  ' + a.c : ''), v: a };
      });
      choose('Quelle für „' + ch.n + '“', items, function (it) {
        if (!it) { return; }
        var a = it.v;
        if (ch.f && !a.cur) {
          busy('Speichere …');
          api('POST', '/api/v1/tv/favorites/relink', { s: S.source, fav: ch.f, i: a.i }).then(function () {
            busy(false);
            toast('„' + ch.n + '“ nutzt jetzt „' + a.n + '“ – auf allen Geräten', 6);
            return loadHome().then(function () {
              if (S.section === 'live' && !S.watching) { showLive(S.gi); }
            });
          }, function (e) { busy(false); toast(e.message, 8); });
          a.f = ch.f; a.g = ch.g;
        }
        S.playing = null;
        play(a, list, idx);
      }, ch.f ? 'Die gewählte Quelle wird für diesen Favoriten gespeichert.' : 'Nur zum Ansehen – als Favorit bleibt sie gespeichert.');
    }, function (e) { busy(false); toast(e.message, 8); });
  }
  /** Sender startet nicht bzw. bricht ab: automatisch die nächste Quelle versuchen (nicht gespeichert). */
  function tryOtherSource() {
    var ch = S.playing;
    if (!ch) { return false; }
    S.altTried = S.altTried || {};
    S.altTried[ch.i] = true;
    if ((S.altCount || 0) >= 3) { return false; }
    S.altCount = (S.altCount || 0) + 1;
    alternativesOf(ch, true).then(function (alts) {
      if (S.playing !== ch) { return; }
      var next = null;
      for (var i = 0; i < alts.length; i++) { if (!S.altTried[alts[i].i]) { next = alts[i]; break; } }
      var name = (S.altFrom || ch).n;
      if (!next) {
        toast('„' + name + '“ geht gerade nicht – auch keine andere Quelle. Später nochmal oder anderen Sender wählen.', 10);
        return;
      }
      toast('„' + name + '“ gestört – versuche „' + next.n + '“ …', 6);
      next.f = ch.f; next.g = ch.g;
      S.altTried[next.i] = true;
      S.playing = null;
      play(next, S.playList, S.playIdx, true);
    }, function () {
      toast('Wiedergabe nicht möglich – Sender nochmal wählen oder die Apps verwenden.');
    });
    return true;
  }

  // ---------------------------------------------------------------- Anbieter
  function showSources() {
    S.section = 'sources'; S.focus = 'list';
    layout('sources');
    $('brand').textContent = 'STREAMDOCK  ·  ANBIETER';
    hero(null);
    L.list = new List($('L1'), 64, function (s) {
      return '<span class="nm" style="left:22px;top:12px;width:1200px">' + (s.id === S.source ? '✓ ' : '') + esc(s.name) + '</span>';
    }, { onClick: function (s) { useSource(s); }, empty: 'Keine Anbieter im Konto – in der Verwaltung zuweisen.' });
    L.list.set(S.sources);
    keys('', '', '', '', 'OK = diesen Anbieter verwenden  ·  ◀ Seitenleiste');
  }
  function sourcesKey(k) {
    if (k === 'up') { L.list.step(-1); } else if (k === 'down') { L.list.step(1); }
    else if (k === 'ok') { useSource(L.list.cur()); }
    else if (k === 'left' || k === 'back') { railOpen(); }
  }
  function useSource(s) {
    if (!s) { return; }
    S.source = s.id;
    store('sd.source', s.id);
    S.nn = {}; S.nnAsked = {}; S.marked = {}; S.markOrder = []; S.results = []; S.cat = null;
    vodReset();
    updateHead();
    busy('Lade „' + s.name + '“ …');
    loadHome().then(function () { busy(false); showLive(0); toast('Anbieter: ' + s.name); }, function (e) { busy(false); toast(e.message); });
  }

  // ---------------------------------------------------------------- Favoriten hinzufügen
  function addToFavorites(chans) {
    if (!chans.length) { toast('Erst Sender markieren (OK).'); return; }
    var what = chans.length === 1 ? '„' + chans[0].n + '“' : chans.length + ' Sender';
    var items = S.groups.map(function (g) { return { label: g.name, v: g.name }; });
    items.push({ label: '+ Neue Gruppe …', v: null });
    choose(what + ' hinzufügen zu …', items, function (it) {
      if (!it) { return; }
      if (it.v === null) {
        promptText('Name der neuen Favoriten-Gruppe', function (name) { if (name) { doAdd(chans, name); } });
      } else { doAdd(chans, it.v); }
    });
  }
  function doAdd(chans, group) {
    busy('Speichere …');
    api('POST', '/api/v1/tv/favorites/add', { s: S.source, ids: chans.map(function (c) { return c.i; }), group: group }).then(function (r) {
      busy(false);
      toast(r.added ? (r.added + ' in „' + group + '“' + (r.existed ? ' (' + r.existed + ' waren schon drin)' : '') + ' – für alle Geräte')
        : 'Schon in „' + group + '“');
      chans.forEach(function (c) { c.g = (c.g || []).concat(c.g && c.g.indexOf(group) >= 0 ? [] : [group]); });
      S.marked = {}; S.markOrder = [];
      if (S.section === 'all') { marksChanged(); }
      if (L.res) { L.res.draw(); }
      return loadHome();
    }, function (e) { busy(false); toast(e.message); });
  }
  function loadHome() {
    return api('GET', '/api/v1/tv/home?' + qs({ s: S.source })).then(function (r) { S.groups = r.groups || []; return r; });
  }

  // ---------------------------------------------------------------- Auswahl-Fenster
  var M = null;
  function choose(title, items, cb, text, row) {
    $('mtitle').textContent = title;
    $('mtext').textContent = text || '';
    show('minput', false);
    show('mlist', true);
    show('modal', true);
    M = { cb: cb, input: false, list: new List($('mlist'), 64, row || rowText, { height: 620, onClick: function (it) { closeModal(it); } }) };
    M.list.set(items);
  }
  function confirmBox(title, text, cb) {
    choose(title, [{ label: 'Ja', v: true }, { label: 'Nein', v: false }], function (it) { cb(!!(it && it.v)); }, text);
  }
  function promptText(title, cb, opts) {
    opts = opts || {};
    $('mtitle').textContent = title;
    $('mtext').textContent = opts.text || 'Text eingeben und OK drücken.';
    var inp = $('minput');
    inp.value = '';
    inp.type = opts.secret ? 'password' : 'text';
    show('minput', true);
    show('mlist', false);
    show('modal', true);
    M = { cb: cb, input: true, secret: !!opts.secret };
    // Enter erledigt normalerweise schon der Tasten-Handler (verhindert dann den Standard) – hier nur als Rückfall
    inp.onkeydown = function (e) { if (e.keyCode === 13 && !e.defaultPrevented) { e.preventDefault(); modalKey('ok'); } };
    setTimeout(function () { try { inp.focus(); } catch (e) { /* egal */ } }, 50);
  }
  function closeModal(result) {
    var m = M;
    M = null;
    show('modal', false);
    $('minput').blur();
    $('minput').value = '';
    if (m && m.cb) { m.cb(result); }
  }
  function modalKey(k) {
    if (!M) { show('modal', false); return; }
    if (M.input) {
      if (k === 'ok') { closeModal(M.secret ? $('minput').value : $('minput').value.replace(/^\s+|\s+$/g, '')); }
      else if (k === 'back') { closeModal(null); }
      return;
    }
    if (k === 'up') { M.list.step(-1); } else if (k === 'down') { M.list.step(1); }
    else if (k === 'pgup') { M.list.page(-1); } else if (k === 'pgdn') { M.list.page(1); }
    else if (k === 'ok') { closeModal(M.list.cur()); }
    else if (k === 'back' || k === 'left') { closeModal(null); }
  }

  // ---------------------------------------------------------------- Wiedergabe
  // Das Bild kommt direkt vom Anbieter (Leitung beim Fernseher). Reihenfolge: HLS nativ (können TV-Browser selbst),
  // MPEG-TS über mpegts.js (braucht CORS beim Anbieter), MPEG-TS nativ, zuletzt – nur im Heimnetz des Servers –
  // durchgereicht über den Server.
  var playGen = 0, playTimer = null;
  function stopPlayer() {
    playGen++;
    if (playTimer) { clearTimeout(playTimer); playTimer = null; }
    if (player) {
      try { player.pause(); player.unload(); player.detachMediaElement(); player.destroy(); } catch (e) { /* schon weg */ }
      player = null;
    }
    var v = $('video');
    v.onplaying = null; v.onerror = null; v.onended = null; v.onloadedmetadata = null;
    W.on = false;
    try { v.pause(); v.removeAttribute('src'); v.load(); } catch (e) { /* egal */ }
  }
  // Bild bleibt stehen, ohne dass der Browser einen Fehler meldet (Anbieter schickt nichts mehr, HLS-Liste hängt): neu verbinden.
  // Erst scharf, wenn die Zeit bei diesem Sender schon gelaufen ist – mancher TV-Browser zählt sie bei Live-Bildern nicht.
  var W = { on: false, pos: -1, at: 0, moves: 0 };
  function moved() {
    var p = $('video').currentTime;
    if (p !== W.pos) { W.pos = p; W.at = Date.now(); W.moves++; }
  }
  $('video').addEventListener('timeupdate', moved);
  function watchdog() {
    var v = $('video'), t = Date.now();
    if (!W.on || !S.playing || v.paused || document[HIDDEN]) { W.at = t; return; }
    moved();
    if (W.moves >= 3 && t - W.at > 20000) { W.on = false; onDrop('Bild steht'); }
  }
  setInterval(watchdog, 3000);
  // Fernseher aus oder Browser verlassen: Verbindung gleich freigeben. Viele Anbieter erlauben nur eine, und sie bliebe sonst noch
  // minutenlang besetzt, während man am Handy weiterschauen will. Kommt man zurück, läuft der Sender wieder an. Am PC dagegen
  // hört man gern weiter, während ein anderer Tab vorne ist.
  var HIDDEN = document.hidden === undefined && document.webkitHidden !== undefined ? 'webkitHidden' : 'hidden', parked = null;
  function onHidden() {
    if (!IS_TV) { return; }
    if (F) { filmPark(document[HIDDEN]); return; }
    if (document[HIDDEN]) {
      if (!S.playing || parked) { return; }
      parked = S.playing;
      clearTimeout(zapTimer); zapTimer = null;
      noteSeen(); S.since = 0;
      stopPlayer();
    } else if (parked) {
      var ch = parked;
      parked = null;
      if (S.playing === ch) { begin(ch, S.playList, S.playIdx, false, S.playGroup); }
    }
  }
  document.addEventListener(HIDDEN === 'hidden' ? 'visibilitychange' : 'webkitvisibilitychange', onHidden);
  function play(ch, list, idx, auto) {
    if (S.playing && S.playing.i === ch.i && !S.watching) { watch(true); return; }
    begin(ch, list, idx, auto, S.section === 'live' ? S.groups[S.gi] : null);
  }
  function begin(ch, list, idx, auto, group) {
    clearTimeout(zapTimer); zapTimer = null;
    if (!auto) { S.altTried = {}; S.altCount = 0; S.altFrom = ch; S.lastDrop = 0; noteSeen(); S.since = 0; }
    S.playGroup = group;
    S.playing = ch; S.playList = list || [ch]; S.playIdx = idx || 0;
    $('pvlabel').textContent = 'Läuft: ' + ch.n + '  ·  OK nochmal = Vollbild';
    // Inzwischen schon ein anderer gewählt: dessen Antwort gilt
    api('GET', '/api/v1/tv/playurl?' + qs({ s: S.source, i: ch.i })).then(function (r) { if (S.playing === ch) { startStream(r); } },
      function (e) { toast(e.message); });
    if (S.watching) { osd(); }
  }
  /** Umschalten im Vollbild: Name sofort, verbunden wird erst, wenn kurz keine Taste mehr kommt. Beim schnellen Durchblättern
      entstünde sonst für jeden Sender eine Verbindung – viele Anbieter erlauben nur eine. */
  var zapTimer = null;
  function soon(ch, list, idx, group) {
    noteSeen(); S.since = 0;
    playGen++; W.on = false;                              // was der bisherige Sender jetzt noch meldet, zählt nicht mehr
    S.playing = ch; S.playList = list; S.playIdx = idx; S.playGroup = group;
    osd();
    clearTimeout(zapTimer);
    zapTimer = setTimeout(startNow, 450);
  }
  function startNow() { if (zapTimer) { begin(S.playing, S.playList, S.playIdx, false, S.playGroup); } }
  /** Für den letzten Sender zählt, was länger als 10 s lief. */
  function noteSeen() {
    var ch = S.playing;
    if (!ch || !S.since || Date.now() - S.since < 10000) { return; }
    S.seen = [{ ch: ch, list: S.playList, idx: S.playIdx, group: S.playGroup, source: S.source }]
      .concat(S.seen.filter(function (x) { return x.ch.i !== ch.i; })).slice(0, 2);
  }
  function lastSeen() {
    noteSeen();
    return S.seen.filter(function (x) { return x.source === S.source && S.playing && x.ch.i !== S.playing.i; })[0] || null;
  }
  /** Zum letzten Sender. Der verlassene ist danach selbst der letzte, auch wenn er noch keine 10 s lief: Wer nur kurz
      hineinschaut, kommt mit dem nächsten Druck wieder hin. */
  function toLast() {
    var l = lastSeen();
    if (!l) { return false; }
    S.seen = [l, { ch: S.playing, list: S.playList, idx: S.playIdx, group: S.playGroup, source: S.source }];
    soon(l.ch, l.list, l.idx, l.group);
    return true;
  }
  function lastName() {
    var l = lastSeen(), n = l ? l.ch.n : '';
    return n.length > 28 ? n.slice(0, 27).replace(/[\ud800-\udbff]$/, '').replace(/\s+$/, '') + '…' : n;
  }
  function mseOk() {
    return !!(window.mpegts && window.mpegts.isSupported() && window.mpegts.getFeatureList().mseLivePlayback);
  }
  function hlsOk() {
    var v = $('video');
    return !!(v.canPlayType && (v.canPlayType('application/vnd.apple.mpegurl') || v.canPlayType('application/x-mpegURL')));
  }
  /** Abspielwege in der Reihenfolge, in der sie versucht werden. */
  function playCandidates(r) {
    var out = [], blocked = false, https = window.location.protocol === 'https:', mse = mseOk(), hls = hlsOk();
    var i, u, direct = r.direct || [];
    for (i = 0; i < direct.length; i++) {
      u = direct[i];
      if (https && /^http:/i.test(u)) { blocked = true; continue; }      // gemischte Inhalte blockt der Browser
      if (/\.m3u8(\?|$)/i.test(u)) { if (hls) { out.push({ kind: 'native', url: u }); } continue; }
      if (mse) { out.push({ kind: 'mpegts', url: u }); }
      out.push({ kind: 'native', url: u });
    }
    var proxyUrl = null;
    if (r.proxy) {
      u = proxyUrl = window.location.protocol + '//' + window.location.host + r.proxy;
      out.push({ kind: mse ? 'mpegts' : 'native', url: u, proxy: true });
    }
    return { list: out, blocked: blocked, proxyUrl: mse ? proxyUrl : null, audioFix: !!r.audioFix };
  }
  function startStream(r) {
    stopPlayer();
    if (IS_TV && document[HIDDEN]) { parked = S.playing; return; }        // inzwischen im Hintergrund: erst beim Zurückkommen
    var c = playCandidates(r), gen = playGen;
    if (c.audioFix && c.proxyUrl && aacKnown(S.playing)) {
      c.list.unshift({ kind: 'mpegts', url: c.proxyUrl + '&a=aac', proxy: true, aac: true });
    }
    placeVideo();
    if (!c.list.length) {
      toast(c.blocked ? 'Der Anbieter sendet nur über http – das blockiert der Browser auf dieser https-Seite. ' +
        'In der Verwaltung (Hilfe → Fernseher im Browser) das Durchreichen erlauben oder die Apps verwenden.' : 'Dieser Sender lässt sich im Browser nicht abspielen.', 10);
      return;
    }
    tryCandidate(c, 0, gen);
  }
  /** Ton im Dolby-Format (AC-3/E-AC-3) spielt der Browser nicht: kein Fehler der Quelle, also nicht umschalten,
      sondern den Ton am Server umwandeln lassen (ffmpeg) bzw. notfalls Bild ohne Ton. */
  function aacKey(ch) { return (S.source || '') + ':' + (ch ? ch.i : ''); }
  function aacKnown(ch) {
    try { return !!JSON.parse(store('sd.aac') || '{}')[aacKey(ch)]; } catch (e) { return false; }
  }
  function aacRemember(ch) {
    var m = {};
    try { m = JSON.parse(store('sd.aac') || '{}'); } catch (e) { m = {}; }
    var keys = Object.keys(m);
    if (keys.length > 300) { for (var i = 0; i < 100; i++) { delete m[keys[i]]; } }
    m[aacKey(ch)] = 1;
    store('sd.aac', JSON.stringify(m));
  }
  function audioUnsupported(detail, info) {
    var m = (info && info.msg) || '';
    return detail === 'MediaMSEError' && /addSourceBuffer/.test(m) && /audio/i.test(m);
  }
  function audioFallback(c, cand, gen) {
    var list = [];
    if (S.playing) { aacRemember(S.playing); }
    if (!cand.aac && c.audioFix && c.proxyUrl) { list.push({ kind: 'mpegts', url: c.proxyUrl + '&a=aac', proxy: true, aac: true }); }
    if (!cand.noAudio) { list.push({ kind: 'mpegts', url: cand.url, proxy: cand.proxy, noAudio: true }); }
    if (!list.length) { return false; }
    // erst nach dem Fehler-Ereignis wechseln (nicht den Player in seinem eigenen Ereignis zerstören), dann kurz warten:
    // viele Anbieter erlauben nur eine Verbindung – die alte muss erst weg sein
    setTimeout(function () {
      if (gen !== playGen) { return; }
      if (player) { try { player.unload(); player.detachMediaElement(); player.destroy(); } catch (e) { /* weg */ } player = null; }
      setTimeout(function () { tryCandidate({ list: list, blocked: c.blocked, proxyUrl: c.proxyUrl, audioFix: c.audioFix, audioOnly: true }, 0, gen); }, 1200);
    }, 0);
    return true;
  }
  /** Abbruch während der Wiedergabe: einmal neu verbinden, kommt es gleich wieder, eine andere Quelle. */
  function onDrop(detail) {
    var t = Date.now(), ch = S.playing;
    if (ch && (!S.lastDrop || t - S.lastDrop > 60000)) {
      S.lastDrop = t;
      toast('Verbindung unterbrochen – verbinde neu …', 4);
      S.playing = null;
      play(ch, S.playList, S.playIdx, true);
    } else if (!tryOtherSource()) { toast('Wiedergabe: ' + detail + ' – Sender nochmal wählen.'); }
  }
  function tryCandidate(c, n, gen) {
    if (gen !== playGen) { return; }
    if (n >= c.list.length) {
      if (c.audioOnly) { toast('Dieser Sender lässt sich im Browser nicht abspielen (Tonformat) – bitte die Apps verwenden.', 10); return; }
      if (c.list.length && tryOtherSource()) { return; }
      toast('Wiedergabe nicht möglich – der Anbieter erlaubt diesen Browser nicht' +
        (c.blocked ? ' (nur http).' : '.') + ' Sender nochmal wählen oder die Apps verwenden.');
      return;
    }
    var cand = c.list[n], v = $('video'), settled = false;
    if (player) {
      try { player.unload(); player.detachMediaElement(); player.destroy(); } catch (e) { /* weg */ }
      player = null;
    }
    function fail() {
      if (settled || gen !== playGen) { return; }
      settled = true;
      if (playTimer) { clearTimeout(playTimer); playTimer = null; }
      tryCandidate(c, n + 1, gen);
    }
    v.onplaying = function () {
      if (gen !== playGen) { return; }
      settled = true;
      if (!S.since) { S.since = Date.now(); }
      if (!W.on) { W = { on: true, pos: -1, at: Date.now(), moves: 0 }; }
      if (playTimer) { clearTimeout(playTimer); playTimer = null; }
      S.playMode = cand.proxy ? 'proxy' : cand.kind;
      if (cand.noAudio) { toast('Ton im Dolby-Format kann der Browser nicht abspielen – Bild ohne Ton. Mit Ton: StreamDock-App.', 10); }
    };
    // Läuft es über den Browser selbst (HLS), meldet auch nur er einen späteren Abbruch; mpegts.js hat eigene Ereignisse
    function broken(why) {
      if (gen !== playGen) { return; }
      if (!settled) { fail(); } else if (cand.kind === 'native') { onDrop(why); }
    }
    v.onerror = function () { broken('Abbruch'); };
    v.onended = function () { if (settled) { broken('Stream beendet'); } };
    playTimer = setTimeout(fail, cand.aac ? 15000 : cand.kind === 'mpegts' ? 9000 : 12000);
    if (cand.kind === 'mpegts') {
      v.removeAttribute('src');
      // Kein Nachspringen zum Live-Rand: Anbieter schicken anfangs einen Vorrat (oft 20–30 s) und danach in Schüben –
      // mit „Latency Chasing“ sprang das Bild ständig nach vorn und lief mit 0,5 s Puffer leer (Ruckeln).
      var ds = { type: 'mpegts', isLive: true, url: cand.url };
      if (cand.noAudio) { ds.hasAudio = false; }
      player = window.mpegts.createPlayer(ds,
        { enableWorker: false, lazyLoad: false, liveBufferLatencyChasing: false, enableStashBuffer: true,
          stashInitialSize: 1024 * 1024, autoCleanupSourceBuffer: true });
      player.attachMediaElement(v);
      var mine = player, audioDone = false;
      player.on(window.mpegts.Events.ERROR, function (type, detail, info) {
        if (gen !== playGen || mine !== player) { return; }
        if (audioUnsupported(detail, info)) {            // Tonformat – nicht die Quelle wechseln
          if (audioDone || cand.noAudio) { return; }     // ohne Ton gewollt: Bild läuft trotzdem
          audioDone = settled = true;
          if (playTimer) { clearTimeout(playTimer); playTimer = null; }
          if (!audioFallback(c, cand, gen)) { toast('Dieser Sender lässt sich im Browser nicht abspielen (Tonformat) – bitte die Apps verwenden.', 10); }
          return;
        }
        if (audioDone) { return; }                        // Folgefehler nach dem Ton-Problem
        if (!settled) { fail(); return; }
        onDrop(detail);
      });
      // Anbieter beendet den Live-Stream (Verbindung zu): wie ein Abbruch behandeln, sonst bleibt das Bild stehen
      player.on(window.mpegts.Events.LOADING_COMPLETE, function () {
        if (gen !== playGen || mine !== player || audioDone) { return; }
        if (!settled) { fail(); return; }
        onDrop('Stream beendet');
      });
      player.load();
      var p = player.play();
      if (p && p['catch']) { p['catch'](function () { /* Autoplay */ }); }
    } else {
      v.src = cand.url;
      var q = v.play();
      if (q && q['catch']) { q['catch'](function () { /* Autoplay bzw. Fehler kommt über onerror */ }); }
    }
  }
  /** Wo das Bild hingehört: Vollbild, oben rechts oder – bei Filmen und Serien – klein unten links. */
  function placeVideo() {
    var v = $('video');
    if (F) { v.className = 'full'; }
    else if (S.playing) { v.className = S.watching ? 'full' : inVod() ? 'corner' : 'preview'; }
    vodSize();
  }
  var osdTimer = null;
  function watch(on) {
    S.watching = on;
    if (!on) { startNow(); }                              // gerade umgeschaltet und gleich zurück
    document.body.className = on ? 'watching' : '';
    if (S.playing) { placeVideo(); }
    show('osd', on);
    show('olist', false);
    if (on) { osd(); } else { hero(S.heroCh); focusChanged(); }
  }
  function osdFill() {
    var ch = S.playing;
    if (!ch || typed) { return; }                         // gerade wird eine Nummer getippt
    $('ologo').innerHTML = logoHtml(ch);
    $('otitle').textContent = (S.playList.length > 1 ? S.playIdx + 1 + ' \u00a0' : '') + ch.n;
    var cn = curNext(progs(ch)), p = cn[0], x = cn[1];
    $('onow').textContent = p ? hhmm(p[0]) + ' – ' + hhmm(p[1]) + '   ' + p[2] : '';
    $('obar').firstChild.style.width = p ? pct(p) + '%' : '0';
    $('onext').textContent = x ? 'Danach  ' + hhmm(x[0]) + '  ' + x[2] : '';
    $('ohint').textContent = '▲▼ Sender wechseln · ' + (lastSeen() ? '▶ zurück zu ' + lastName() + ' · ' : '') + 'OK Senderliste · ' + (ch.a ? 'OK lang: von Anfang an · ' : '') + 'Zurück = Übersicht';
  }
  function osd() {
    osdFill();
    needNN([S.playing]);
    show('oinfo', true);
    clearTimeout(osdTimer);
    osdTimer = setTimeout(function () { if (!visible('olist')) { show('oinfo', false); } }, 5000);
  }
  function zap(d) {
    var n = S.playList.length;
    if (n < 2) { return; }
    var i = (S.playIdx + d + n) % n;
    soon(S.playList[i], S.playList, i, S.playGroup);
  }
  /** Sendernummer mit den Zifferntasten, gezählt wie in der Senderliste; 0 = letzter Sender. */
  var typed = '', typedTimer = null;
  function digit(d) {
    var n = S.playList.length;
    show('olist', false);
    if (!typed && d === 0) { toLast(); return; }
    if (n < 2) { return; }
    typed += d;
    var ch = S.playList[+typed - 1];
    show('oinfo', true);
    clearTimeout(osdTimer);
    $('ologo').innerHTML = ch ? logoHtml(ch) : '';
    $('otitle').textContent = typed + ' \u00a0' + (ch ? ch.n : '–');
    $('onow').textContent = ''; $('onext').textContent = ''; $('obar').firstChild.style.width = '0';
    clearTimeout(typedTimer);
    if (+typed * 10 > n) { goNumber(); } else { typedTimer = setTimeout(goNumber, 1800); }
  }
  function goNumber() {
    var t = typed, i = +typed - 1, ch = S.playList[i];
    dropNumber();
    if (!ch) { toast(t + ' gibt es nicht – die Liste hat ' + S.playList.length + ' Sender'); osd(); return; }
    if (i === S.playIdx) { osd(); } else { begin(ch, S.playList, i, false, S.playGroup); }
  }
  function dropNumber() { typed = ''; clearTimeout(typedTimer); }
  function watchKey(k) {
    if (typed) {
      if (k === 'ok') { goNumber(); return; }
      dropNumber();
      if (k === 'back') { osd(); return; }
    }
    if (visible('olist')) {
      if (k === 'up') { L.osd.step(-1); } else if (k === 'down') { L.osd.step(1); }
      else if (k === 'pgup') { L.osd.page(-1); } else if (k === 'pgdn') { L.osd.page(1); }
      else if (k === 'ok') { var ch = L.osd.cur(); show('olist', false); if (ch) { play(ch, S.playList, L.osd.index); } }
      else if (k === 'back' || k === 'left') { show('olist', false); }
      return;
    }
    if (k === 'menu') { if (S.playing) { channelMenu(S.playing, S.playList, S.playIdx, S.playGroup); } return; }
    if (k === 'up' || k === 'pgup') { zap(-1); }
    else if (k === 'down' || k === 'pgdn') { zap(1); }
    else if (k === 'info' || (k === 'right' && !toLast())) { osd(); }
    else if (k === 'ok') {
      if (S.playList.length > 1) {
        show('olist', true);
        L.osd = new List($('olist'), 64, function (ch, i) {
          return '<span class="lg logo" style="left:16px;top:5px">' + logoHtml(ch) + '</span><span class="nm" style="left:128px;top:13px;width:600px">' +
            (i === S.playIdx ? '▶ ' : '') + (i + 1) + ' &nbsp;' + esc(ch.n) + '</span>';
        }, { height: 680, onClick: function (ch, i) { show('olist', false); if (ch) { play(ch, S.playList, i); } },
          onMenu: function (ch, i) { show('olist', false); channelMenu(ch, S.playList, i, S.playGroup); } });
        L.osd.el.style.paddingTop = '10px';
        L.osd.set(S.playList);
        L.osd.index = S.playIdx;
        L.osd.draw();
      } else { osd(); }
    }
    else if (k === 'back') { watch(false); }
  }

  // ---------------------------------------------------------------- Filme und Serien: Kategorien | Bilder, dann Angaben und Folgen
  var FIND = '*suche', PAGE = 100, V = null, VOD = {};
  function inVod() { return S.section === 'movie' || S.section === 'series'; }
  function vodReset() { VOD = {}; V = null; }
  function vodWord(kind) { return kind === 'series' ? 'Serien' : 'Filme'; }
  /** Auf einer https-Seite zeigt der Browser keine http-Bilder: Die kommen dann über den Server. */
  function vodQuery(o) {
    o.s = S.source; o.k = S.section;
    if (window.location.protocol === 'https:') { o.img = 1; }
    return qs(o);
  }

  /** Bilder in Reihen. Es gibt nur die sichtbaren (und die nächste Reihe), geladen wird seitenweise. */
  function Grid(el, opts) {
    this.el = el; this.opts = opts; this.cols = 7; this.rows = 3; this.cw = 187; this.ch = 296;
    this.items = []; this.total = 0; this.index = 0; this.top = 0; this.pages = {}; this.cells = {}; this.active = false; this.empty = ''; this.timer = null;
    el.sdList = this;
    var self = this, hold = null, held = false;
    function at(e) { var t = attrUp(e.target, 'data-i', el); return t ? +t.getAttribute('data-i') : -1; }
    function menu(i) {
      if (i < 0 || !self.items[i]) { return false; }
      self.go(i); opts.onMenu(self.items[i]);
      return true;
    }
    el.onclick = function (e) {
      if (held) { held = false; return; }
      var i = at(e);
      if (i >= 0) { self.go(i); if (self.items[i]) { opts.onClick(self.items[i]); } }
    };
    el.oncontextmenu = function (e) { if (menu(at(e))) { e.preventDefault(); } };
    function start(e) {
      var i = at(e);
      held = false; clearTimeout(hold);
      if (i >= 0 && !(e.button > 0)) { hold = setTimeout(function () { held = menu(i); }, 650); }
    }
    function end() { clearTimeout(hold); }
    el.addEventListener('mousedown', start); el.addEventListener('touchstart', start);
    el.addEventListener('mouseup', end); el.addEventListener('mouseleave', end); el.addEventListener('touchend', end); el.addEventListener('touchmove', end);
  }
  Grid.prototype.set = function (total, items, index) {
    this.total = total; this.items = items || []; this.pages = {}; this.cells = {}; this.top = 0;
    for (var p = 0; p * PAGE < this.items.length; p++) { this.pages[p] = 1; }
    this.index = Math.max(0, Math.min(index || 0, total - 1));
    this.el.innerHTML = '';
    this.draw();
  };
  Grid.prototype.fill = function (from, items) {
    for (var i = 0; i < items.length; i++) { this.items[from + i] = items[i]; }
    this.draw();
  };
  Grid.prototype.cur = function () { return this.items[this.index]; };
  Grid.prototype.go = function (i) {
    if (i < 0 || i >= this.total || i === this.index) { return false; }
    this.index = i; this.draw();
    return true;
  };
  /** Eine Reihe weiter, am Ende wieder von vorn – nicht bei gehaltener Taste (wie in den Listen). */
  Grid.prototype.row = function (d) {
    var last = this.total - 1, i = this.index + d * this.cols, col = this.index % this.cols;
    if (i >= 0 && i <= last) { return this.go(i); }
    if (d > 0 && Math.floor(last / this.cols) > Math.floor(this.index / this.cols)) { return this.go(last); }
    if (keyRepeat) { return false; }
    return this.go(d > 0 ? Math.min(col, last) : Math.min(Math.floor(last / this.cols) * this.cols + col, last));
  };
  Grid.prototype.move = function (d) {                     // Mausrad: reihenweise, bleibt an den Enden stehen
    var last = this.total - 1, i = this.index + d * this.cols;
    return this.go(i < 0 ? this.index % this.cols : i > last ? last : i);
  };
  Grid.prototype.page = function (d) { return this.move(d * this.rows); };
  Grid.prototype.need = function () {
    var self = this, a = this.top * this.cols, b = Math.min(this.total - 1, a + (this.rows + 2) * this.cols), p;
    clearTimeout(this.timer);
    this.timer = setTimeout(function () {
      for (p = Math.floor(a / PAGE); p <= Math.floor(b / PAGE); p++) {
        if (!self.pages[p]) { self.pages[p] = 1; self.opts.load(p * PAGE); }
      }
    }, keyRepeat ? 160 : 0);
  };
  Grid.prototype.touch = function (item) { for (var i in this.cells) { if (this.cells[i].sdItem === item) { this.cells[i].sdItem = null; } } this.draw(); };
  Grid.prototype.draw = function () {
    var n = this.total, row = Math.floor(this.index / this.cols), keep = {}, i, c, el = this.el, first, last;
    if (row < this.top) { this.top = row; }
    if (row >= this.top + this.rows) { this.top = row - this.rows + 1; }
    first = this.top * this.cols; last = Math.min(n, first + (this.rows + 1) * this.cols);
    for (i = first; i < last; i++) {
      c = this.cells[i];
      if (!c || c.sdItem !== this.items[i]) {
        if (c) { el.removeChild(c); }
        c = document.createElement('div');
        c.setAttribute('data-i', i);
        c.innerHTML = cellHtml(this.items[i]);
        c.sdItem = this.items[i];
        el.appendChild(c);
        this.cells[i] = c;
      }
      c.style.left = (i % this.cols * this.cw + 8) + 'px';
      c.style.top = ((Math.floor(i / this.cols) - this.top) * this.ch + 8) + 'px';
      c.className = 'cell' + (i === this.index ? ' sel' + (this.active ? '' : ' off') : '');
      keep[i] = 1;
    }
    for (i in this.cells) { if (!keep[i]) { el.removeChild(this.cells[i]); delete this.cells[i]; } }
    c = el.querySelector('.extra');
    if (!c) { c = document.createElement('div'); c.className = 'extra'; el.appendChild(c); }
    var rows = Math.ceil(n / this.cols), H = this.rows * this.ch, sh = Math.max(30, H * this.rows / Math.max(1, rows));
    c.innerHTML = !n ? '<div class="empty">' + esc(this.empty) + '</div>' : rows <= this.rows ? '' :
      '<div class="scroll" style="top:' + Math.round((H - sh) * this.top / (rows - this.rows)) + 'px;height:' + Math.round(sh) + 'px"></div>';
    if (this.opts.load) { this.need(); }
    if (this.opts.onMove) { this.opts.onMove(this.cur()); }
  };
  function share(p, d) { return d > 0 ? Math.max(3, Math.min(100, p * 100 / d)) : 0; }
  function posterHtml(it) {
    return '<div class="pi">' + (it.l ? '<img src="' + esc(it.l) + '" alt="" data-n="' + esc(it.n) + '">' : esc(it.n)) + '</div>' +
      (it.f ? '<span class="pstar">★</span>' : '') + (it.done ? '<span class="pdone">✓</span>' : '') +
      (it.p && !it.done ? '<span class="bar"><i style="width:' + share(it.p, it.d) + '%"></i></span>' : '');
  }
  function cellHtml(it) {
    return it ? '<div class="poster">' + posterHtml(it) + '</div><div class="ct">' + esc(it.n) + '</div>' : '<div class="poster"></div>';
  }
  function rowVodCat(c) {
    var find = c.i === FIND, cur = V && V.cat === c.i;
    return '<span class="nm' + (cur ? ' acc' : '') + '" style="left:16px;top:8px;width:' + (find ? 370 : 306) + 'px;font-size:26px">' +
      (c.i === '*fav' ? '★ ' : c.i === '*weiter' ? '▶ ' : '') + esc(find && V && V.query ? 'Suche: „' + V.query + '“' : c.n) + '</span>' +
      (find ? '' : '<span class="sm" style="left:322px;top:12px;width:66px;text-align:right;color:#626b75">' + c.k + '</span>');
  }

  function showVod(kind) {
    S.section = kind; S.focus = 'cats';
    V = VOD[kind] || (VOD[kind] = { cats: [], cat: null, query: '', found: null, index: 0 });
    V.detail = null; V.gen = (V.gen || 0) + 1;
    layout('vod');
    $('brand').textContent = 'STREAMDOCK  ·  ' + vodWord(kind).toUpperCase();
    var timer = null;
    L.cats = new List($('Vc'), 52, rowVodCat, { height: 910, onMove: function () { clearTimeout(timer); timer = setTimeout(function () { vodOpen(false); }, 300); vodFocus(S.focus); },
      onClick: function (c) { clearTimeout(timer); if (c && c.i === FIND) { vodAsk(); } else { vodOpen(true); vodFocus('grid'); } } });
    L.grid = new Grid($('Vg'), { load: vodLoad, onClick: vodDetail, onMenu: vodMenu, onMove: function () { V.index = L.grid ? L.grid.index : 0; vodTitle(); } });
    vodSize();
    vodCats(V.cats.length > 0);
  }
  /** Läuft ein Sender weiter, steht sein Bild unter den Kategorien – dann ist die Liste kürzer. */
  function vodSize() {
    if (!inVod() || !L.cats || !$('Vc')) { return; }
    var h = S.playing ? 676 : 926;
    if (V.height === h && L.cats.rows === Math.floor((h - 16) / 52)) { return; }
    V.height = h;
    $('vg').style.height = h + 'px'; $('Vc').style.height = (h - 16) + 'px';
    L.cats.rows = Math.floor((h - 16) / 52);
    L.cats.draw();
  }
  /** Kategorien holen. Beim ersten Mal lädt der Server die ganze Liste vom Anbieter – das dauert, also immer wieder fragen. */
  function vodCats(quiet) {
    var mine = V, gen = V.gen;
    if (!quiet) { L.grid.empty = vodWord(S.section) + ' werden geladen …'; L.grid.draw(); }
    clearTimeout(V.wait);
    api('GET', '/api/v1/tv/vod/categories?' + vodQuery({})).then(function (r) {
      if (V !== mine || gen !== V.gen || !inVod()) { return; }
      if (r.loading) {
        if (V.asked) { L.grid.empty = 'Der Server holt die Liste vom Anbieter – beim ersten Mal kann das eine Minute dauern …'; L.grid.draw(); }
        V.asked = true;
        V.wait = setTimeout(function () { vodCats(true); }, 1200);
        return;
      }
      V.cats = [{ i: FIND, n: 'Suchen …' }].concat(r.cats);
      var want = V.cat || store('sd.vcat.' + S.section), idx = r.cats.length ? 1 : 0, i;
      for (i = 0; i < V.cats.length; i++) { if (V.cats[i].i === want && (want !== FIND || V.found)) { idx = i; } }
      L.cats.items = V.cats;
      L.cats.index = idx;
      L.cats.draw();
      if (!r.cats.length) {
        V.cats = []; V.cat = null;
        L.grid.empty = 'Dieser Anbieter hat hier keine ' + vodWord(S.section) + '.';
        L.grid.set(0);
      } else { vodOpen(false, true); }
      vodFocus(S.focus);
    }, function (e) {
      if (V !== mine || !inVod()) { return; }
      L.grid.empty = e.message; L.grid.set(0);
    });
  }
  function vodOpen(now, again) {
    var c = L.cats && L.cats.cur();
    if (!inVod() || !c || (V.cat === c.i && !again)) { return; }
    var back = V.cat === c.i ? V.index : 0;               // beim Zurückkommen dort weiter, wo man war
    if (c.i === FIND) {
      if (!V.found) { return; }
      V.cat = FIND; L.cats.draw();
      L.grid.empty = 'Nichts gefunden.';
      L.grid.set(V.found.length, V.found.slice(), back);
      return;
    }
    V.cat = c.i; V.gen++;
    store('sd.vcat.' + S.section, c.i);
    L.cats.draw();
    L.grid.empty = 'Hier ist nichts (mehr).';
    L.grid.set(c.k, null, back);
  }
  function vodLoad(from) {
    var mine = V, gen = V.gen, cat = V.cat;
    api('GET', '/api/v1/tv/vod/items?' + vodQuery({ c: cat, o: from, n: PAGE })).then(function (r) {
      if (V !== mine || gen !== V.gen || !inVod()) { return; }
      if (r.total !== L.grid.total) {
        L.grid.total = r.total;
        L.grid.index = Math.max(0, Math.min(L.grid.index, r.total - 1));
      }
      L.grid.fill(from, r.items);
    }, function (e) { if (V === mine && gen === V.gen) { L.grid.pages[from / PAGE] = 0; toast(e.message); } });
  }
  function vodTitle() {
    if (!L.grid || !$('vt')) { return; }
    var c = null, it = L.grid.cur(), i;
    for (i = 0; i < V.cats.length; i++) { if (V.cats[i].i === V.cat) { c = V.cats[i]; } }
    $('vt').innerHTML = !c || !L.grid.total ? '' : '<span class="dim">' + esc(c.i === FIND ? 'Suche „' + V.query + '“' : c.n) + '  ·  ' + (S.focus === 'grid' ? (L.grid.index + 1) + ' von ' : '') +
      L.grid.total + '</span>' + (S.focus === 'grid' && it ? '<span class="vname">' + esc(it.n) + '</span>' : '');
  }
  function vodFocus(f) {
    if (f === 'grid' && !L.grid.total) { f = 'cats'; }
    if (V.detail) { S.focus = 'grid'; detailFocus(); return; }
    S.focus = f;
    if (L.cats) { L.cats.active = f === 'cats'; L.cats.draw(); }
    if (L.grid && L.grid.active !== (f === 'grid')) { L.grid.active = f === 'grid'; L.grid.draw(); }
    vodTitle();
    keys('', '', 'Suchen', S.playing ? 'Vollbild' : '', f === 'cats' ? posHint(L.cats, '▶ / OK ' + vodWord(S.section) + '  ·  ◀ Seitenleiste') : 'OK öffnen  ·  OK lang: Menü  ·  Zurück = Kategorien');
  }
  function vodKey(k) {
    if (V.detail) { detailKey(k); return; }
    if (k === 'yellow') { vodAsk(); return; }
    if (k === 'blue') { if (S.playing) { watch(true); } return; }
    var g = L.grid, l = L.cats, c;
    if (S.focus !== 'grid') {
      c = l.cur();
      if (k === 'up') { l.step(-1); } else if (k === 'down') { l.step(1); }
      else if (k === 'pgup') { l.page(-1); } else if (k === 'pgdn') { l.page(1); }
      else if (k === 'ok' && c && c.i === FIND) { vodAsk(); }
      else if (k === 'ok' || k === 'right') { vodOpen(true); vodFocus('grid'); }
      else if (k === 'left' || k === 'back') { railOpen(); }
      return;
    }
    if (k === 'up') { g.row(-1); } else if (k === 'down') { g.row(1); }
    else if (k === 'pgup') { g.page(-1); } else if (k === 'pgdn') { g.page(1); }
    else if (k === 'left') { if (g.index % g.cols) { g.go(g.index - 1); } else if (!keyRepeat) { vodFocus('cats'); } }
    else if (k === 'right') { if (g.index % g.cols < g.cols - 1) { g.go(g.index + 1); } }
    else if (k === 'ok') { if (g.cur()) { vodDetail(g.cur()); } }
    else if (k === 'menu') { if (g.cur()) { vodMenu(g.cur()); } }
    else if (k === 'back') { vodFocus('cats'); }
  }
  function vodAsk() {
    if (!V.cats.length) { return; }
    promptText(vodWord(S.section) + ' suchen', function (text) {
      if (!text) { return; }
      var mine = V;
      busy('Suche …');
      api('GET', '/api/v1/tv/vod/search?' + vodQuery({ q: text })).then(function (r) {
        busy(false);
        if (V !== mine || !inVod() || V.detail) { return; }
        V.query = text; V.found = r.items; V.cat = null; V.index = 0; V.gen++;
        L.cats.index = 0;
        vodOpen(true);
        vodFocus('grid');
        if (!r.items.length) { toast('Nichts gefunden für „' + text + '“'); }
      }, function (e) { busy(false); toast(e.message); });
    }, { text: 'Titel oder ein Teil davon, dann OK.' });
  }
  function vodMenu(it) {
    var items = [{ label: 'Öffnen', v: 'open' }, { label: it.f ? 'Aus Favoriten entfernen' : 'Zu Favoriten …', v: 'fav' }];
    if (it.p || (S.section === 'series' && V.cat === '*weiter')) { items.push({ label: 'Als ungesehen markieren', v: 'unseen' }); }
    choose(it.n, items, function (x) {
      if (!x) { return; }
      if (x.v === 'open') { vodDetail(it); }
      else if (x.v === 'fav') { later(function () { vodFavorite(it, !!it.f); }); }
      else { vodUnseen(it); }
    }, it.c || '');
  }
  function vodChanged() { V.stale = true; if (!V.detail) { vodRefresh(); } }
  /** Etwas angesehen oder gemerkt: „Weiterschauen“ und „Favoriten“ stimmen nicht mehr. */
  function vodRefresh() { V.stale = false; vodCats(true); }
  function vodUnseen(it) {
    api('POST', '/api/v1/tv/vod/unseen', { s: S.source, k: S.section, i: it.i }).then(function () {
      it.p = 0; it.done = false;
      L.grid.touch(it);
      if (V.detail) { vodDetail(it); }
      vodChanged();
    }, function (e) { toast(e.message); });
  }
  function vodFavorite(it, off) {
    function save(group) {
      api('POST', '/api/v1/tv/vod/favorite', { s: S.source, k: S.section, i: it.i, group: group }).then(function (r) {
        it.f = r.groups.length ? 1 : 0;
        toast(group === null ? '„' + it.n + '“ aus den Favoriten entfernt' : '„' + it.n + '“ in „' + group + '“ – auf allen Geräten', 6);
        L.grid.touch(it);
        if (V.detail && V.detail.item === it) { V.detail.info.groups = r.groups; detailDraw(); }
        vodChanged();
      }, function (e) { toast(e.message); });
    }
    if (off) { save(null); return; }
    var items = S.groups.map(function (g) { return { label: g.name, v: g.name }; });
    items.push({ label: '+ Neue Gruppe …', v: null });
    choose('„' + it.n + '“ hinzufügen zu …', items, function (x) {
      if (!x) { return; }
      if (x.v !== null) { save(x.v); return; }
      later(function () { promptText('Name der neuen Favoriten-Gruppe', function (name) { if (name) { save(name); } }); });
    });
  }

  // ---------------------------------------------------------------- Angaben zum Film bzw. zur Serie, Folgen
  function vodDetail(it) {
    var mine = V, old = V.detail && V.detail.item === it ? V.detail : null;      // nach dem Ansehen: nur auffrischen
    V.detail = { item: it, info: old ? old.info : null, btn: 0, focus: old ? old.focus : 'btn', season: old ? old.season : null, seasons: [] };
    $('main').className = 'vod open';
    show('vl', false); show('vd', true);
    detailDraw();
    detailFocus();
    api('GET', '/api/v1/tv/vod/info?' + vodQuery({ i: it.i })).then(function (r) {
      if (V !== mine || !V.detail || V.detail.item !== it) { return; }
      var d = V.detail, e;
      d.info = r;
      it.p = r.item.p; it.d = r.item.d; it.done = r.item.done; if (!it.l) { it.l = r.item.l; }
      if (r.episodes) {
        e = r.episodes[r.next];
        d.season = e ? e.s : null;
      }
      detailDraw();
      if (r.episodes && r.episodes.length) { L.eps.index = Math.max(0, L.eps.items.indexOf(e)); L.eps.draw(); }
      detailFocus();
    }, function (e) {
      if (V !== mine || !V.detail || V.detail.item !== it) { return; }
      vodBack();
      toast(e.message, 8);
    });
  }
  function vodBack() {
    V.detail = null; delete L.eps;
    $('main').className = 'vod';
    show('vd', false); show('vl', true);
    L.grid.draw();
    vodFocus('grid');
    if (V.stale) { vodRefresh(); }
  }
  /** Film zu: Angaben auffrischen – ist man inzwischen schon weiter zurück, die Übersicht. */
  function vodSeen(it) {
    if (V && V.detail && V.detail.item === it) { vodDetail(it); } else if (V && inVod() && L.grid) { vodRefresh(); }
  }
  function epName(e) { return 'S' + e.s + ' E' + e.e; }
  function detailButtons() {
    var d = V.detail, r = d.info, it = d.item, out = [], e;
    if (!r) { return out; }
    if (r.episodes) {
      e = r.episodes[r.next];
      if (e) { out.push({ v: 'play', label: (r.begun ? 'Weiter mit ' : '▶  Abspielen: ') + epName(e) + (e.p && !e.done ? ' ab ' + clock(e.p) : '') }); }
    } else if (it.p >= 60 && !it.done) {
      out.push({ v: 'play', label: '▶  Weiter ab ' + clock(it.p) }, { v: 'again', label: 'Von vorn' });
    } else { out.push({ v: 'again', label: '▶  Abspielen' }); }
    out.push({ v: 'fav', label: r.groups.length ? '★  Favorit entfernen' : 'Zu Favoriten …' });
    if (r.episodes ? r.begun : it.p) { out.push({ v: 'unseen', label: 'Als ungesehen markieren' }); }
    return out;
  }
  function detailDraw() {
    var d = V.detail, r = d.info, it = d.item, series = S.section === 'series', h = [], i, b, seasons = [], eps = (r && r.episodes) || [];
    $('vp').innerHTML = '<div class="pi">' + (it.l ? '<img src="' + esc(it.l) + '" alt="" data-n="' + esc(it.n) + '">' : esc(it.n)) + '</div>';
    $('vn').textContent = it.n;
    $('vf').textContent = !r ? 'Lade Angaben …' : r.facts || (r.plot || series ? '' : 'Der Anbieter hat dazu keine Angaben.');
    $('vtext').textContent = r ? r.plot : '';
    $('vc').textContent = r ? [r.director ? 'Regie: ' + r.director : '', r.cast ? 'Mit ' + r.cast : ''].filter(function (x) { return x; }).join('  ·  ') : '';
    $('vd').className = series ? 'series' : '';
    b = detailButtons();
    d.btn = Math.max(0, Math.min(d.btn, b.length - 1));
    for (i = 0; i < b.length; i++) { h.push('<span class="button' + (d.focus === 'btn' && i === d.btn ? ' focus' : '') + '" data-b="' + i + '">' + esc(b[i].label) + '</span>'); }
    $('vb').innerHTML = h.join('');
    if (!series) { return; }
    for (i = 0; i < eps.length; i++) { if (seasons.indexOf(eps[i].s) < 0) { seasons.push(eps[i].s); } }
    d.seasons = seasons;
    h = [];
    for (i = 0; i < seasons.length; i++) { h.push('<span class="tab' + (seasons[i] === d.season ? ' cur' : '') + '" data-s="' + i + '">Staffel ' + seasons[i] + '</span>'); }
    var at = seasons.indexOf(d.season), from = Math.max(0, Math.min(at - 4, seasons.length - 8));
    $('vs').innerHTML = h.slice(from, from + 8).join('') + (seasons.length > 8 ? '<span class="tabmore">' + (at + 1) + ' / ' + seasons.length + '</span>' : '');
    if (!L.eps || L.eps.el !== $('Ve')) {
      L.eps = new List($('Ve'), 58, rowEpisode, { height: 406, onMove: function () { detailKeys(); }, onClick: function (e) { d.focus = 'eps'; if (e) { playEpisode(e); } },
        empty: '' });
    }
    L.eps.opts.empty = r ? 'Der Anbieter hat dazu keine Folgen.' : '';
    var list = eps.filter(function (e) { return e.s === d.season; });
    if (L.eps.season !== d.season || L.eps.items.length !== list.length) { L.eps.index = 0; L.eps.top = 0; }
    L.eps.season = d.season;
    L.eps.items = list;
    L.eps.draw();
  }
  function rowEpisode(e) {
    var len = e.d2 || e.d, t = e.t.replace(/^.*?\bS\d+\s*E\d+\b[\s:.\-–]*/i, '');       // „Serie - S01E03 - Titel“ → „Titel“
    return '<span class="num" style="left:8px;top:14px;width:64px;font-size:26px">' + e.e + '</span>' +
      '<span class="nm" style="left:96px;top:9px;width:850px;font-size:28px">' + esc(t || 'Folge ' + e.e) + '</span>' +
      (e.p && !e.done ? '<span class="bar" style="left:970px;top:26px;width:130px"><i style="width:' + share(e.p, len) + '%"></i></span>' : '') +
      (e.done ? '<span class="sm acc" style="left:1070px;top:14px;width:30px">✓</span>' : '') +
      (len ? '<span class="sm" style="left:1120px;top:14px;width:140px;text-align:right">' + Math.round(len / 60) + ' Min.</span>' : '');
  }
  function detailKeys() {
    var d = V.detail;
    keys('', '', '', S.playing ? 'Vollbild' : '', d.focus === 'eps' ? posHint(L.eps, 'OK abspielen' + (d.seasons.length > 1 ? '  ·  ◀▶ Staffel' : '')) :
      '◀▶ wählen  ·  OK' + (S.section === 'series' ? '  ·  ▼ Folgen' : ''), 'Zurück');
  }
  function detailFocus() {
    var d = V.detail, b = $('vb').children, i;
    for (i = 0; i < b.length; i++) { b[i].className = 'button' + (d.focus === 'btn' && i === d.btn ? ' focus' : ''); }
    if (L.eps) { L.eps.active = d.focus === 'eps'; L.eps.draw(); }
    detailKeys();
  }
  function season(n) {
    var d = V.detail;
    if (n < 0 || n >= d.seasons.length) { return; }
    d.season = d.seasons[n];
    detailDraw(); detailFocus();
  }
  function detailKey(k) {
    var d = V.detail, b = detailButtons(), l = L.eps;
    if (k === 'back') { vodBack(); return; }
    if (k === 'blue') { if (S.playing) { watch(true); } return; }
    if (d.focus === 'eps') {
      if (k === 'up') { if (l.index === 0 && !keyRepeat) { d.focus = 'btn'; detailFocus(); } else { l.move(-1); } }
      else if (k === 'down') { l.move(1); }
      else if (k === 'pgup') { l.page(-1); } else if (k === 'pgdn') { l.page(1); }
      else if (k === 'left') { season(d.seasons.indexOf(d.season) - 1); } else if (k === 'right') { season(d.seasons.indexOf(d.season) + 1); }
      else if (k === 'ok') { if (l.cur()) { playEpisode(l.cur()); } }
      return;
    }
    if (k === 'left') { if (d.btn > 0) { d.btn--; detailFocus(); } }
    else if (k === 'right') { if (d.btn < b.length - 1) { d.btn++; detailFocus(); } }
    else if (k === 'down') { if (l && l.items.length) { d.focus = 'eps'; detailFocus(); } }
    else if (k === 'ok') { detailRun(b[d.btn]); }
  }
  function detailRun(b) {
    if (!b) { return; }
    var d = V.detail, it = d.item, r = d.info;
    if (b.v === 'fav') { vodFavorite(it, r.groups.length > 0); }
    else if (b.v === 'unseen') { vodUnseen(it); }
    else if (r.episodes) { playEpisode(r.episodes[r.next]); }
    else {
      filmStart({ k: 'movie', i: it.i, x: it.x, title: it.n, sub: r.facts, logo: it.l, dur: r.seconds, audio: r.audio, back: function () { vodSeen(it); } },
        b.v === 'play' ? it.p - 5 : 0);
    }
  }
  function playEpisode(e) {
    var d = V.detail, it = d.item, all = d.info.episodes, n = all.indexOf(e);
    function start(n, at) {
      var x = all[n], more = n + 1 < all.length;
      filmStart({ k: 'series', i: x.i, x: x.x, title: it.n, sub: epName(x) + '  ·  ' + x.t, logo: it.l, dur: x.d2 || x.d, audio: x.a, parent: it.i, last: !more,
        back: function () { vodSeen(it); }, next: more ? function () { start(n + 1, 0); } : null, prev: n ? function () { start(n - 1, 0); } : null }, at);
    }
    start(n, e.p >= 60 && !e.done ? e.p - 5 : 0);
  }
  $('content').addEventListener('click', function (e) {       // Angaben-Seite mit der Maus
    if (!inVod() || !V || !V.detail) { return; }
    var t = attrUp(e.target, 'data-b', this), d = V.detail;
    if (t) { d.focus = 'btn'; d.btn = +t.getAttribute('data-b'); detailFocus(); detailRun(detailButtons()[d.btn]); return; }
    t = attrUp(e.target, 'data-s', this);
    if (t) { season(+t.getAttribute('data-s')); }
  });

  // ---------------------------------------------------------------- Vergangene Sendungen (nur, wenn der Anbieter sie speichert)
  var RESERVE = 600;                                         // Sendungen fangen selten pünktlich an: so viele Sekunden kommen hinten dazu
  function pastList(ch, list, idx, group) {
    busy('Lade Sendungen …');
    api('GET', '/api/v1/tv/past?' + qs({ s: S.source, i: ch.i })).then(function (r) {
      busy(false);
      if (!r.shows.length) { toast('Von „' + ch.n + '“ ist gerade nichts gespeichert.', 6); return; }
      choose('Vergangene Sendungen: ' + ch.n, r.shows, function (p) {
        if (p) { playPast(ch, p, list, idx, group, p[4] >= 60 && !p[6] ? p[4] - 5 : 0); }
      }, 'Der Anbieter speichert ' + (r.days === 1 ? 'einen Tag' : r.days + ' Tage') + '.', function (p) {
        return '<span class="sm" style="left:16px;top:18px;width:170px">' + dayName(p[0]) + '  ' + hhmm(p[0]) + '</span>' +
          '<span class="nm" style="left:196px;top:12px;width:' + (p[4] ? 400 : 520) + 'px;font-size:28px">' + esc(p[2]) + '</span>' +
          (p[6] ? '<span class="sm acc" style="left:690px;top:17px;width:30px">✓</span>' : p[4] ? '<span class="bar" style="left:610px;top:29px;width:110px"><i style="width:' + share(p[4], p[5]) + '%"></i></span>' : '');
      });
    }, function (e) { busy(false); toast(e.message, 8); });
  }
  /** Gespeicherte Sendung p = [Beginn, Ende, Titel …] ansehen. Danach geht es dort weiter, wo man vorher war. */
  function playPast(ch, p, list, idx, group, at) {
    var before = S.playing ? { ch: S.playing, list: S.playList, idx: S.playIdx, group: S.playGroup } : null, big = S.watching;
    function live(c) { begin(c.ch, c.list, c.idx, false, c.group); }
    filmStart({
      k: 'past', i: ch.i, start: p[0], end: p[1] + RESERVE, endsAt: p[1], dur: p[1] + RESERVE - p[0], title: p[2], logo: ch.l, name: ch.n,
      sub: ch.n + '  ·  ' + dayName(p[0]) + '  ' + hhmm(p[0]) + ' – ' + hhmm(p[1]),
      back: function () { if (before) { live(before); } if (big && before) { watch(true); } else { focusChanged(); } },
      live: function () { live({ ch: ch, list: list, idx: idx, group: group }); watch(true); }
    }, at);
  }

  // ---------------------------------------------------------------- Film, Folge oder gespeicherte Sendung ansehen
  // F.list = Wege, die der Reihe nach versucht werden. „file“: Der Browser spult selbst. Sonst kommt ein Strom ab einer Stelle (F.base),
  // zum Spulen wird neu geöffnet.
  var F = null, filmGen = 0, filmBarTimer = null;
  function filmStart(f, at) {
    clearTimeout(zapTimer); zapTimer = null;
    noteSeen(); S.since = 0;
    if (F && !F.over) { filmNote(); }
    stopPlayer();
    S.playing = null; S.watching = false; parked = null;
    $('pvlabel').textContent = '';
    show('osd', false); show('olist', false);
    F = f;
    f.s = S.source; f.at = Math.max(0, at || 0); f.n = 0; f.list = null; f.goal = null; f.paused = false; f.ready = false; f.redo = 0; f.noted = Date.now(); f.presses = 0;
    document.body.className = 'watching';
    placeVideo();
    show('fosd', true);
    filmBar(6);
    filmOpen();
  }
  function httpsPage() { return window.location.protocol === 'https:'; }
  function full(path) { return window.location.protocol + '//' + window.location.host + path; }
  /** Kann der Browser diesen Ton? Fernseher können Dolby meist, PC-Browser selten. */
  function soundOk(codec) {
    var c = { ac3: 'ac-3', eac3: 'ec-3', dts: 'dtsc', truehd: 'mlpa' }[codec];
    if (!c) { return true; }
    try { return !!$('video').canPlayType('audio/mp4; codecs="' + c + '"') || (IS_TV && codec !== 'truehd'); } catch (e) { return false; }
  }
  function hevcOk() {
    try { return !!$('video').canPlayType('video/mp4; codecs="hvc1.1.6.L120.90"') || !!$('video').canPlayType('video/mp4; codecs="hev1.1.6.L120.90"'); } catch (e) { return true; }
  }
  /** Wege holen und mit dem ersten beginnen (bzw. mit dem, der schon einmal ging). */
  function filmOpen() {
    var f = F, gen = ++filmGen, past = f.k === 'past', q;
    f.ready = false;
    filmBar(past ? 6 : 4);
    if (past) {
      // Kann der Browser darin selbst spulen (HLS), gleich die ganze Sendung, sonst ab der gewünschten Minute
      f.at = Math.min(f.at, Math.max(0, filmSaved() - 30));
      var whole = !f.list || (f.list[f.n] && f.list[f.n].file), from = Math.floor((f.start + (whole ? 0 : f.at)) / 60) * 60;
      q = '/api/v1/tv/pasturl?' + qs({ s: f.s, i: f.i, a: from, m: Math.max(1, Math.ceil((f.end - from) / 60)) });
    } else { q = '/api/v1/tv/vod/playurl?' + qs({ s: f.s, k: f.k, i: f.i, x: f.x }); }
    api('GET', q).then(function (r) {
      if (F !== f || gen !== filmGen) { return; }
      // Bei diesem Anbieter fehlte schon einmal der Ton (Dolby): vorher nachsehen, statt den Film stumm anzufangen
      if (!past && !f.audio && !f.probe && r.repack && !IS_TV && store('sd.dolby.' + f.s)) {
        filmProbe(f, gen, function () { ready(r); });
        return;
      }
      ready(r);
    }, function (e) { if (F === f && gen === filmGen) { toast(e.message, 8); filmEnd(); } });
    function ready(r) {
      var ways = past ? pastWays(r) : fileWays(r, f), old = f.list && f.list[f.n], i;
      f.from = r.start || 0;
      if (!f.list && past) { var known = store('sd.past.' + f.s); for (i = 0; i < ways.length; i++) { if (ways[i].t === known) { f.n = i; } } f.first = f.n; f.tried = 0; }
      f.list = ways;
      if (old && ways[f.n] && ways[f.n].t !== old.t) { f.n = 0; }
      if (!ways.length) { filmFailed(); return; }
      // Für einen Strom gilt die Adresse nur ab der gewählten Minute: Der erste Versuch hat nach der ganzen Sendung gefragt
      if (past && !ways[f.n].file && f.at >= 60 && f.from <= f.start) { filmOpen(); return; }
      filmTry();
    }
  }
  /** Länge und Formate vom Server erfragen (er liest den Anfang der Datei). */
  function filmProbe(f, gen, then) {
    function got(r) {
      if (F !== f || gen !== filmGen) { return; }
      f.probe = r;
      if (r.seconds) { f.dur = r.seconds; }
      if (r.audio) { f.audio = r.audio; }
      then(r);
    }
    api('GET', '/api/v1/tv/vod/probe?' + qs({ s: f.s, k: f.k, i: f.i, x: f.x })).then(got, function () { got({ ok: false }); });
  }
  function fileWays(r, f) {
    var out = [], u = r.direct[0], mute = !soundOk(f.audio);       // Ton kann der Browser nicht: gleich umwandeln lassen
    if (!mute || !r.repack) {
      if (u && !(httpsPage() && /^http:/i.test(u))) { out.push({ t: 'direkt', url: u, file: true }); }
      if (r.proxy) { out.push({ t: 'server', url: full(r.proxy), file: true }); }
    }
    if (r.repack) {
      out.push({ t: 'mp4', url: full(r.proxy) + '&f=mp4', pack: true });
      if (mseOk()) { out.push({ t: 'ts', url: full(r.proxy) + '&f=ts', pack: true, ts: true }); }
    }
    return out;
  }
  function pastWays(r) {
    var out = [], ok = function (u) { return !(httpsPage() && /^http:/i.test(u)); }, d = r.direct;
    if (hlsOk() && ok(d[0])) { out.push({ t: 'hls', url: d[0], file: true }); }
    if (r.repack) { out.push({ t: 'mp4', url: full(r.proxy) + '&f=mp4' }); }
    if (mseOk()) {
      if (ok(d[1])) { out.push({ t: 'ts1', url: d[1], ts: true }, { t: 'ts2', url: d[2], ts: true }); }
      if (r.repack) { out.push({ t: 'tsneu', url: full(r.proxy) + '&f=ts', ts: true }); }
      if (r.proxy) { out.push({ t: 'tsserver', url: full(r.proxy), ts: true }); }
    }
    if (!mseOk() && ok(d[1])) { out.push({ t: 'nativ', url: d[1] }); }
    return out;
  }
  /** So viel von einer Sendung hat der Anbieter schon (sie kann ja noch laufen). */
  function filmSaved() { return Math.max(0, Math.min(F.end, Math.floor(now())) - F.start); }
  function filmTry() {
    var f = F, way = f.list[f.n], v = $('video'), over = false, gen, url;
    if (!way) { filmFailed(); return; }
    filmUnload();
    gen = ++filmGen;
    f.way = way; f.ready = false;
    function fail() {
      if (over || F !== f || gen !== filmGen) { return; }
      over = true;
      clearTimeout(f.timer);
      filmNextWay();
    }
    // Umpacken braucht Länge und Bildformat, wenn der Anbieter sie nicht genannt hat
    if (way.pack && !f.probe) {
      filmSay('Wird umgewandelt …');
      filmProbe(f, gen, function (r) { if (r.ok && r.video === 'hevc' && !hevcOk()) { filmFailed(); } else { filmTry(); } });
      return;
    }
    f.base = way.pack ? Math.floor(f.at) : f.k === 'past' ? f.from - f.start : 0;
    url = way.url + (way.pack ? '&t=' + f.base + (f.probe && f.probe.video === 'hevc' ? '&v=hevc' : '') : '');
    f.timer = setTimeout(fail, way.file ? 25000 : 35000);
    v.onloadedmetadata = function () {
      if (F !== f || gen !== filmGen) { return; }
      if (way.file && f.k !== 'past' && isFinite(v.duration) && v.duration > 1) { f.dur = v.duration; }
      if (way.file && f.at - f.base > 1) { try { v.currentTime = f.at - f.base; } catch (e) { /* erst, wenn es läuft */ } }
    };
    v.onplaying = function () {
      if (F !== f || gen !== filmGen) { return; }
      clearTimeout(f.timer);
      over = true;
      if (!f.ready) {
        f.ready = true; f.tried = 0; f.still = 0; f.seenPos = -1; f.opened = Date.now(); f.openedAt = filmPos();
        if (f.k === 'past') { store('sd.past.' + f.s, way.t); }
        if (way.file && f.at - f.base > 5 && v.currentTime < 2) { try { v.currentTime = f.at - f.base; } catch (e) { /* geht hier nicht */ } }
        if (way.file && !IS_TV && !f.heard) { setTimeout(function () { if (F === f && gen === filmGen) { filmListen(); } }, 2500); }
        if (f.paused) { v.pause(); }
        filmBar(5);
      }
    };
    v.onerror = function () { if (F !== f || gen !== filmGen) { return; } if (f.ready) { filmDrop(); } else { fail(); } };
    v.onended = function () { if (F === f && gen === filmGen) { if (f.ready) { filmDone(); } else { fail(); } } };
    if (way.ts) {
      player = window.mpegts.createPlayer({ type: 'mpegts', isLive: true, url: url },
        { enableWorker: false, lazyLoad: false, liveBufferLatencyChasing: false, enableStashBuffer: true, stashInitialSize: 1024 * 1024, autoCleanupSourceBuffer: true });
      player.attachMediaElement(v);
      player.on(window.mpegts.Events.ERROR, function () { if (F !== f || gen !== filmGen) { return; } setTimeout(function () { if (F === f && gen === filmGen) { if (f.ready) { filmDrop(); } else { fail(); } } }, 0); });
      player.load();
      var p = player.play();
      if (p && p['catch']) { p['catch'](function () { /* Autoplay */ }); }
    } else {
      v.src = url;
      var q = v.play();
      if (q && q['catch']) { q['catch'](function () { /* Fehler kommt über onerror */ }); }
    }
  }
  function filmUnload() {
    var v = $('video');
    v.onplaying = v.onerror = v.onended = v.onloadedmetadata = null;
    if (F) { clearTimeout(F.timer); }
    if (player) { try { player.pause(); player.unload(); player.detachMediaElement(); player.destroy(); } catch (e) { /* schon weg */ } player = null; }
    try { v.pause(); v.removeAttribute('src'); v.load(); } catch (e) { /* egal */ }
  }
  function filmNextWay() {
    var f = F;
    if (f.k === 'past') {
      // beginnt bei dem Weg, der zuletzt ging, und versucht dann alle anderen
      if (++f.tried >= f.list.length) { filmFailed(); return; }
      f.n = (f.n + 1) % f.list.length;
      filmOpen();
      return;
    }
    f.n++;
    if (f.n < f.list.length) { filmTry(); } else { filmFailed(); }
  }
  /** Geht gar nicht: sagen, woran es liegt. */
  function filmFailed() {
    var f = F, gen = ++filmGen;
    filmUnload();
    function say(r) {
      if (F !== f || gen !== filmGen) { return; }
      var names = { hevc: 'HEVC/H.265', mpeg4: 'DivX/Xvid', mpeg2video: 'MPEG-2', vc1: 'VC-1', av1: 'AV1' };
      toast(f.k === 'past' ? 'Diese Sendung hat dein Anbieter nicht (mehr) gespeichert – oder der Browser kann sie nicht abspielen.' :
        r && r.ok ? 'Dieses Format' + (names[r.video] ? ' (' + names[r.video] + ')' : '') + ' kann der Browser nicht abspielen – mit der StreamDock-App geht es.' :
        f.list && f.list.length ? 'Der Anbieter liefert das gerade nicht – später nochmal versuchen.' :
        'Der Anbieter sendet nur über http – das blockiert der Browser auf dieser https-Seite. Mit der StreamDock-App geht es.', 10);
      filmEnd();
    }
    if (f.k === 'past' || f.probe || !f.list || !f.list.length) { say(f.probe); } else { filmProbe(f, gen, say); }
  }
  /** Bild da, aber kein Ton entschlüsselt? Dann ist er in einem Format, das der Browser nicht kann – umwandeln lassen. */
  function filmListen() {
    var f = F, v = $('video'), gen = filmGen, i, way = -1;
    if (v.paused || f.goal !== null) { setTimeout(function () { if (F === f && gen === filmGen) { filmListen(); } }, 4000); return; }
    f.heard = true;
    if (!(v.webkitAudioDecodedByteCount === 0 && v.webkitVideoDecodedByteCount > 0 || v.mozHasAudio === false)) { return; }
    for (i = 0; i < f.list.length; i++) { if (f.list[i].t === 'mp4') { way = i; } }
    if (way < 0) { toast('Ton im Dolby-Format kann der Browser nicht abspielen – mit der StreamDock-App geht es.', 10); return; }
    store('sd.dolby.' + f.s, '1');
    f.at = filmPos();
    f.n = way;
    if (f.k === 'past') { filmOpen(); } else { filmTry(); }
  }
  function filmPos() {
    var t = F.goal !== null ? F.goal : F.ready ? F.base + $('video').currentTime : F.at;
    return F.dur ? Math.min(t, F.dur) : t;
  }
  /** Bricht ab, bevor es zu Ende ist: an dieser Stelle neu verbinden – kommt danach wieder nichts, den nächsten Weg. */
  function filmDrop() {
    var f = F, pos = filmPos();
    f.redo = Date.now() - (f.opened || 0) < 15000 && pos - (f.openedAt || 0) < 15 ? f.redo + 1 : 0;
    f.at = pos;
    if (f.redo > 2) { f.redo = 0; filmNextWay(); return; }
    filmSay('Verbinde neu …');
    if (f.k === 'past') { filmOpen(); } else { filmTry(); }
  }
  function filmDone() {
    var f = F, pos = filmPos();
    if (f.k === 'past') {
      if (pos >= f.dur - 90) { filmOver(); }
      else if (pos < filmSaved() - 90) { filmDrop(); }
      else if (now() < f.endsAt && f.live) { filmLive(); }                 // eingeholt
      else { filmOver(); }
      return;
    }
    if (f.dur && pos < f.dur - Math.max(30, f.dur * 0.03) && !(f.way && f.way.file)) { filmDrop(); return; }
    filmOver();
  }
  function filmOver() {
    var f = F, len = Math.round(f.dur || filmPos());
    f.over = true;
    f.sent = filmSend(len, len);
    if (f.next) { toast('Nächste Folge …', 3); f.next(); } else { filmEnd(); }
  }
  function filmLive() { var f = F; filmNote(); filmClose(); f.live(); }
  function filmEnd() {
    var f = F, went = false, sent;
    if (!f) { return; }
    function go() { if (!went) { went = true; if (!F) { f.back(); } } }
    sent = f.over ? f.sent : filmNote();
    filmClose();
    if (V) { V.stale = true; }
    if (f.k === 'past' || !sent) { go(); return; }
    sent.then(go, go);                                     // erst den Stand sichern, dann neu anzeigen
    setTimeout(go, 1500);
  }
  function filmClose() {
    filmGen++;
    clearTimeout(F.seekTimer);
    filmUnload();
    F = null;
    document.body.className = '';
    show('fosd', false);
    $('video').className = 'hidden';
  }
  function filmPark(hidden) {                              // Fernseher aus bzw. Browser im Hintergrund: Verbindung freigeben
    if (hidden) {
      if (F.parked) { return; }
      F.at = filmPos(); F.goal = null; F.parked = true;
      filmNote(); filmGen++; filmUnload(); F.ready = false;
    } else if (F.parked) { F.parked = false; F.paused = false; filmOpen(); }
  }

  // Stelle merken (gilt auf allen Geräten)
  function filmBody(pos, dur) {
    return { s: F.s, k: F.k, i: F.i, p: Math.floor(pos), d: Math.floor(dur || 0), parent: F.parent || null, last: !!F.last, start: F.start || null };
  }
  function filmSend(pos, dur) { F.noted = Date.now(); return api('POST', '/api/v1/tv/vod/position', filmBody(pos, dur)).then(null, function () { /* beim nächsten Mal */ }); }
  function filmNote() { return F.ready || F.parked ? filmSend(filmPos(), F.dur) : null; }
  window.addEventListener('pagehide', function () {
    if (!F || !F.ready || !window.fetch) { return; }
    try {
      window.fetch('/api/v1/tv/vod/position', { method: 'POST', keepalive: true, headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + S.token },
        body: JSON.stringify(filmBody(filmPos(), F.dur)) });
    } catch (e) { /* zu alt */ }
  });

  // Spulen: Die Stelle läuft mit jedem Druck weiter (gehalten immer schneller), gesprungen wird, wenn kurz keine Taste mehr kommt
  var STEPS = [10, 10, 10, 30, 30, 30, 60, 60, 60, 120, 120, 300];
  function filmSeek(d) {
    var f = F, t = Date.now();
    f.presses = t - (f.pressed || 0) < 600 ? f.presses + 1 : 0;
    f.pressed = t;
    filmGo(filmPos() + d * STEPS[Math.min(f.presses, STEPS.length - 1)], 650);
  }
  function filmGo(to, wait) {
    var f = F, end = f.k === 'past' ? Math.max(0, filmSaved() - 30) : f.dur ? Math.max(0, f.dur - 5) : 1e6;
    if (f.goal === null) { f.seekFrom = filmPos(); }
    f.goal = Math.max(0, Math.min(to, end));
    filmBar(5);
    clearTimeout(f.seekTimer);
    f.seekTimer = setTimeout(function () { if (F === f) { filmJump(); } }, wait);
  }
  function filmJump() {
    var f = F, to = f.goal, v = $('video');
    if (to === null) { return; }
    f.goal = null;
    if (f.ready && f.way.file) {
      f.at = to;
      try { v.currentTime = to - f.base; } catch (e) { /* geht hier nicht */ }
      if (!f.paused) { v.play(); }
    } else {
      if (f.k === 'past') {                                  // genauer als auf die Minute geht es beim Anbieter nicht – aber immer in die gewünschte Richtung
        var minute = Math.floor((f.start + to) / 60) * 60 - f.start;
        if (to > f.seekFrom && minute <= f.seekFrom) { minute += 60; }
        to = Math.max(0, Math.min(minute, Math.max(0, filmSaved() - 30)));
      }
      f.at = to; f.paused = false;
      if (f.k === 'past') { filmOpen(); } else { filmTry(); }
    }
    filmBar(5);
  }
  function filmPause(want) {
    var f = F, v = $('video');
    f.paused = want === undefined ? !f.paused : want;
    if (f.ready) {
      if (f.paused) { v.pause(); filmNote(); } else { var p = v.play(); if (p && p['catch']) { p['catch'](function () { /* egal */ }); } }
    }
    filmBar(4);
  }
  function filmKey(k) {
    var f = F;
    if (k === 'ok' || k === 'pp') { filmPause(); }
    else if (k === 'play') { filmPause(false); } else if (k === 'pause') { filmPause(true); }
    else if (k === 'left' || k === 'rew') { filmSeek(-1); } else if (k === 'right' || k === 'ff') { filmSeek(1); }
    else if (k === 'up' && f.live && now() < f.endsAt) { filmLive(); }
    else if (k === 'pgup' && f.next) { filmNote(); f.next(); } else if (k === 'pgdn' && f.prev) { filmNote(); f.prev(); }
    else if (k === 'back' || k === 'stop') { filmEnd(); }
    else { filmBar(5); }
  }

  // ---- Leiste unten
  function filmSay(text) { $('fstate').textContent = text; }
  function filmBar(sec) {
    if (!F) { return; }
    show('fbox', true); show('fx', true);
    filmFill();
    clearTimeout(filmBarTimer);
    filmBarTimer = setTimeout(function () { if (F && !F.paused && F.ready && F.goal === null) { show('fbox', false); show('fx', false); } else if (F) { filmBar(2); } }, sec * 1000);
  }
  function filmFill() {
    var f = F, pos = filmPos(), past = f.k === 'past', have = past ? filmSaved() : 0;
    $('ftitle').textContent = f.title;
    $('fsub').textContent = f.sub || '';
    if (f.ready || f.goal !== null || f.paused) { filmSay(f.goal !== null ? (f.goal < f.seekFrom ? '◀◀' : '▶▶') : f.paused ? 'Pause' : ''); }
    else if (!$('fstate').textContent) { filmSay('Lädt …'); }
    $('fpos').textContent = clock(pos);
    $('flen').textContent = f.dur ? clock(f.dur) : '';
    $('fbar').children[0].style.width = past && f.dur ? Math.min(100, have * 100 / f.dur) + '%' : '0';
    $('fbar').children[1].style.width = f.dur ? Math.min(100, pos * 100 / f.dur) + '%' : '0';
    $('fhint').textContent = 'OK Pause · ◀▶ Spulen' + (f.live && now() < f.endsAt ? ' · ▲ zum Live-Bild' : '') + (f.next ? ' · CH+ nächste Folge' : '') + ' · Zurück';
  }
  setInterval(function () {
    var f = F, v = $('video');
    if (!f || f.parked) { return; }
    if (visible('fbox')) { filmFill(); }
    if (!f.ready || f.paused || f.goal !== null) { f.still = Date.now(); return; }
    if (Date.now() - f.noted > 15000) { filmNote(); }
    if (v.currentTime !== f.seenPos) { f.seenPos = v.currentTime; f.still = Date.now(); }
    else if (Date.now() - (f.still || 0) > 25000) { f.still = Date.now(); filmDrop(); }       // steht, ohne dass der Browser etwas meldet
  }, 500);
  $('fbar').onclick = function (e) {
    var b = this.getBoundingClientRect();
    if (F && F.dur && b.width) { filmGo((e.clientX - b.left) / b.width * F.dur, 50); }
  };
  $('fx').onclick = function () { if (F) { handle('back'); } };
  var mouseAt = 0;
  document.addEventListener('mousemove', function () { if (F && Date.now() - mouseAt > 300) { mouseAt = Date.now(); filmBar(3); } });

  // ---------------------------------------------------------------- Anmeldung
  var loginFocus = 0;
  function showLogin() {
    clearTimeout(zapTimer); zapTimer = null; S.playing = null; S.seen = []; S.since = 0; S.watching = false;
    if (F) { filmClose(); }
    vodReset();
    document.body.className = '';
    stopPlayer();
    show('main', false); show('osd', false); show('video', false); show('login', true);
    $('lu').value = store('sd.user') || '';
    loginFocus = $('lu').value ? 1 : 0;
    loginFocusSet();
    pairStart();
  }

  // Mit Handy anmelden: Code/QR-Code zeigen, ein angemeldetes Gerät (oder der Handy-Browser) gibt frei
  var pair = null, pairTimer = null;
  function pairStop() { if (pairTimer) { clearTimeout(pairTimer); pairTimer = null; } pair = null; }
  function pairStart() {
    pairStop();
    api('POST', '/api/v1/pair/start', { device: 'Fernseher (Browser)' }).then(function (r) {
      if (!visible('login')) { return; }
      pair = r;
      var url = location.protocol + '//' + location.host + '/pair?c=' + r.code;
      $('lqr').src = '/api/v1/pair/qr.svg?d=' + encodeURIComponent(url);
      $('lcode').textContent = r.code.slice(0, 3) + ' ' + r.code.slice(3);
      pairTimer = setTimeout(pairPoll, 2500);
    }, function () {                                        // Server gerade nicht erreichbar: später nochmal
      $('lcode').textContent = '';
      if (visible('login')) { pairTimer = setTimeout(pairStart, 10000); }
    });
  }
  function pairPoll() {
    pairTimer = null;
    if (!pair || !visible('login')) { return; }
    var p = pair;
    api('GET', '/api/v1/pair/poll?code=' + encodeURIComponent(p.code) + '&secret=' + encodeURIComponent(p.secret)).then(function (r) {
      if (pair !== p) { return; }
      if (r.status === 'done') {
        pairStop();
        S.token = r.token;
        store('sd.token', r.token);
        store('sd.user', (r.user && (r.user.displayName || r.user.username)) || '');
        start();
        toast('Angemeldet als ' + ((r.user && (r.user.displayName || r.user.username)) || ''), 5);
        return;
      }
      pairTimer = setTimeout(pairPoll, 2500);
    }, function () { if (pair === p) { pairStart(); } });   // abgelaufen: neuen Code holen
  }
  function loginFocusSet() {
    var els = [$('lu'), $('lp'), $('lgo')];
    for (var i = 0; i < els.length; i++) { els[i].classList[i === loginFocus ? 'add' : 'remove']('focus'); }
    if (loginFocus < 2) { try { els[loginFocus].focus(); } catch (e) { /* egal */ } } else { $('lu').blur(); $('lp').blur(); }
  }
  function loginKey(k) {
    if (k === 'up') { loginFocus = Math.max(0, loginFocus - 1); loginFocusSet(); }
    else if (k === 'down') { loginFocus = Math.min(2, loginFocus + 1); loginFocusSet(); }
    else if (k === 'ok') { if (loginFocus === 0) { loginFocus = 1; loginFocusSet(); } else { doLogin(); } }
  }
  $('lgo').onclick = function () { doLogin(); };
  function doLogin() {
    var u = $('lu').value.replace(/^\s+|\s+$/g, ''), p = $('lp').value;
    if (!u || !p) { $('lerr').textContent = 'Benutzername und Passwort eingeben.'; return; }
    $('lerr').textContent = '';
    busy('Melde an …');
    api('POST', '/api/v1/auth/login', { username: u, password: p, device: 'Fernseher (Browser)' }).then(function (r) {
      busy(false);
      S.token = r.token;
      store('sd.token', r.token);
      store('sd.user', (r.user && (r.user.displayName || r.user.username)) || u);
      $('lp').value = '';
      start();
    }, function (e) {
      busy(false);
      if (/Admin-Konten/.test(e.message)) {                // Admin-Konto: weiter zur Verwaltung (dort mit 2FA)
        $('lerr').textContent = 'Das ist ein Admin-Konto – weiter zur Verwaltung …';
        setTimeout(function () { window.location.href = '/admin'; }, 1500);
        return;
      }
      $('lerr').textContent = e.message;
    });
  }
  function logout(expired) {
    if (S.token && !expired) { api('POST', '/api/v1/auth/logout').then(null, function () { /* egal */ }); }
    S.token = null;
    store('sd.token', null);
    S.groups = []; S.sources = []; S.adminLink = false; showAdminLink();
    showLogin();
    if (expired) { $('lerr').textContent = 'Anmeldung abgelaufen – bitte neu anmelden.'; }
  }

  // ---------------------------------------------------------------- Start
  function start() {
    if (!S.token) { showLogin(); return; }
    pairStop();
    show('login', false); show('main', true);
    tick();
    busy('Lade Senderliste …');
    S.adminLink = false; showAdminLink();
    if (ADMIN_BROWSER) {                                  // nur im Admin-Browser überhaupt nachfragen
      api('GET', '/api/v1/tv/account').then(function (a) { S.adminLink = !!(a && a.adminLink); showAdminLink(); }, function () { /* egal */ });
    }
    api('GET', '/api/v1/tv/sources').then(function (src) {
      S.sources = src || [];
      var ok = false;
      for (var i = 0; i < S.sources.length; i++) { if (S.sources[i].id === S.source) { ok = true; } }
      if (!ok) { S.source = S.sources.length ? S.sources[0].id : null; store('sd.source', S.source); }
      updateHead();
      if (!S.source) { throw new Error('Keine Anbieter im Konto – in der Verwaltung zuweisen.'); }
      return loadHome();
    }).then(function () {
      busy(false);
      var want = store('sd.group'), gi = 0;
      for (var i = 0; i < S.groups.length; i++) { if (S.groups[i].name === want) { gi = i; } }
      showLive(gi);
    }, function (e) { busy(false); toast(e.message, 10); if (!S.sources.length) { showSources(); } });
  }

  // ---------------------------------------------------------------- Tasten
  var KEYMAP = {
    37: 'left', 38: 'up', 39: 'right', 40: 'down', 13: 'ok', 461: 'back', 10009: 'back', 27: 'back', 8: 'back',
    403: 'red', 404: 'green', 405: 'yellow', 406: 'blue', 33: 'pgup', 34: 'pgdn', 427: 'pgup', 428: 'pgdn', 457: 'info',
    82: 'red', 71: 'green', 89: 'yellow', 66: 'blue', 73: 'info', 93: 'menu', 10135: 'menu',
    // im Film: Leertaste und die Tasten für Wiedergabe, Pause, Stopp, Spulen
    32: 'pp', 179: 'pp', 10252: 'pp', 415: 'play', 19: 'pause', 413: 'stop', 178: 'stop', 412: 'rew', 417: 'ff'
  };
  // ---------------------------------------------------------------- Maus (PC-Browser, Magic Remote)
  function attrUp(t, name, stop) {
    while (t && t !== stop && t.getAttribute) { if (t.getAttribute(name) !== null) { return t; } t = t.parentNode; }
    return null;
  }
  function within(t, id) {
    while (t && t.getAttribute) { if (t.id === id) { return true; } t = t.parentNode; }
    return false;
  }
  // Reiter (Gruppen) anklicken
  $('tabs').onclick = function (e) {
    var t = attrUp(e.target, 'data-g', this);
    if (t && S.section === 'live' && !S.watching) { S.focus = 'list'; selectGroup(+t.getAttribute('data-g')); }
  };
  // Farbtasten unten anklicken = wie die Taste auf der Fernbedienung
  $('keys').onclick = function (e) {
    var t = attrUp(e.target, 'data-key', this);
    if (t) { handle(t.getAttribute('data-key')); }
  };
  // Bild: Vorschau anklicken = Vollbild; im Vollbild Klick = Senderliste, Doppelklick/Rechtsklick = zurück
  function onPicture(e) {
    var t = e.target;
    return !!t && !within(t, 'olist') && (t.id === 'video' || within(t, 'osd') || within(t, 'fosd'));
  }
  var picTimer = null;
  document.addEventListener('click', function (e) {
    if (!onPicture(e) || visible('modal') || visible('login')) { return; }
    if (F) {
      if (within(e.target, 'fbar') || within(e.target, 'fx')) { return; }
      clearTimeout(picTimer);
      picTimer = setTimeout(function () { picTimer = null; if (F) { handle('ok'); } }, 300);
      return;
    }
    if (!S.watching) { if (S.playing) { watch(true); } return; }
    // kurz warten: zweiter Klick = Doppelklick = zurück
    clearTimeout(picTimer);
    picTimer = setTimeout(function () { picTimer = null; if (S.watching && !visible('olist')) { handle('ok'); } }, 300);
  });
  document.addEventListener('dblclick', function (e) {
    if ((S.watching || F) && onPicture(e)) { e.preventDefault(); clearTimeout(picTimer); picTimer = null; handle('back'); }
  });
  document.addEventListener('contextmenu', function (e) {
    if ((S.watching || F) && onPicture(e)) { e.preventDefault(); handle('back'); }
    else if (V && V.detail && !visible('modal') && within(e.target, 'vd')) { e.preventDefault(); handle('back'); }
  });
  // Mausrad: Liste unter dem Zeiger blättern (sonst die gerade aktive), über den Reitern die Gruppe wechseln
  var wheelAcc = 0, wheelTabs = 0;
  document.addEventListener('wheel', function (e) {
    if (visible('login')) { return; }
    e.preventDefault();
    if (F && !visible('modal')) { return; }
    var dy = e.deltaY * (e.deltaMode === 1 ? 33 : e.deltaMode === 2 ? 400 : 1);
    if (within(e.target, 'tabs') && S.section === 'live') {
      wheelTabs += dy;
      if (Math.abs(wheelTabs) >= 100) { handle(wheelTabs > 0 ? 'right' : 'left'); wheelTabs = 0; }
      return;
    }
    wheelAcc += dy;
    var steps = wheelAcc > 0 ? Math.floor(wheelAcc / 40) : Math.ceil(wheelAcc / 40);
    if (!steps) { return; }
    wheelAcc -= steps * 40;
    var t = e.target;
    while (t && !t.sdList) { t = t.parentNode; }
    if (t && t.sdList) { t.sdList.move(steps); return; }
    if (S.watching && !visible('olist')) { return; }     // im Vollbild nicht aus Versehen umschalten
    keyRepeat = true;                                    // Drehen am Rad läuft wie eine gehaltene Taste nicht rundherum
    for (var i = 0; i < Math.abs(steps); i++) { handle(steps > 0 ? 'down' : 'up'); }
    keyRepeat = false;
  }, { passive: false });

  function handle(k) {
    if (visible('login')) { loginKey(k); return; }
    if (visible('modal')) { modalKey(k); return; }
    if (F) { filmKey(k); return; }
    if (S.watching) { watchKey(k); return; }
    if (S.focus === 'rail') { railKey(k); return; }
    if (S.section === 'live') { liveKey(k); }
    else if (S.section === 'all') { allKey(k); }
    else if (S.section === 'search') { searchKey(k); }
    else if (inVod()) { vodKey(k); }
    else if (S.section === 'sources') { sourcesKey(k); }
  }
  // OK lang gedrückt (≥ 0,6 s) = Menü zum Sender – OK zählt deshalb in Listen erst beim Loslassen
  // Manche TV-Browser melden das Loslassen nicht: dann OK sofort (Menü über die Aktionen bzw. Rechtsklick)
  var okTimer = null, okLong = false, okDown = false, okUp = true, okLast = 0;
  function okHoldable() {
    return !visible('login') && !visible('modal') && !F && S.focus !== 'rail' &&
      (S.watching || S.section === 'live' || (inVod() && S.focus === 'grid' && !V.detail) || (S.section === 'search' && S.focus === 'results') || (S.section === 'all' && S.focus === 'chans'));
  }
  document.addEventListener('keydown', function (e) {
    var code = e.keyCode, k = KEYMAP[code], inInput = document.activeElement && document.activeElement.tagName === 'INPUT';
    var now = Date.now();
    keyRepeat = !!e.repeat || (code === lastKeyCode && now - lastKeyAt < 170);
    lastKeyCode = code; lastKeyAt = now;
    // Im Textfeld: Buchstaben, Löschen und Cursor gehören dem Feld
    if (inInput && (code === 8 || code === 37 || code === 39 || (code >= 48 && code <= 90) || code === 32)) { return; }
    var num = code >= 48 && code <= 57 ? code - 48 : code >= 96 && code <= 105 ? code - 96 : -1;
    if (num >= 0 && !inInput && S.watching && !visible('modal') && !visible('login') && !e.ctrlKey && !e.altKey && !e.metaKey) {
      e.preventDefault();
      if (!e.repeat) { digit(num); }
      return;
    }
    if (!k) { return; }
    e.preventDefault();
    if (k === 'ok' && !inInput && okUp && okHoldable()) {
      var t = Date.now(), gap = t - okLast;
      okLast = t;
      if (okDown) {
        if (e.repeat || gap < 300) { return; }          // gehalten: Wiederholungen ignorieren
        okUp = false;                                   // neuer Druck ohne Loslassen dazwischen -> kein keyup hier
        okDown = false;
        if (okTimer) { clearTimeout(okTimer); okTimer = null; }
        handle('ok');
        return;
      }
      okDown = true; okLong = false;
      okTimer = setTimeout(function () { okTimer = null; okLong = true; handle('menu'); }, 600);
      return;
    }
    handle(k);
  }, true);
  document.addEventListener('keyup', function (e) {
    if (KEYMAP[e.keyCode] !== 'ok' || !okDown) { return; }
    okDown = false;
    e.preventDefault();
    if (okTimer) { clearTimeout(okTimer); okTimer = null; if (!okLong) { handle('ok'); } }
  }, true);
  // Zurück-Taste mancher TV-Browser = Verlauf zurück: abfangen und als „Zurück“ behandeln
  try {
    window.history.pushState({ sd: 1 }, '');
    window.addEventListener('popstate', function () { window.history.pushState({ sd: 1 }, ''); handle('back'); });
  } catch (e) { /* ohne Verlauf */ }

  function scale() {
    var s = Math.min(window.innerWidth / 1920, window.innerHeight / 1080), r = $('root');
    r.style.transform = r.style.webkitTransform = 'scale(' + s + ')';
    r.style.left = Math.round((window.innerWidth - 1920 * s) / 2) + 'px';
    r.style.top = Math.round((window.innerHeight - 1080 * s) / 2) + 'px';
  }
  window.addEventListener('resize', scale);
  scale();
  start();

  // für den Test im Browser (Konsole)
  window.StreamDockTV = { state: S, handle: handle, lists: function () { return L; }, vod: function () { return V; }, film: function () { return F; } };
}());
