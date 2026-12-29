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

  function keys(red, green, yellow, blue, hint) {
    var h = [], cols = [['#e53935', red, 'red'], ['#43a047', green, 'green'], ['#fbc02d', yellow, 'yellow'], ['#1e88e5', blue, 'blue']];
    for (var i = 0; i < cols.length; i++) {
      if (cols[i][1]) { h.push('<span class="k" data-key="' + cols[i][2] + '"><i style="background:' + cols[i][0] + '"></i>' + esc(cols[i][1]) + '</span>'); }
    }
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
  function rowLive(ch, i) {
    var cn = curNext(progs(ch)), p = cn[0], x = cn[1], h = [];
    h.push('<span class="num" style="top:20px">' + (i + 1) + '</span>');
    h.push('<span class="lg logo" style="left:76px;top:5px">' + logoHtml(ch) + '</span>');
    h.push('<span class="nm" style="left:190px;top:13px;width:520px">' + esc(ch.n) + '</span>');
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
      '<span class="nm" style="left:172px;top:2px;width:' + (ch.g ? 540 : 590) + 'px;font-size:28px">' + esc(ch.n) + '</span>' +
      (p ? '<span class="sm" style="left:172px;top:36px;width:580px">' + esc(p[2]) + '  ·  bis ' + hhmm(p[1]) + '</span>' : '') +
      (ch.g ? '<span class="star" style="left:770px;top:14px">★</span>' : '');
  }
  function rowResult(ch) {
    var p = curNext(progs(ch))[0];
    return '<span class="lg logo" style="left:16px;top:5px">' + logoHtml(ch) + '</span>' +
      '<span class="nm" style="left:128px;top:2px;width:560px;font-size:28px">' + esc(ch.n) + '</span>' +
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
      $('hnow').textContent = ''; $('hnext').textContent = ''; show('hbar', false);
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
  }

  // ---------------------------------------------------------------- Seitenleiste
  var ICONS = {
    search: '<circle cx="19" cy="19" r="12"/><line x1="28" y1="28" x2="40" y2="40"/>',
    live: '<rect x="4" y="13" width="36" height="24" rx="3"/><line x1="14" y1="4" x2="22" y2="12"/><line x1="30" y1="4" x2="22" y2="12"/>',
    all: '<rect x="5" y="5" width="15" height="15" rx="3"/><rect x="24" y="5" width="15" height="15" rx="3"/><rect x="5" y="24" width="15" height="15" rx="3"/><rect x="24" y="24" width="15" height="15" rx="3"/>',
    sources: '<rect x="5" y="6" width="34" height="12" rx="3"/><rect x="5" y="26" width="34" height="12" rx="3"/><circle cx="12" cy="12" r="1.5"/><circle cx="12" cy="32" r="1.5"/>',
    account: '<circle cx="22" cy="15" r="8"/><path d="M7 39 C9 29 15 26 22 26 C29 26 35 29 37 39"/>'
  };
  var RAIL = [['search', 'Suche'], ['live', 'Live-TV'], ['all', 'Alle Sender'], ['sources', 'Anbieter'], ['account', 'Konto']];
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
    }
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
      onClick: function (ch, i) { if (ch) { play(ch, L.res.items, i); } }, empty: 'Sendername eingeben und OK drücken.',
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
    if (group && ch.f) { items.push({ label: 'Aus „' + group.name + '“ entfernen', v: 'remove' }); }
    choose(ch.n, items, function (it) {
      if (!it) { return; }
      if (it.v === 'watch') { play(ch, list, idx); }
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
  function choose(title, items, cb, text) {
    $('mtitle').textContent = title;
    $('mtext').textContent = text || '';
    show('minput', false);
    show('mlist', true);
    show('modal', true);
    M = { cb: cb, input: false, list: new List($('mlist'), 64, rowText, { height: 620, onClick: function (it) { closeModal(it); } }) };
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
    v.onplaying = null; v.onerror = null; v.onended = null;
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
    $('video').className = S.watching ? 'full' : 'preview';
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
  var osdTimer = null;
  function watch(on) {
    S.watching = on;
    if (!on) { startNow(); }                              // gerade umgeschaltet und gleich zurück
    document.body.className = on ? 'watching' : '';
    var v = $('video');
    if (S.playing) { v.className = on ? 'full' : 'preview'; }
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
    $('ohint').textContent = '▲▼ Sender wechseln · ' + (lastSeen() ? '▶ letzter Sender · ' : '') + 'OK Senderliste · Zurück = Übersicht';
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
    var n = S.playList.length, l;
    show('olist', false);
    if (!typed && d === 0) { l = lastSeen(); if (l) { soon(l.ch, l.list, l.idx, l.group); } return; }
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
    else if (k === 'right' && lastSeen()) { var l = lastSeen(); soon(l.ch, l.list, l.idx, l.group); }
    else if (k === 'info' || k === 'right') { osd(); }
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

  // ---------------------------------------------------------------- Anmeldung
  var loginFocus = 0;
  function showLogin() {
    clearTimeout(zapTimer); zapTimer = null; S.playing = null; S.seen = []; S.since = 0;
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
    82: 'red', 71: 'green', 89: 'yellow', 66: 'blue', 73: 'info', 93: 'menu', 10135: 'menu'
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
    return !!t && !within(t, 'olist') && (t.id === 'video' || within(t, 'osd'));
  }
  var picTimer = null;
  document.addEventListener('click', function (e) {
    if (!onPicture(e) || visible('modal') || visible('login')) { return; }
    if (!S.watching) { if (S.playing) { watch(true); } return; }
    // kurz warten: zweiter Klick = Doppelklick = zurück
    clearTimeout(picTimer);
    picTimer = setTimeout(function () { picTimer = null; if (S.watching && !visible('olist')) { handle('ok'); } }, 300);
  });
  document.addEventListener('dblclick', function (e) {
    if (S.watching && onPicture(e)) { e.preventDefault(); clearTimeout(picTimer); picTimer = null; handle('back'); }
  });
  document.addEventListener('contextmenu', function (e) {
    if (S.watching && onPicture(e)) { e.preventDefault(); handle('back'); }
  });
  // Mausrad: Liste unter dem Zeiger blättern (sonst die gerade aktive), über den Reitern die Gruppe wechseln
  var wheelAcc = 0, wheelTabs = 0;
  document.addEventListener('wheel', function (e) {
    if (visible('login')) { return; }
    e.preventDefault();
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
    if (S.watching) { watchKey(k); return; }
    if (S.focus === 'rail') { railKey(k); return; }
    if (S.section === 'live') { liveKey(k); }
    else if (S.section === 'all') { allKey(k); }
    else if (S.section === 'search') { searchKey(k); }
    else if (S.section === 'sources') { sourcesKey(k); }
  }
  // OK lang gedrückt (≥ 0,6 s) = Menü zum Sender – OK zählt deshalb in Listen erst beim Loslassen
  // Manche TV-Browser melden das Loslassen nicht: dann OK sofort (Menü über die Aktionen bzw. Rechtsklick)
  var okTimer = null, okLong = false, okDown = false, okUp = true, okLast = 0;
  function okHoldable() {
    return !visible('login') && !visible('modal') && S.focus !== 'rail' &&
      (S.watching || S.section === 'live' || (S.section === 'search' && S.focus === 'results') || (S.section === 'all' && S.focus === 'chans'));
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
  window.StreamDockTV = { state: S, handle: handle, lists: function () { return L; } };
}());
