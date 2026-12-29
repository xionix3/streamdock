/* StreamDock Sync – Verwaltung. Kein Framework, alle Texte werden als Text (nicht HTML) eingesetzt. */
(() => {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const state = { users: [], sources: [], crashes: [], editUser: null, editSource: null, setupCode: "", fav: null };

  function el(tag, attrs, ...kids) {
    const n = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (k === "class") n.className = v;
      else if (k.startsWith("on")) n.addEventListener(k.slice(2), v);
      else if (k === "value") n.value = v;
      else if (k === "checked" || k === "disabled") n[k] = !!v;
      else if (v !== false && v != null) n.setAttribute(k, v === true ? "" : v);
    }
    for (const k of kids.flat()) if (k != null) n.append(k instanceof Node ? k : document.createTextNode(String(k)));
    return n;
  }

  // Suchfelder erst beim Antippen beschreibbar – so füllt der Browser dort nicht den gespeicherten Admin-Namen ein
  for (const id of ["q-users", "q-sources"]) {
    const f = $(id);
    f.addEventListener("focus", () => f.removeAttribute("readonly"));
    f.addEventListener("blur", () => f.setAttribute("readonly", ""));
  }

  /**
   * Zeilen per Ziehen sortieren (am Griff ⋮⋮). rows: Elemente mit data-key; keys: aktuelle Reihenfolge;
   * sel: ausgewählte Schlüssel – zieht man einen ausgewählten, wandern alle ausgewählten als Block mit.
   */
  function sortable(rows, keys, sel, onReorder) {
    let moving = null;
    const clear = () => rows.forEach((r) => r.classList.remove("drop-before", "drop-after", "dragging"));
    for (const row of rows) {
      const grip = row.querySelector(".grip");
      if (!grip) continue;
      grip.addEventListener("mousedown", () => { row.draggable = true; });
      grip.addEventListener("touchstart", () => { row.draggable = true; }, { passive: true });
      row.addEventListener("dragstart", (e) => {
        const k = row.dataset.key;
        moving = sel && sel.has(k) ? keys.filter((x) => sel.has(x)) : [k];
        e.dataTransfer.effectAllowed = "move";
        e.dataTransfer.setData("text/plain", k);
        rows.filter((r) => moving.includes(r.dataset.key)).forEach((r) => r.classList.add("dragging"));
      });
      row.addEventListener("dragend", () => { row.draggable = false; moving = null; clear(); });
      row.addEventListener("dragover", (e) => {
        if (!moving) return;
        e.preventDefault();
        const b = row.getBoundingClientRect(), after = e.clientY > b.top + b.height / 2;
        rows.forEach((r) => r.classList.remove("drop-before", "drop-after"));
        row.classList.add(after ? "drop-after" : "drop-before");
      });
      row.addEventListener("drop", (e) => {
        e.preventDefault();
        if (!moving) return;
        const target = row.dataset.key, b = row.getBoundingClientRect(), after = e.clientY > b.top + b.height / 2;
        const block = moving;
        moving = null;
        clear();
        if (block.includes(target)) return;
        const rest = keys.filter((k) => !block.includes(k));
        rest.splice(rest.indexOf(target) + (after ? 1 : 0), 0, ...block);
        onReorder(rest);
      });
    }
  }

  /** Schlüssel-Reihenfolge: ausgewählte ganz nach oben bzw. unten. */
  const toEdge = (keys, sel, top) => {
    const picked = keys.filter((k) => sel.has(k)), rest = keys.filter((k) => !sel.has(k));
    return top ? picked.concat(rest) : rest.concat(picked);
  };

  /** Kurzer Hinweis neben einem Suchfeld (verschwindet von selbst). */
  function note(id, text) {
    const n = $(id);
    if (!n) return;
    n.textContent = text;
    clearTimeout(n._t);
    n._t = setTimeout(() => { n.textContent = ""; }, 3500);
  }

  // Vom Server beim Ausliefern eingesetzt; meldet der Server eine andere Kennung, wurde er inzwischen aktualisiert
  const UI_HASH = "__UI_HASH__";
  let reloadShown = false;
  function reloadBanner() {
    if (reloadShown) return;
    reloadShown = true;
    document.body.prepend(el("div", { class: "reload-banner" },
      "Der Server wurde aktualisiert – diese Seite ist noch die alte. ",
      el("button", { type: "button", class: "small primary", onclick: () => location.reload() }, "Neu laden")));
  }

  async function api(method, path, body) {
    const res = await fetch(path, {
      method, credentials: "same-origin",
      headers: { "Content-Type": "application/json", "X-StreamDock-Admin": "1" },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const ui = res.headers.get("X-StreamDock-UI");
    if (ui && UI_HASH.length === 12 && ui !== UI_HASH) reloadBanner();
    if (res.status === 204) return null;
    let data = null;
    try { data = await res.json(); } catch (_) { /* leer */ }
    if (!res.ok) {
      if (res.status === 401 && !path.includes("/login") && !path.includes("/setup")) show("login");
      const err = new Error((data && typeof data.detail === "string" && data.detail) || ("Fehler " + res.status));
      err.status = res.status;
      err.data = data;
      throw err;
    }
    return data;
  }

  function msg(id, text, ok) {
    const m = $(id);
    m.textContent = text || "";
    m.className = "msg" + (text ? (ok ? " ok" : " err") : "");
  }

  function show(view) {
    for (const v of ["setup", "login", "app"]) $("view-" + v).classList.toggle("hidden", v !== view);
    const first = { setup: "s-code", login: "l-user" }[view];
    if (first) setTimeout(() => $(first).focus(), 30);
  }

  const fmtTime = (t) => (t ? new Date(t * 1000).toLocaleString("de-AT", { dateStyle: "short", timeStyle: "short" }) : "–");
  const uuid = () => (crypto.randomUUID ? crypto.randomUUID() : String(Date.now()) + Math.random().toString(16).slice(2));
  const empty = (text) => el("div", { class: "empty" }, text);

  /** "http://host:8080/get.php?username=a&password=b" -> {server, username, password} */
  function parseXtreamLink(v) {
    try {
      const u = new URL(v.trim());
      if (u.pathname.endsWith("get.php") && u.searchParams.get("username")) {
        return { server: u.protocol + "//" + u.host, username: u.searchParams.get("username"), password: u.searchParams.get("password") || "" };
      }
    } catch (_) { /* kein Link */ }
    return null;
  }

  // ------------------------------------------------------------ Start
  async function boot() {
    try {
      const st = await api("GET", "/api/admin/state");
      if (st.setupRequired) return show("setup");
      if (!st.user) return show("login");
      $("who").textContent = st.user.username;
      try { localStorage.setItem("sd.adminBrowser", "1"); } catch (_) { /* privat */ }  // /tv zeigt hier den Weg zur Verwaltung
      loadServer();
      show("app");
      await reload();
    } catch (e) {
      document.body.textContent = e.message;
    }
  }

  // ------------------------------------------------------------ Einrichtung
  $("f-setup-1").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    msg("setup-msg", "");
    try {
      state.setupCode = $("s-code").value.trim();
      const r = await api("POST", "/api/admin/setup/start", { setupCode: state.setupCode });
      $("s-secret").textContent = r.secret.replace(/(.{4})/g, "$1 ").trim();
      const qr = qrcode(0, "M");
      qr.addData(r.uri);
      qr.make();
      $("s-qr").src = qr.createDataURL(6, 2);
      $("setup-1").classList.add("hidden");
      $("setup-2").classList.remove("hidden");
      $("s-user").focus();
    } catch (e) { msg("setup-msg", e.message); }
  });

  $("f-setup-2").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    if ($("s-pass").value !== $("s-pass2").value) return msg("setup-msg", "Die Passwörter stimmen nicht überein.");
    try {
      await api("POST", "/api/admin/setup/finish", {
        setupCode: state.setupCode, username: $("s-user").value.trim(), password: $("s-pass").value, code: $("s-totp").value.trim(),
      });
      await boot();
    } catch (e) { msg("setup-msg", e.message); }
  });

  // ------------------------------------------------------------ Login
  $("f-login").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    msg("login-msg", "");
    try {
      await api("POST", "/api/admin/login", { username: $("l-user").value.trim(), password: $("l-pass").value, code: $("l-code").value.trim() });
      $("l-pass").value = ""; $("l-code").value = "";
      await boot();
    } catch (e) { msg("login-msg", e.message); $("l-code").value = ""; }
  });

  $("b-logout").addEventListener("click", async () => {
    try { await api("POST", "/api/admin/logout"); } catch (_) { /* egal */ }
    show("login");
  });

  // ------------------------------------------------------------ Tabs
  document.querySelectorAll("nav.tabs button").forEach((b) => b.addEventListener("click", () => {
    document.querySelectorAll("nav.tabs button").forEach((x) => x.classList.toggle("active", x === b));
    for (const t of ["users", "sources", "abos", "lists", "epg", "updates", "crashes", "help"]) $("tab-" + t).classList.toggle("hidden", t !== b.dataset.tab);
    if (b.dataset.tab === "abos") loadAbos();
    if (b.dataset.tab === "lists") loadLists();
    if (b.dataset.tab === "updates") loadUpdates();
    if (b.dataset.tab === "crashes") loadCrashes();
    if (b.dataset.tab === "epg") loadEpg();
    if (b.dataset.tab === "help") { loadAccess(); loadTv(); }
  }));

  async function reload() {
    [state.users, state.sources] = await Promise.all([api("GET", "/api/admin/users"), api("GET", "/api/admin/sources")]);
    renderUsers();
    renderSources();
    loadAbos(true).catch(() => { /* Abos nachrangig */ });
  }

  const managedSources = () => state.sources.filter((s) => !s.owner);
  const sourceById = (id) => state.sources.find((s) => s.id === id);
  const hasTemplate = (s) => s.type === "m3u" && /\{username\}|\{password\}/.test(s.m3uUrl || "");
  /** Persönlicher Link statt Benutzer/Passwort: M3U ohne {username}/{password}-Vorlage */
  const linkOnly = (s) => s.type === "m3u" && !hasTemplate(s);
  /** Hat die Zuweisung (oder – Altbestand – der Anbieter selbst) Zugangsdaten? */
  function assignmentComplete(a) {
    const s = sourceById(a.sourceId);
    if (!s) return false;
    if (linkOnly(s)) return true;          // leer = Link des Anbieters
    return !!(a.username || s.username);
  }

  // ------------------------------------------------------------ Benutzer
  function renderUsers() {
    const q = $("q-users").value.trim().toLowerCase();
    const list = state.users.filter((u) => !q || (u.username + " " + (u.displayName || "")).toLowerCase().includes(q));
    const box = $("users");
    box.replaceChildren();
    if (!list.length) {
      box.append(empty(state.users.length ? "Keine Treffer." : "Noch keine Benutzer – leg den ersten an (z. B. für dich selbst und deine Familie)."));
      return;
    }
    box.append(el("table", {},
      el("thead", {}, el("tr", {}, el("th", {}, "Benutzer"), el("th", {}, "Anbieter"), el("th", {}, "Status"),
        el("th", {}, "Geräte"), el("th", {}, "Zuletzt aktiv"), el("th", {}))),
      el("tbody", {}, list.map((u) => el("tr", {},
        el("td", {}, el("div", {}, u.username), el("div", { class: "sub" }, u.displayName && u.displayName !== u.username ? u.displayName : "")),
        el("td", {}, u.assignments.length
          ? u.assignments.map((a) => {
            const ok = assignmentComplete(a);
            const s = sourceById(a.sourceId);
            const ab = (u.abos || {})[a.sourceId];
            const due = ab && (ab.status === "soon" || ab.status === "expired");
            const title = [ok ? (a.username ? "Benutzer: " + a.username : "") : "Zugangsdaten fehlen", ab && ab.expiresAt ? "Abo " + aboText(ab) : ""]
              .filter(Boolean).join(" · ");
            return el("span", { class: "chip " + (ok ? "acc" : "warn") + (due ? " abo-" + ab.status : ""), title },
              (s ? s.name : "?") + (ok ? "" : " ⚠") + (ab && ab.expiresAt ? " · " + (ab.status === "expired" ? "abgelaufen" : "bis " + fmtDate(ab.expiresAt)) : ""));
          })
          : el("span", { class: "sub" }, "keine"),
          u.ownSources ? el("span", { class: "chip" }, "+" + u.ownSources + " eigene") : null),
        el("td", {}, u.disabled ? el("span", { class: "chip err" }, "gesperrt") : el("span", { class: "chip ok" }, "aktiv"),
          u.canAddSources ? null : el("span", { class: "chip" }, "nur zugewiesene"),
          u.adminLink ? el("span", { class: "chip", title: "sieht in /tv den Link zur Verwaltung" }, "Link zur Verwaltung") : null),
        el("td", {}, String(u.devices || 0)),
        el("td", {}, fmtTime(u.lastSeen)),
        el("td", { class: "act" },
          el("button", { class: "small", onclick: () => openFavorites(u) }, "Favoriten"),
          el("button", { class: "small", onclick: () => openUser(u) }, "Bearbeiten"),
          el("button", { class: "small", title: "Zugangsinfo nochmal anzeigen und kopieren",
            onclick: () => showCredentials(u.displayName || u.username, u.username, null, "Zugang", u) }, "Info teilen"),
          u.devices ? el("button", { class: "small", onclick: () => openDevices(u) }, "Geräte (" + u.devices + ")") : null,
          el("button", { class: "small danger", onclick: () => confirmThen("Benutzer löschen?", u.username + " samt eigenen Anbietern und Favoriten wird gelöscht.",
            () => api("DELETE", "/api/admin/users/" + u.id)) }, "Löschen")),
      ))),
    ));
  }

  // ------------------------------------------------------------ Anbieter
  function renderSources() {
    const q = $("q-sources").value.trim().toLowerCase();
    const match = (s) => !q || (s.name + " " + s.server + " " + s.m3uUrl + " " + (s.owner || "")).toLowerCase().includes(q);
    const addr = (s) => (s.type === "xtream" ? s.server : (s.m3uUrl || "").replace(/password=[^&]*/i, "password=•••").slice(0, 70));
    const head = (second) => el("thead", {}, el("tr", {}, el("th", {}, "Name"), el("th", {}, second), el("th", {}, "Art"), el("th", {}, "Adresse"), el("th", {})));

    const central = managedSources().filter(match);
    const box = $("sources");
    box.replaceChildren();
    if (!central.length) {
      box.append(empty(managedSources().length ? "Keine Treffer." : "Noch keine Anbieter – leg deinen IPTV-Anbieter mit seiner Adresse an."));
    } else {
      box.append(el("table", {}, head("Benutzer"),
        el("tbody", {}, central.map((s) => el("tr", {},
          el("td", {}, s.name),
          el("td", {}, s.users.length ? s.users.map((n) => el("span", { class: "chip" }, n)) : el("span", { class: "sub" }, "noch niemand")),
          el("td", {}, s.type === "xtream" ? "Xtream" : (hasTemplate(s) ? "M3U (Vorlage)" : "M3U")),
          el("td", {}, el("span", { class: "sub" }, addr(s))),
          el("td", { class: "act" },
            el("button", { class: "small", onclick: () => openSource(s) }, "Bearbeiten"),
            el("button", { class: "small", onclick: () => openSourceUsers(s) }, "Benutzer …"),
            el("button", { class: "small danger", onclick: () => confirmThen("Anbieter löschen?", s.name + " verschwindet bei allen Benutzern.",
              () => api("DELETE", "/api/admin/sources/" + s.id)) }, "Löschen")),
        ))),
      ));
    }

    const own = state.sources.filter((s) => s.owner).filter(match);
    const ownBox = $("own-sources");
    ownBox.replaceChildren();
    if (!own.length) {
      ownBox.append(empty(state.sources.some((s) => s.owner) ? "Keine Treffer." : "Keine – Benutzer können (wenn erlaubt) in der App eigene Zugänge anlegen."));
    } else {
      ownBox.append(el("table", {}, head("Gehört"),
        el("tbody", {}, own.map((s) => el("tr", {},
          el("td", {}, s.name),
          el("td", {}, el("span", { class: "chip acc" }, s.owner)),
          el("td", {}, s.type === "xtream" ? "Xtream" : "M3U"),
          el("td", {}, el("span", { class: "sub" }, addr(s) + (s.type === "xtream" && s.username ? " · " + s.username : ""))),
          el("td", { class: "act" },
            el("button", { class: "small danger", onclick: () => confirmThen("Zugang löschen?", s.name + " von " + s.owner + " wird gelöscht.",
              () => api("DELETE", "/api/admin/sources/" + s.id)) }, "Löschen")),
        ))),
      ));
    }
  }

  // ------------------------------------------------------------ Abos (Ablaufdatum, Erinnerung)
  const fmtDate = (t) => (t ? new Date(t * 1000).toLocaleDateString("de-AT", { day: "2-digit", month: "2-digit", year: "numeric" }) : "");
  const dateInput = (t) => {
    if (!t) return "";
    const d = new Date(t * 1000);
    return d.getFullYear() + "-" + String(d.getMonth() + 1).padStart(2, "0") + "-" + String(d.getDate()).padStart(2, "0");
  };
  /** Datum aus dem Feld -> Ende dieses Tages (Ortszeit), Unix-Sekunden */
  const fromInput = (v) => (v ? Math.floor(new Date(v + "T23:59:59").getTime() / 1000) : null);

  function aboText(a) {
    if (!a || !a.expiresAt) return "";
    if (a.status === "expired") return "abgelaufen am " + fmtDate(a.expiresAt);
    const d = a.daysLeft;
    return "bis " + fmtDate(a.expiresAt) + (a.status === "soon" ? " · " + (d < 1 ? "läuft heute ab" : d === 1 ? "noch 1 Tag" : "noch " + d + " Tage") : "");
  }

  function aboChip(a) {
    if (!a || !a.expiresAt) return null;
    return el("div", { class: "sub" + (a.status === "soon" ? " abo-soon" : a.status === "expired" ? " abo-expired" : "") }, "Abo " + aboText(a));
  }

  async function loadAbos(quiet) {
    const r = await api("GET", "/api/admin/abo");
    state.abo = r;
    const due = r.entries.filter((e) => e.status === "soon" || e.status === "expired").length;
    const badge = $("abo-badge");
    badge.textContent = String(due);
    badge.classList.toggle("hidden", !due);
    if (!quiet || !$("tab-abos").classList.contains("hidden")) renderAbos();
  }

  function renderAbos() {
    const r = state.abo;
    if (!r) return;
    const box = $("abos");
    box.replaceChildren();
    if (!r.entries.length) {
      box.append(empty("Noch keine Zugänge – Anbieter anlegen und Benutzern zuweisen, oder Benutzer legen in der App eigene an."));
    } else {
      box.append(el("table", {},
        el("thead", {}, el("tr", {}, el("th", {}, "Anbieter"), el("th", {}, "Benutzer"), el("th", {}, "Gültig bis"),
          el("th", {}, "Stand"), el("th", {}))),
        el("tbody", {}, r.entries.map((e) => {
          const input = el("input", { type: "date", value: dateInput(e.expiresAt), style: "max-width:180px",
            "aria-label": "Gültig bis: " + e.source });
          const save = async (val) => {
            try { await api("PUT", "/api/admin/abo/entry", { ref: e.ref, expiresAt: val }); await reload(); }
            catch (err) { msg("abo-msg", err.message); }
          };
          input.addEventListener("change", () => save(fromInput(input.value)));
          const cls = e.status === "soon" ? "abo-soon" : e.status === "expired" ? "abo-expired" : "";
          const origin = e.manual ? "eingetragen" : e.auto ? "vom Anbieter" : "";
          return el("tr", {},
            el("td", {}, e.source, el("div", { class: "sub" }, e.own ? "eigener Zugang (App)" : e.type === "xtream" ? "Xtream" : "M3U")),
            el("td", {}, e.users.length ? e.users.map((n) => el("span", { class: "chip" }, n)) : el("span", { class: "sub" }, "–")),
            el("td", {}, input),
            el("td", {}, el("div", { class: cls }, e.expiresAt ? aboText(e) : "unbekannt"),
              el("div", { class: "sub" }, origin + (e.manual && e.auto && e.manual !== e.auto ? " (Anbieter: " + fmtDate(e.auto) + ")" : ""))),
            el("td", { class: "act" }, e.manual
              ? el("button", { class: "small", title: "Eingetragenes Datum löschen – dann gilt wieder das vom Anbieter", onclick: () => save(null) },
                e.auto ? "Anbieter-Datum" : "Leeren")
              : null));
        }))));
    }
    const st = r.settings;
    $("abo-warn").value = st.warnDays;
    $("abo-remind").value = st.remindDays;
    $("abo-auto").checked = st.auto;
    $("abo-mail").checked = st.mail;
    $("abo-users").checked = st.mailUsers;
    $("crash-mail").checked = st.crashMail !== false;
    $("abo-to").value = st.mailTo;
    $("smtp-host").value = st.smtpHost;
    $("smtp-port").value = st.smtpPort;
    $("smtp-sec").value = st.smtpSecurity;
    $("smtp-user").value = st.smtpUser;
    $("smtp-pass").value = "";
    $("smtp-pass").placeholder = st.smtpPasswordSet ? "gespeichert – leer lassen = unverändert" : "";
    $("smtp-from").value = st.smtpFrom;
    $("smtp-tls").value = st.smtpTlsName || "";
    $("abo-mail-box").classList.toggle("hidden", !st.mail);
  }

  $("abo-mail").addEventListener("change", () => $("abo-mail-box").classList.toggle("hidden", !$("abo-mail").checked));

  function aboSettingsBody() {
    return {
      warnDays: Number($("abo-warn").value) || 30, remindDays: Number($("abo-remind").value) || 0,
      auto: $("abo-auto").checked, mail: $("abo-mail").checked, mailTo: $("abo-to").value.trim(), mailUsers: $("abo-users").checked, crashMail: $("crash-mail").checked,
      smtpHost: $("smtp-host").value.trim(), smtpPort: Number($("smtp-port").value) || 587, smtpSecurity: $("smtp-sec").value,
      smtpUser: $("smtp-user").value.trim(), smtpPassword: $("smtp-pass").value || null, smtpFrom: $("smtp-from").value.trim(),
      smtpTlsName: $("smtp-tls").value.trim(),
    };
  }

  $("b-abo-save").addEventListener("click", async () => {
    try {
      state.abo = await api("PUT", "/api/admin/abo/settings", aboSettingsBody());
      renderAbos();
      await reload();
      msg("abo-set-msg", "Gespeichert.", true);
    } catch (e) { msg("abo-set-msg", e.message); }
  });

  $("b-abo-test").addEventListener("click", async () => {
    msg("abo-set-msg", "Sende …", true);
    try {
      state.abo = await api("PUT", "/api/admin/abo/settings", aboSettingsBody());
      renderAbos();
      await api("POST", "/api/admin/abo/test-mail");
      msg("abo-set-msg", "Test-Mail verschickt – schau in dein Postfach.", true);
    } catch (e) { msg("abo-set-msg", e.message); }
  });

  $("b-abo-refresh").addEventListener("click", async () => {
    msg("abo-msg", "Frage die Anbieter …", true);
    try {
      const r = await api("POST", "/api/admin/abo/refresh");
      state.abo = r;
      renderAbos();
      await reload();
      const f = r.refresh;
      msg("abo-msg", f.checked ? (f.found + " von " + f.checked + " Xtream-Zugängen melden ein Ablaufdatum" + (f.failed ? ", " + f.failed + " nicht erreichbar" : "") + ".")
        : "Keine Xtream-Zugänge mit Zugangsdaten.", true);
    } catch (e) { msg("abo-msg", e.message); }
  });

  $("q-users").addEventListener("input", renderUsers);
  $("q-sources").addEventListener("input", renderSources);

  // ------------------------------------------------------------ Bestätigen
  function confirmThen(title, text, action) {
    const d = $("d-confirm");
    $("dc-title").textContent = title;
    $("dc-text").textContent = text;
    d.returnValue = "";
    d.onclose = async () => {
      if (d.returnValue !== "yes") return;
      try { await action(); await reload(); } catch (e) { alert(e.message); }
    };
    d.showModal();
  }

  // ------------------------------------------------------------ Benutzer-Dialog (Zugangsdaten je Anbieter)
  function assignmentRows(u) {
    const box = $("u-assign");
    box.replaceChildren();
    const sources = managedSources();
    if (!sources.length) { box.append(el("span", { class: "muted" }, "Noch keine Anbieter – zuerst unter „Anbieter“ anlegen.")); return; }
    for (const s of sources) {
      const a = (u ? u.assignments : []).find((x) => x.sourceId === s.id);
      const link = linkOnly(s);
      const cb = el("input", { type: "checkbox", checked: !!a, "aria-label": s.name });
      // Altbestand: Zugangsdaten lagen früher am Anbieter -> vorbefüllen, beim Speichern wandern sie zum Benutzer
      const user = el("input", {
        type: "text", autocomplete: "off", spellcheck: "false",
        placeholder: link ? "persönlicher M3U-Link (leer = Link des Anbieters)" : "Benutzername (oder Xtream-Link einfügen)",
        value: a ? (link ? a.m3uUrl : a.username || s.username || "") : "",
      });
      const pass = el("input", {
        type: "text", autocomplete: "off", spellcheck: "false", placeholder: "Passwort",
        value: a && !link ? a.password || (a.username ? "" : s.password || "") : "",
      });
      if (link) pass.style.visibility = "hidden";
      const sync = () => { user.disabled = pass.disabled = !cb.checked; };
      cb.addEventListener("change", () => { sync(); if (cb.checked) user.focus(); });
      user.addEventListener("change", () => {
        const p = !link && parseXtreamLink(user.value);
        if (!p) return;
        user.value = p.username;
        pass.value = p.password;
        if (s.server && p.server.replace(/\/$/, "") !== s.server.replace(/\/$/, "")) {
          msg("du-msg", "Hinweis: Der Link zeigt auf " + p.server + ", der Anbieter auf " + s.server + ".", true);
        }
      });
      sync();
      const row = el("div", { class: "assign" }, cb,
        el("div", { class: "name" }, s.name, el("small", {}, s.type === "xtream" ? s.server : (link ? "M3U" : "M3U mit Vorlage"))),
        user, pass);
      row.dataset.source = s.id;
      box.append(row);
    }
  }

  function collectAssignments() {
    return [...$("u-assign").querySelectorAll(".assign")]
      .filter((r) => r.querySelector("input[type=checkbox]").checked)
      .map((r) => {
        const s = sourceById(r.dataset.source);
        const [user, pass] = r.querySelectorAll("input[type=text]");
        return linkOnly(s)
          ? { sourceId: s.id, username: "", password: "", m3uUrl: user.value.trim() }
          : { sourceId: s.id, username: user.value.trim(), password: pass.value, m3uUrl: "" };
      });
  }

  let nameAuto = false;   // Benutzername stammt vom Vorschlag (darf beim Ändern des Anzeigenamens nachziehen)
  async function suggest(name) {
    return api("GET", "/api/admin/suggest?" + new URLSearchParams({ name: name || "" }));
  }
  async function suggestName() {
    try { $("u-name").value = (await suggest($("u-display").value.trim())).username; nameAuto = true; } catch (e) { msg("du-msg", e.message); }
  }
  async function suggestPass() {
    try { $("u-pass").value = (await suggest("")).password; } catch (e) { msg("du-msg", e.message); }
  }
  $("u-name-gen").addEventListener("click", suggestName);
  $("u-pass-gen").addEventListener("click", suggestPass);
  $("u-name").addEventListener("input", () => { nameAuto = false; });
  $("u-display").addEventListener("change", () => { if (!state.editUser && (nameAuto || !$("u-name").value.trim())) suggestName(); });

  function openUser(u) {
    state.editUser = u || null;
    $("du-title").textContent = u ? "Benutzer bearbeiten" : "Neuer Benutzer";
    $("u-name").value = u ? u.username : "";
    $("u-display").value = u ? u.displayName || "" : "";
    $("u-email").value = u ? u.email || "" : "";
    $("u-abomail").checked = !!(u && u.aboMail);
    $("u-pass").value = "";
    $("u-pass").required = false;
    $("u-name").required = !!u;
    $("u-pass-new").classList.toggle("hidden", !!u);
    $("u-pass-edit").classList.toggle("hidden", !u);
    nameAuto = false;
    if (!u) suggestPass();
    $("u-canadd").checked = u ? u.canAddSources : true;
    $("u-disabled").checked = u ? u.disabled : false;
    $("u-adminlink").checked = !!(u && u.adminLink);
    assignmentRows(u);
    msg("du-msg", "");
    $("d-user").showModal();
  }
  $("b-add-user").addEventListener("click", () => openUser(null));

  $("f-user").addEventListener("submit", async (ev) => {
    if (ev.submitter && ev.submitter.value === "cancel") return;
    ev.preventDefault();
    const assignments = collectAssignments();
    const missing = assignments.filter((a) => !linkOnly(sourceById(a.sourceId)) && !a.username).map((a) => sourceById(a.sourceId).name);
    if (missing.length) return msg("du-msg", "Benutzername fehlt bei: " + missing.join(", "));
    const body = {
      username: $("u-name").value.trim(), displayName: $("u-display").value.trim() || null,
      canAddSources: $("u-canadd").checked, disabled: $("u-disabled").checked, assignments,
      email: $("u-email").value.trim(), aboMail: $("u-abomail").checked && !!$("u-email").value.trim(),
      adminLink: $("u-adminlink").checked,
    };
    if (!state.editUser) {
      if ($("u-pass").value && $("u-pass").value.length < 6) return msg("du-msg", "Das Passwort braucht mindestens 6 Zeichen (oder leer lassen = wird erzeugt).");
      if ($("u-pass").value) body.password = $("u-pass").value;
      if (!body.username) delete body.username;
    }
    try {
      if (state.editUser) {
        await api("PUT", "/api/admin/users/" + state.editUser.id, body);
        $("d-user").close();
      } else {
        const r = await api("POST", "/api/admin/users", body);
        $("d-user").close();
        showCredentials(r.displayName || r.username, r.username, r.password, "Benutzer angelegt");
      }
      await reload();
    } catch (e) { msg("du-msg", e.message); }
  });

  // Passwort zurücksetzen (das bisherige ist nicht einsehbar)
  $("u-pass-reset").addEventListener("click", () => openReset(state.editUser));
  function openReset(u) {
    if (!u) return;
    state.editUser = u;
    $("dr-text").textContent = "„" + (u.displayName || u.username) + "“ bekommt ein neues, erzeugtes Passwort. Angemeldete Geräte bleiben angemeldet, "
      + "außer du hakst es unten an.";
    $("dr-logout").checked = false;
    msg("dr-msg", "");
    $("d-reset").showModal();
  }
  $("dr-cancel").addEventListener("click", () => $("d-reset").close());
  $("dr-ok").addEventListener("click", async () => {
    const u = state.editUser;
    try {
      const r = await api("POST", "/api/admin/users/" + u.id + "/password", { logoutDevices: $("dr-logout").checked });
      $("d-reset").close();
      $("d-user").close();
      showCredentials(u.displayName || u.username, r.username, r.password, "Neues Passwort");
      reload();
    } catch (e) { msg("dr-msg", e.message); }
  });

  /** pass === null: Info später nochmal teilen – das Passwort ist nur als Hash gespeichert und nicht mehr einsehbar. */
  let credUser = null;
  function showCredentials(who, user, pass, title, u) {
    const known = pass != null;
    credUser = known ? null : u;
    $("dc-title").textContent = title + " – " + who;
    $("dc-server").textContent = location.origin;
    $("dc-user").textContent = user;
    $("dc-pass").textContent = known ? pass : "wie bereits mitgeteilt";
    $("dc-pass").classList.toggle("mono", known);
    $("dc-hint").textContent = known ? "Das Passwort wird nur jetzt angezeigt. Am besten gleich kopieren und weitergeben."
      : "Das Passwort ist nur verschlüsselt gespeichert und lässt sich nicht mehr anzeigen. Vergessen? Dann ein neues erzeugen.";
    $("dc-newpass").classList.toggle("hidden", known);
    $("dc-note").textContent = "";
    $("d-cred").showModal();
  }
  $("dc-close").addEventListener("click", () => {
    $("dc-pass").textContent = "";
    $("d-cred").close();
  });
  $("dc-newpass").addEventListener("click", () => {
    $("d-cred").close();
    openReset(credUser);
  });
  $("dc-copy").addEventListener("click", async () => {
    const text = "StreamDock-Zugang\nServer: " + $("dc-server").textContent + "\nBenutzername: " + $("dc-user").textContent
      + "\nPasswort: " + $("dc-pass").textContent + "\n(Passwort ändern: App → Einstellungen → Konto)";
    let ok = false;
    try { await navigator.clipboard.writeText(text); ok = true; } catch (e) { /* ohne https nicht erlaubt */ }
    if (!ok) {
      const t = el("textarea", { style: "position:fixed;opacity:0" }, text);
      $("d-cred").append(t);
      t.select();
      try { ok = document.execCommand("copy"); } catch (e) { ok = false; }
      t.remove();
    }
    note("dc-note", ok ? "✓ In die Zwischenablage kopiert" : "Kopieren nicht möglich – bitte markieren und mit Strg+C kopieren");
  });

  // ------------------------------------------------------------ Anbieter-Dialog (nur Adresse)
  function syncType() {
    const x = $("so-type").value === "xtream";
    $("so-xtream").classList.toggle("hidden", !x);
    $("so-m3u").classList.toggle("hidden", x);
  }
  $("so-type").addEventListener("change", syncType);
  // Kompletten Xtream-Link eingefügt -> nur die Adresse übernehmen; Zugangsdaten gehören zum Benutzer
  $("so-server").addEventListener("change", () => {
    const p = parseXtreamLink($("so-server").value);
    if (p) $("so-server").value = p.server;
  });

  function openSource(s) {
    state.editSource = s || null;
    $("ds-title").textContent = s ? "Anbieter bearbeiten" : "Neuer Anbieter";
    $("so-name").value = s ? s.name : "";
    $("so-type").value = s ? s.type : "xtream";
    $("so-server").value = s ? s.server : "";
    $("so-url").value = s ? s.m3uUrl : "";
    syncType();
    msg("ds-msg", "");
    $("d-source").showModal();
  }
  $("b-add-source").addEventListener("click", () => openSource(null));

  $("f-source").addEventListener("submit", async (ev) => {
    if (ev.submitter && ev.submitter.value === "cancel") return;
    ev.preventDefault();
    const old = state.editSource;
    const body = {
      name: $("so-name").value.trim(), type: $("so-type").value,
      server: $("so-server").value.trim(), m3uUrl: $("so-url").value.trim(),
      // Altbestand (Zugangsdaten am Anbieter) unverändert lassen – dient als Rückfall
      username: old ? old.username || "" : "", password: old ? old.password || "" : "",
    };
    try {
      if (old) await api("PUT", "/api/admin/sources/" + old.id, body);
      else await api("POST", "/api/admin/sources", body);
      $("d-source").close();
      await reload();
    } catch (e) { msg("ds-msg", e.message); }
  });

  // ------------------------------------------------------------ Favoriten eines Benutzers
  async function openFavorites(u) {
    $("df-title").textContent = "Favoriten von " + (u.displayName || u.username);
    $("df-name").value = "";
    try {
      const r = await api("GET", "/api/admin/users/" + u.id + "/favorites");
      state.fav = { user: u, version: r.version, data: normalizeFavs(r.data), dirty: false, sel: new Set() };
      $("df-hits").replaceChildren();
      $("df-copy-user").replaceChildren(el("option", { value: "" }, "Auswahl kopieren zu …"),
        ...state.users.filter((x) => x.id !== u.id).map((x) => el("option", { value: String(x.id) }, x.displayName || x.username)));
      renderFavs();
      msg("df-msg", r.version ? "" : "Noch keine Favoriten am Server – du kannst hier welche anlegen.", true);
      $("d-favs").showModal();
    } catch (e) { alert(e.message); }
  }

  function normalizeFavs(data) {
    const d = data && typeof data === "object" ? data : {};
    d.version = d.version || 1;
    d.favorites = Array.isArray(d.favorites) ? d.favorites : [];
    d.smartLists = Array.isArray(d.smartLists) ? d.smartLists : [];
    d.groups = Array.isArray(d.groups) && d.groups.length ? d.groups : ["Favoriten"];
    for (const f of d.favorites) if (!d.groups.includes(f.group)) d.groups.push(f.group);
    return d;
  }

  // Wie in den Apps: selbst sortierte Gruppen (customOrder) nach Position, alle anderen A–Z
  const favsIn = (g) => {
    const d0 = state.fav.data, custom = (d0.customOrder || []).includes(g);
    return d0.favorites.filter((f) => f.group === g).sort((a, b) => custom ? a.position - b.position :
      String(a.label || "").localeCompare(String(b.label || ""), "de", { numeric: true, sensitivity: "base", ignorePunctuation: true }) ||
      a.position - b.position);
  };
  const renumber = (g) => favsIn(g).forEach((f, i) => { f.position = i; });
  function changed() { state.fav.dirty = true; renderFavs(); msg("df-msg", "Noch nicht gespeichert", true); }

  /** Neue Reihenfolge (Kennungen) einer Gruppe übernehmen – damit gilt dort die eigene Reihenfolge. */
  function reorderGroup(g, ids) {
    const d = state.fav.data;
    const pos = new Map(ids.map((id, i) => [id, i]));
    d.favorites.forEach((f) => { if (f.group === g && pos.has(f.id)) f.position = pos.get(f.id); });
    d.customOrder = Array.isArray(d.customOrder) ? d.customOrder : [];
    if (!d.customOrder.includes(g)) d.customOrder.push(g);
    changed();
  }

  // Verschieben macht aus der A–Z-Gruppe eine selbst sortierte (ausgehend von der angezeigten Reihenfolge)
  function swap(list, i, j) {
    if (j < 0 || j >= list.length) return;
    const d = state.fav.data, g = list[i].group;
    list.forEach((f, k) => { f.position = k; });
    [list[i].position, list[j].position] = [list[j].position, list[i].position];
    d.customOrder = Array.isArray(d.customOrder) ? d.customOrder : [];
    if (!d.customOrder.includes(g)) d.customOrder.push(g);
    changed();
  }

  function groupSelect(exclude, label, onPick) {
    const s = el("select", { title: label }, el("option", { value: "" }, label),
      state.fav.data.groups.filter((g) => g !== exclude).map((g) => el("option", { value: g }, g)));
    s.addEventListener("change", () => { if (s.value) onPick(s.value); });
    return s;
  }

  function renderFavs() {
    const d = state.fav.data;
    // gewählte Zielgruppe behalten (vorher sprang sie nach jedem Hinzufügen auf die erste zurück)
    const sel = $("df-group"), cur = state.fav.target || sel.value;
    sel.replaceChildren(...d.groups.map((g) => el("option", { value: g }, g)));
    if (cur && d.groups.includes(cur)) sel.value = cur;
    const box = $("df-list");
    box.replaceChildren();
    d.groups.forEach((g, gi) => {
      renumber(g);
      const items = favsIn(g);
      const many = d.groups.length > 1;
      box.append(el("div", { class: "fav-group" },
        el("header", {},
          el("b", {}, g, el("span", { class: "muted", style: "font-weight:400" }, "  · " + items.length +
            (items.some((f) => String(f.id).startsWith("sl:")) ? " · aus Senderliste (Tab „Senderlisten“)" : ""))),
          el("button", { type: "button", class: "small", title: "Gruppe nach oben", disabled: gi === 0,
            onclick: () => { d.groups.splice(gi - 1, 0, d.groups.splice(gi, 1)[0]); changed(); } }, "↑"),
          el("button", { type: "button", class: "small", title: "Gruppe nach unten", disabled: gi === d.groups.length - 1,
            onclick: () => { d.groups.splice(gi + 1, 0, d.groups.splice(gi, 1)[0]); changed(); } }, "↓"),
          el("button", { type: "button", class: "small", onclick: () => {
            const n = (prompt("Neuer Name für „" + g + "“", g) || "").trim();
            if (!n || n === g) return;
            if (d.groups.includes(n)) return alert("Diese Gruppe gibt es schon.");
            d.groups[gi] = n;
            d.favorites.forEach((f) => { if (f.group === g) f.group = n; });
            for (const k of ["customOrder", "hiddenGroups", "adultGroups"])
              if (Array.isArray(d[k])) d[k] = d[k].map((x) => (x === g ? n : x));
            changed();
          } }, "Umbenennen"),
          items.length ? el("button", { type: "button", class: "small", title: "Diese Gruppe einmalig als gemeinsame Senderliste übernehmen (z. B. für andere Benutzer)",
            onclick: () => openList(null, { name: g, entries: items.map((f) => listEntryOf(f)) }) }, "→ Senderliste") : null,
          (d.customOrder || []).includes(g) ? el("button", { type: "button", class: "small", title: "Eigene Reihenfolge verwerfen", onclick: () => {
            d.customOrder = d.customOrder.filter((x) => x !== g);
            renumber(g);
            changed();
          } }, "A–Z") : null,
          el("button", { type: "button", class: "small danger", onclick: () => {
            if (!confirm("Gruppe „" + g + "“ mit " + items.length + " Einträgen löschen?")) return;
            d.groups.splice(gi, 1);
            d.favorites = d.favorites.filter((f) => f.group !== g);
            for (const k of ["customOrder", "hiddenGroups", "adultGroups"])
              if (Array.isArray(d[k])) d[k] = d[k].filter((x) => x !== g);
            if (!d.groups.length) d.groups.push("Favoriten");
            changed();
          } }, "Löschen")),
        items.length ? items.map((f, i) => el("div", { class: "fav-item", "data-key": f.id, "data-group": g },
          el("span", { class: "grip", title: "Ziehen zum Sortieren (ausgewählte wandern mit)" }, "⋮⋮"),
          el("input", { type: "checkbox", checked: state.fav.sel.has(f.id), title: "auswählen (verschieben, kopieren, exportieren)",
            onchange: (e) => { if (e.target.checked) state.fav.sel.add(f.id); else state.fav.sel.delete(f.id); selInfo(); } }),
          el("div", { class: "lbl" }, f.label,
            el("small", {}, (f.kind === "LIVE" ? "Live" : f.kind === "MOVIE" ? "Film" : f.kind === "SERIES" ? "Serie" : f.kind || "")
              + (f.lastStreamId ? "" : " · wird in der App zugeordnet"))),
          el("button", { type: "button", class: "small", title: "Nach oben", disabled: i === 0, onclick: () => swap(items, i, i - 1) }, "↑"),
          el("button", { type: "button", class: "small", title: "Nach unten", disabled: i === items.length - 1, onclick: () => swap(items, i, i + 1) }, "↓"),
          many ? groupSelect(g, "Kopieren nach …", (to) => {
            if (favsIn(to).some((x) => x.label === f.label && x.kind === f.kind)) return alert("Ist in „" + to + "“ schon vorhanden.");
            d.favorites.push(Object.assign({}, f, { id: uuid(), group: to, position: favsIn(to).length, presetId: null }));
            changed();
          }) : null,
          many ? groupSelect(g, "Verschieben nach …", (to) => {
            f.group = to; f.position = favsIn(to).length;
            changed();
          }) : null,
          el("button", { type: "button", class: "small danger", title: "Entfernen",
            onclick: () => { d.favorites = d.favorites.filter((x) => x.id !== f.id); state.fav.sel.delete(f.id); changed(); } }, "✕"),
        )) : el("div", { class: "fav-item muted" }, "leer")));
    });
    // Ziehen innerhalb einer Gruppe
    for (const g of d.groups) {
      const rows = [...box.querySelectorAll(".fav-item[data-key]")].filter((r) => r.dataset.group === g);
      sortable(rows, rows.map((r) => r.dataset.key), state.fav.sel, (ids) => reorderGroup(g, ids));
    }
    if (state.fav.flash) {
      const r = box.querySelector('.fav-item[data-key="' + CSS.escape(state.fav.flash) + '"]');
      if (r) { r.classList.add("flash"); r.scrollIntoView({ block: "nearest" }); }
      state.fav.flash = null;
    }
    selInfo();
  }

  function selInfo() {
    const n = state.fav.sel.size;
    $("df-selcount").textContent = n ? n + " ausgewählt" : "";
    $("df-all").checked = n > 0 && n === state.fav.data.favorites.length;
    const d = state.fav.data;
    const edge = (top) => {
      for (const g of d.groups) {
        const ids = favsIn(g).map((f) => f.id);
        if (ids.some((id) => state.fav.sel.has(id))) reorderGroup(g, toEdge(ids, state.fav.sel, top));
      }
    };
    $("df-selacts").replaceChildren(...(n ? [
      el("button", { type: "button", class: "small", title: "Ausgewählte in ihrer Gruppe ganz nach oben", onclick: () => edge(true) }, "⇈ ganz oben"),
      el("button", { type: "button", class: "small", title: "Ausgewählte in ihrer Gruppe ganz nach unten", onclick: () => edge(false) }, "⇊ ganz unten"),
      Object.assign(groupSelect(null, "Verschieben nach …", (to) => {
        let pos = favsIn(to).length;
        d.favorites.forEach((f) => { if (state.fav.sel.has(f.id) && f.group !== to) { f.group = to; f.position = pos++; } });
        changed();
      }), { style: "width:auto;padding:6px 10px;font-size:13px" }),
      el("button", { type: "button", class: "small danger", onclick: () => {
        if (!confirm(n + " Einträge entfernen?")) return;
        d.favorites = d.favorites.filter((f) => !state.fav.sel.has(f.id));
        state.fav.sel.clear();
        changed();
      } }, "Entfernen"),
    ] : []));
  }

  /** Ausgewählte (oder alle) Favoriten als eigenständiges Paket. */
  function selection() {
    const d = state.fav.data;
    const pick = state.fav.sel.size ? d.favorites.filter((f) => state.fav.sel.has(f.id)) : d.favorites;
    const groups = d.groups.filter((g) => pick.some((f) => f.group === g));
    return { format: "streamdock-favorites", version: 1, groups, favorites: pick.map((f) => Object.assign({}, f)) };
  }

  /** Paket in Favoritendaten übernehmen: neue IDs, fehlende Gruppen anlegen, Doppelte überspringen. */
  function mergeInto(data, pack) {
    let added = 0;
    for (const g of pack.groups || []) if (!data.groups.includes(g)) data.groups.push(g);
    for (const f of pack.favorites || []) {
      if (!f || !f.label) continue;
      const g = f.group || data.groups[0];
      if (!data.groups.includes(g)) data.groups.push(g);
      const dup = data.favorites.some((x) => x.group === g && x.kind === f.kind && (x.anchorKey || x.label) === (f.anchorKey || f.label));
      if (dup) continue;
      const pos = data.favorites.filter((x) => x.group === g).length;
      data.favorites.push(Object.assign({}, f, { id: uuid(), group: g, position: pos, presetId: null }));
      added++;
    }
    return added;
  }

  $("df-all").addEventListener("change", (e) => {
    state.fav.sel = new Set(e.target.checked ? state.fav.data.favorites.map((f) => f.id) : []);
    renderFavs();
  });

  $("df-export").addEventListener("click", () => {
    const pack = selection();
    if (!pack.favorites.length) return msg("df-msg", "Keine Favoriten zum Exportieren.");
    pack.exportedFrom = state.fav.user.username;
    const blob = new Blob([JSON.stringify(pack, null, 2)], { type: "application/json" });
    const a = el("a", { href: URL.createObjectURL(blob), download: "favoriten-" + state.fav.user.username + ".json" });
    document.body.append(a);
    a.click();
    setTimeout(() => { URL.revokeObjectURL(a.href); a.remove(); }, 1000);
    msg("df-msg", pack.favorites.length + " Favoriten exportiert.", true);
  });

  $("df-import").addEventListener("click", () => $("df-file").click());
  $("df-file").addEventListener("change", async (e) => {
    const file = e.target.files[0];
    e.target.value = "";
    if (!file) return;
    try {
      const pack = JSON.parse(await file.text());
      const n = mergeInto(state.fav.data, pack.favorites ? pack : { favorites: [], groups: [] });
      changed();
      msg("df-msg", n + " Favoriten importiert – zum Übernehmen „Speichern“.", true);
    } catch (err) { msg("df-msg", "Datei nicht lesbar: " + err.message); }
  });

  $("df-copy-user").addEventListener("change", async (e) => {
    const target = state.users.find((x) => String(x.id) === e.target.value);
    e.target.value = "";
    if (!target) return;
    const pack = selection();
    if (!pack.favorites.length) return msg("df-msg", "Keine Favoriten ausgewählt.");
    if (!confirm(pack.favorites.length + " Favoriten zu " + (target.displayName || target.username) + " kopieren?")) return;
    for (let attempt = 0; attempt < 2; attempt++) {
      try {
        const r = await api("GET", "/api/admin/users/" + target.id + "/favorites");
        const data = normalizeFavs(r.data);
        const n = mergeInto(data, pack);
        await api("PUT", "/api/admin/users/" + target.id + "/favorites", { baseVersion: r.version, data });
        return msg("df-msg", n + " Favoriten zu " + (target.displayName || target.username) + " kopiert.", true);
      } catch (err) {
        if (err.status !== 409 || attempt) return msg("df-msg", err.message);
      }
    }
  });

  // Sendersuche in den echten Senderlisten (vom EPG-Dienst des Servers)
  let searchTimer = 0;
  $("df-name").addEventListener("input", () => {
    clearTimeout(searchTimer);
    searchTimer = setTimeout(searchChannels, 220);
  });

  async function searchChannels() {
    const q = $("df-name").value.trim();
    const box = $("df-hits");
    if (q.length < 2) { box.replaceChildren(); return; }
    let hits = [];
    try { hits = await api("GET", "/api/admin/channels?" + new URLSearchParams({ q, uid: state.fav.user.id, limit: 40 })); }
    catch (e) { box.replaceChildren(el("div", { class: "muted" }, e.message)); return; }
    if ($("df-name").value.trim() !== q) return;
    if (!hits.length) {
      box.replaceChildren(el("div", { class: "muted", style: "padding:6px 10px" },
        "Kein Sender gefunden. (Senderlisten fehlen? Reiter „TV-Programm“ → „Jetzt aktualisieren“.) Mit „+ per Name“ trotzdem anlegen."));
      return;
    }
    box.replaceChildren(...hits.map((h) => el("div", { class: "hit" },
      h.logo ? el("img", { src: h.logo, alt: "", loading: "lazy", referrerpolicy: "no-referrer" }) : el("span", { style: "width:34px" }),
      el("div", { class: "lbl" }, h.name,
        el("small", {}, [h.sourceName, h.category, h.now ? "Jetzt: " + h.now : null].filter(Boolean).join(" · "))),
      hitButton(h),
    )));
  }

  /** „+ Gruppe“ bzw. „✓ in Gruppe“, wenn der Sender dort schon drin ist. */
  function hitButton(h) {
    const g = $("df-group").value || state.fav.data.groups[0];
    const inGroup = () => favsIn(g).some((f) => f.kind === "LIVE" && (f.anchorKey ? f.anchorKey === h.anchorKey && f.label === h.name : f.label === h.name));
    const b = el("button", { type: "button", class: "small primary" });
    const show = () => {
      const has = inGroup();
      b.textContent = has ? "✓ in " + g : "+ " + g;
      b.className = "small " + (has ? "added" : "primary");
      b.disabled = has;
    };
    b.addEventListener("click", () => { addChannel(h); show(); });
    show();
    return b;
  }

  function addChannel(h) {
    const d = state.fav.data;
    const g = $("df-group").value || d.groups[0];
    if (favsIn(g).some((f) => f.anchorKey === h.anchorKey && f.kind === "LIVE")) return msg("df-msg", "„" + h.name + "“ ist in „" + g + "“ schon drin.");
    d.favorites.push({
      id: uuid(), kind: "LIVE", label: h.name, anchorKey: h.anchorKey, slotKey: h.slotKey || null, epgId: h.epgId || null,
      categoryKey: h.categoryKey || null, quality: h.quality || "UNKNOWN", lastStreamId: h.streamId, position: favsIn(g).length,
      group: g, presetId: null, lastSource: h.sourceId,
    });
    state.fav.flash = d.favorites[d.favorites.length - 1].id;
    changed();
    note("df-note", "✓ „" + h.name + "“ zu „" + g + "“ hinzugefügt – zum Übernehmen „Speichern“");
  }

  $("df-add").addEventListener("click", () => {
    const name = $("df-name").value.trim();
    if (!name) return $("df-name").focus();
    const g = $("df-group").value || state.fav.data.groups[0];
    // Den passenden Sender sucht die App beim nächsten Abgleich selbst (sie kennt die Senderliste)
    state.fav.data.favorites.push({
      id: uuid(), kind: "LIVE", label: name, anchorKey: "", slotKey: null, epgId: null, categoryKey: null,
      quality: "UNKNOWN", lastStreamId: null, position: favsIn(g).length, group: g, presetId: null, lastSource: null,
    });
    $("df-name").value = "";
    $("df-name").focus();
    changed();
  });
  $("df-name").addEventListener("keydown", (e) => {
    if (e.key !== "Enter") return;
    e.preventDefault();
    const first = $("df-hits").querySelector(".hit button");
    if (first) first.click(); else $("df-add").click();
  });
  $("df-add-group").addEventListener("click", () => {
    const n = (prompt("Name der neuen Gruppe") || "").trim();
    if (!n) return;
    if (state.fav.data.groups.includes(n)) return alert("Diese Gruppe gibt es schon.");
    state.fav.data.groups.push(n);
    state.fav.target = n;
    changed();
    searchChannels();
  });
  // Zielgruppe gewechselt: merken und die „+ Gruppe“-Knöpfe der Treffer anpassen
  $("df-group").addEventListener("change", () => {
    if (state.fav) state.fav.target = $("df-group").value;
    searchChannels();
  });
  $("df-close").addEventListener("click", () => {
    if (state.fav && state.fav.dirty && !confirm("Ungespeicherte Änderungen verwerfen?")) return;
    $("d-favs").close();
  });
  $("d-favs").addEventListener("cancel", (e) => {
    if (state.fav && state.fav.dirty && !confirm("Ungespeicherte Änderungen verwerfen?")) e.preventDefault();
  });
  $("df-save").addEventListener("click", async () => {
    const f = state.fav;
    try {
      const r = await api("PUT", "/api/admin/users/" + f.user.id + "/favorites", { baseVersion: f.version, data: f.data });
      f.version = r.version;
      f.dirty = false;
      renderFavs();
      msg("df-msg", "Gespeichert – die Geräte übernehmen es beim nächsten Start bzw. Abgleich.", true);
    } catch (e) {
      if (e.status === 409 && e.data) {
        f.version = e.data.version;
        f.data = normalizeFavs(e.data.data);
        f.dirty = false;
        renderFavs();
        msg("df-msg", "Ein Gerät hat die Favoriten inzwischen geändert – aktueller Stand geladen, bitte Änderung wiederholen.");
      } else msg("df-msg", e.message);
    }
  });

  // ------------------------------------------------------------ TV-Programm (EPG-Dienst)
  async function loadEpg() {
    const box = $("epg");
    let st;
    try { st = await api("GET", "/api/admin/epg"); } catch (e) { box.replaceChildren(empty(e.message)); return; }
    const running = st.state === "running";
    $("b-epg-refresh").disabled = running;
    const stat = (n, label) => el("div", {}, el("b", {}, String(n == null ? "–" : n)), label);
    const countries = Object.entries(st.countries || {}).sort((a, b) => b[1] - a[1]).map(([c, n]) => c + " (" + n + ")").join(", ");
    box.replaceChildren(
      el("div", { class: "stat" },
        stat(st.matched, "Sender mit Programm"),
        stat(st.channels != null ? st.channels : st.channelCount, "Sender insgesamt"),
        stat(st.stored, "Sendungen gespeichert"),
        stat(running ? "läuft …" : fmtTime(st.generatedAt || st.finishedAt), "Stand")),
      el("div", { class: "card", style: "max-width:none" },
        el("h3", { style: "margin-top:0" }, "Quellen"),
        (st.files || []).length ? el("ul", {}, st.files.map((f) => el("li", {}, f.name + " – " + f.channels + " Kanäle"))) : el("p", { class: "muted" }, "Noch keine."),
        countries ? el("p", { class: "muted" }, "Erkannte Länder: " + countries) : null,
        (st.sources || []).length ? el("p", { class: "muted" }, "Senderlisten: " + st.sources.map((x) => x.name + " (" + x.channels + (x.kept ? ", gerade nicht erreichbar – Liste vom letzten Mal" : "") + ")").join(", ")) : null,
        (st.errors || []).length ? el("div", {}, el("h3", {}, "Hinweise"), el("ul", {}, st.errors.map((e) => el("li", { class: "muted" }, e)))) : null,
        st.error ? el("p", { class: "msg err" }, st.error) : null),
    );
    if (running) setTimeout(() => { if (!$("tab-epg").classList.contains("hidden")) loadEpg(); }, 4000);
  }
  $("b-epg-refresh").addEventListener("click", async () => {
    try { await api("POST", "/api/admin/epg/refresh"); } catch (e) { alert(e.message); }
    setTimeout(loadEpg, 1500);
  });


  // ------------------------------------------------------------ Anbieter mehreren Benutzern zuweisen
  let srcUsers = null;
  async function openSourceUsers(s) {
    $("dsu-title").textContent = "„" + s.name + "“ – Benutzer";
    msg("dsu-msg", "");
    let rows;
    try { rows = await api("GET", "/api/admin/sources/" + s.id + "/users"); } catch (e) { return alert(e.message); }
    srcUsers = { source: s, rows };
    const link = linkOnly(s);
    $("dsu-list").replaceChildren(...(rows.length ? rows.map((r) => {
      const chk = el("input", { type: "checkbox", checked: r.assigned });
      const a = link
        ? el("input", { type: "text", placeholder: "eigener M3U-Link (leer = Link des Anbieters)", value: r.m3uUrl, autocomplete: "off" })
        : el("input", { type: "text", placeholder: "Benutzername", value: r.username, autocomplete: "off" });
      const b = link ? el("span") : el("input", { type: "password", placeholder: "Passwort", value: r.password, autocomplete: "new-password" });
      const on = () => { a.disabled = b.disabled = !chk.checked; };
      chk.addEventListener("change", on);
      on();
      r.ui = { chk, a, b };
      return el("div", { class: "su-row" }, el("label", { class: "chk" }, chk, " " + (r.displayName || r.user)), a, b);
    }) : [empty("Noch keine Benutzer.")]));
    $("d-srcusers").showModal();
  }
  $("dsu-close").addEventListener("click", () => $("d-srcusers").close());
  $("dsu-save").addEventListener("click", async () => {
    const { source, rows } = srcUsers;
    const link = linkOnly(source);
    const items = rows.filter((r) => r.ui.chk.checked).map((r) => link
      ? { userId: r.userId, m3uUrl: r.ui.a.value.trim() }
      : { userId: r.userId, username: r.ui.a.value.trim(), password: r.ui.b.value });
    const missing = link ? [] : items.filter((i) => !i.username).map((i) => rows.find((r) => r.userId === i.userId).user);
    if (missing.length && !source.username) return msg("dsu-msg", "Zugangsdaten fehlen bei: " + missing.join(", "));
    try {
      await api("PUT", "/api/admin/sources/" + source.id + "/users", { items });
      msg("dsu-msg", "Gespeichert – die Geräte übernehmen es beim nächsten Abgleich.", true);
      reload();
    } catch (e) { msg("dsu-msg", e.message); }
  });

  // ------------------------------------------------------------ Gemeinsame Senderlisten
  async function loadLists() {
    const box = $("lists");
    let lists;
    try { lists = await api("GET", "/api/admin/lists"); } catch (e) { box.replaceChildren(empty(e.message)); return; }
    if (!lists.length) {
      box.replaceChildren(empty("Noch keine Senderlisten – „+ Senderliste“ oder bei einem Benutzer unter Favoriten eine Gruppe mit „→ Senderliste“ übernehmen."));
      return;
    }
    const userName = (id) => { const u = state.users.find((x) => x.id === id); return u ? (u.displayName || u.username) : "?"; };
    box.replaceChildren(el("table", {},
      el("thead", {}, el("tr", {}, el("th", {}, "Name"), el("th", {}, "Sender"), el("th", {}, "Benutzer"), el("th", {}))),
      el("tbody", {}, lists.map((l) => el("tr", {},
        el("td", {}, l.name),
        el("td", {}, String(l.count) + (l.sortedAz ? " · A–Z" : " · eigene Reihenfolge")),
        el("td", {}, l.userIds.length ? l.userIds.map((id) => el("span", { class: "chip" }, userName(id))) : el("span", { class: "sub" }, "noch niemand")),
        el("td", { class: "act" },
          el("button", { class: "small", onclick: () => openList(l.id) }, "Bearbeiten"),
          el("button", { class: "small danger", onclick: () => confirmThen("Senderliste löschen?",
            "„" + l.name + "“ verschwindet bei allen zugeordneten Benutzern.", async () => { await api("DELETE", "/api/admin/lists/" + l.id); loadLists(); }) }, "Löschen")),
      )))));
  }

  /** Listeneintrag aus einem Favoriten bzw. Suchtreffer. */
  function listEntryOf(f) {
    return {
      id: uuid().replace(/[^0-9a-f]/gi, "").slice(0, 16) || String(Date.now()), kind: f.kind || "LIVE", label: f.label,
      anchorKey: f.anchorKey || "", slotKey: f.slotKey || null, epgId: f.epgId || null, categoryKey: f.categoryKey || null,
      quality: f.quality || "UNKNOWN", lastStreamId: f.lastStreamId || null, lastSource: f.lastSource || null, source: f.source || "",
    };
  }
  const sameEntry = (a, b) => (a.anchorKey && b.anchorKey ? a.anchorKey === b.anchorKey && a.label === b.label : a.label === b.label);

  let list = null;
  async function openList(id, prefill) {
    msg("dl-msg", "");
    $("dl-note").textContent = "";
    if (id) {
      try { list = await api("GET", "/api/admin/lists/" + id); } catch (e) { return alert(e.message); }
    } else {
      list = { id: null, name: (prefill && prefill.name) || "", entries: (prefill && prefill.entries) || [], sortedAz: false, userIds: [] };
    }
    list.sel = new Set();
    $("dl-title").textContent = id ? "Senderliste bearbeiten" : "Neue Senderliste";
    $("dl-name").value = list.name;
    $("dl-order").value = list.sortedAz ? "az" : "own";
    $("dl-q").value = "";
    $("dl-hits").replaceChildren();
    $("dl-users").replaceChildren(...(state.users.length ? state.users.map((u) =>
      el("label", { class: "chk" }, el("input", { type: "checkbox", value: String(u.id), checked: list.userIds.includes(u.id) }), " " + (u.displayName || u.username))
    ) : [el("span", { class: "muted" }, "Noch keine Benutzer.")]));
    $("dl-imp-user").replaceChildren(el("option", { value: "" }, "aus Favoriten eines Benutzers übernehmen …"),
      ...state.users.map((u) => el("option", { value: String(u.id) }, u.displayName || u.username)));
    $("dl-imp-group").classList.add("hidden");
    renderListEntries();
    if (prefill) msg("dl-msg", list.entries.length + " Sender aus „" + list.name + "“ übernommen (einmalig kopiert) – Benutzer anhaken und speichern.", true);
    if (!$("d-list").open) $("d-list").showModal();
    if (!id && !prefill) $("dl-name").focus();
  }

  const listAz = () => $("dl-order").value === "az";
  const byLabel = (a, b) => String(a.label).localeCompare(String(b.label), "de", { numeric: true, sensitivity: "base", ignorePunctuation: true });
  function listShown() { return listAz() ? list.entries.slice().sort(byLabel) : list.entries; }
  /** Wer verschiebt, sortiert selbst: A–Z wird zur eigenen Reihenfolge (ausgehend von der angezeigten). */
  function ensureOwn() {
    if (!listAz()) return;
    list.entries = listShown();
    $("dl-order").value = "own";
    note("dl-note", "Reihenfolge ist jetzt selbst sortiert");
  }
  function setOrder(ids) {
    const byId = new Map(list.entries.map((e) => [e.id, e]));
    list.entries = ids.map((k) => byId.get(k)).filter(Boolean);
    renderListEntries();
  }

  function renderListEntries() {
    const shown = listShown();
    const az = listAz();
    $("dl-count").textContent = "· " + shown.length;
    $("dl-all").checked = shown.length > 0 && list.sel.size === shown.length;
    $("dl-hint").textContent = shown.length < 2 ? "" : az ? "Automatisch A–Z. Zum eigenen Sortieren einfach ziehen oder ↑/↓ verwenden."
      : "Am Griff ⋮⋮ ziehen; markierte Einträge wandern gemeinsam mit.";
    const n = list.sel.size;
    $("dl-selacts").replaceChildren(...[
      n ? el("span", { class: "muted" }, n + " ausgewählt:") : null,
      n ? el("button", { type: "button", class: "small", onclick: () => { ensureOwn(); setOrder(toEdge(list.entries.map((e) => e.id), list.sel, true)); } }, "⇈ ganz oben") : null,
      n ? el("button", { type: "button", class: "small", onclick: () => { ensureOwn(); setOrder(toEdge(list.entries.map((e) => e.id), list.sel, false)); } }, "⇊ ganz unten") : null,
      n ? el("button", { type: "button", class: "small danger", onclick: () => {
        list.entries = list.entries.filter((e) => !list.sel.has(e.id)); list.sel.clear(); renderListEntries();
      } }, "Entfernen") : null,
      !az && shown.length > 1 ? el("button", { type: "button", class: "small", title: "Einmal alphabetisch ordnen, danach weiter frei sortierbar",
        onclick: () => { list.entries.sort(byLabel); renderListEntries(); } }, "einmal A–Z ordnen") : null,
    ].filter(Boolean));
    const rows = shown.map((e, i) => el("div", { class: "entry", "data-key": e.id },
      el("span", { class: "grip", title: "Ziehen zum Sortieren" }, "⋮⋮"),
      el("input", { type: "checkbox", checked: list.sel.has(e.id), onchange: (ev) => {
        if (ev.target.checked) list.sel.add(e.id); else list.sel.delete(e.id);
        renderListEntries();
      } }),
      el("div", { class: "lbl" }, e.label, el("small", {}, e.source || "")),
      el("button", { type: "button", class: "small", title: "nach oben", disabled: i === 0, onclick: () => moveEntry(e, -1) }, "↑"),
      el("button", { type: "button", class: "small", title: "nach unten", disabled: i === shown.length - 1, onclick: () => moveEntry(e, 1) }, "↓"),
      el("button", { type: "button", class: "small danger", title: "Entfernen", onclick: () => {
        list.entries = list.entries.filter((x) => x !== e); list.sel.delete(e.id); renderListEntries(); searchForList(true);
      } }, "✕"),
    ));
    $("dl-entries").replaceChildren(...(rows.length ? rows
      : [el("div", { class: "muted", style: "padding:6px 10px" }, "Noch keine Sender – oben suchen und mit „+“ hinzufügen oder aus den Favoriten eines Benutzers übernehmen.")]));
    sortable(rows, shown.map((e) => e.id), list.sel, (ids) => { ensureOwn(); setOrder(ids); });
    if (list.flash) {
      const r = rows.find((x) => x.dataset.key === list.flash);
      if (r) r.classList.add("flash");
      list.flash = null;
    }
  }
  function moveEntry(e, d) {
    ensureOwn();
    const i = list.entries.indexOf(e), j = i + d;
    if (i < 0 || j < 0 || j >= list.entries.length) return;
    [list.entries[i], list.entries[j]] = [list.entries[j], list.entries[i]];
    renderListEntries();
  }
  $("dl-order").addEventListener("change", () => {
    if (!listAz()) note("dl-note", "Eigene Reihenfolge: so wie hinzugefügt – frei sortierbar");
    renderListEntries();
  });
  $("dl-all").addEventListener("change", (e) => {
    list.sel = new Set(e.target.checked ? list.entries.map((x) => x.id) : []);
    renderListEntries();
  });

  let listTimer = 0;
  $("dl-q").addEventListener("input", () => { clearTimeout(listTimer); listTimer = setTimeout(searchForList, 220); });
  async function searchForList(refreshOnly) {
    const q = $("dl-q").value.trim();
    const box = $("dl-hits");
    if (q.length < 2) { box.replaceChildren(); return; }
    let hits = [];
    try { hits = await api("GET", "/api/admin/channels?" + new URLSearchParams({ q, limit: 40 })); }
    catch (e) { if (!refreshOnly) box.replaceChildren(el("div", { class: "muted" }, e.message)); return; }
    if ($("dl-q").value.trim() !== q) return;
    if (!hits.length) { box.replaceChildren(el("div", { class: "muted", style: "padding:6px 10px" }, "Kein Sender gefunden.")); return; }
    box.replaceChildren(...hits.map((h) => {
      const entry = () => listEntryOf({ label: h.name, anchorKey: h.anchorKey, slotKey: h.slotKey, epgId: h.epgId, categoryKey: h.categoryKey,
        quality: h.quality, lastStreamId: h.streamId, lastSource: h.sourceId, source: [h.sourceName, h.category].filter(Boolean).join(" · ") });
      const has = () => list.entries.some((e) => sameEntry(e, { anchorKey: h.anchorKey, label: h.name }));
      const btn = el("button", { type: "button" });
      const show = () => { const x = has(); btn.textContent = x ? "✓ drin" : "+"; btn.className = "small " + (x ? "added" : "primary"); btn.disabled = x; };
      btn.addEventListener("click", () => {
        if (has()) return;
        const e = entry();
        list.entries.push(e);           // ans Ende – Reihenfolge wie hinzugefügt
        list.flash = e.id;
        show();
        renderListEntries();
        note("dl-note", "✓ „" + h.name + "“ hinzugefügt (" + list.entries.length + " Sender)");
      });
      show();
      return el("div", { class: "hit" },
        h.logo ? el("img", { src: h.logo, alt: "", loading: "lazy", referrerpolicy: "no-referrer" }) : el("span", { style: "width:34px" }),
        el("div", { class: "lbl" }, h.name, el("small", {}, [h.sourceName, h.category, h.now ? "Jetzt: " + h.now : null].filter(Boolean).join(" · "))),
        btn);
    }));
  }
  $("dl-q").addEventListener("keydown", (e) => {
    if (e.key !== "Enter") return;
    e.preventDefault();
    const first = $("dl-hits").querySelector(".hit button:not([disabled])");
    if (first) first.click();
  });

  // Einmalig aus den Favoriten eines Benutzers übernehmen (danach unabhängig)
  let impData = null;
  $("dl-imp-user").addEventListener("change", async () => {
    const uid = $("dl-imp-user").value;
    const gsel = $("dl-imp-group");
    gsel.classList.add("hidden");
    if (!uid) return;
    try { impData = normalizeFavs((await api("GET", "/api/admin/users/" + uid + "/favorites")).data); }
    catch (e) { return note("dl-note", e.message); }
    const groups = impData.groups.filter((g) => impData.favorites.some((f) => f.group === g));
    if (!groups.length) { note("dl-note", "Dieser Benutzer hat noch keine Favoriten."); return; }
    gsel.replaceChildren(el("option", { value: "" }, "Gruppe wählen …"),
      ...groups.map((g) => el("option", { value: g }, g + " (" + impData.favorites.filter((f) => f.group === g).length + ")")));
    gsel.classList.remove("hidden");
    gsel.focus();
  });
  $("dl-imp-group").addEventListener("change", () => {
    const g = $("dl-imp-group").value;
    if (!g || !impData) return;
    const custom = (impData.customOrder || []).includes(g);
    const src = impData.favorites.filter((f) => f.group === g)
      .sort((a, b) => (custom ? a.position - b.position : byLabel(a, b)));
    let added = 0, dup = 0;
    for (const f of src) {
      if (list.entries.some((e) => sameEntry(e, f))) { dup++; continue; }
      list.entries.push(listEntryOf(f));
      added++;
    }
    if (!$("dl-name").value.trim()) $("dl-name").value = g;
    const who = $("dl-imp-user").selectedOptions[0].textContent;
    note("dl-note", "✓ " + added + " Sender aus „" + who + " › " + g + "“ übernommen" + (dup ? " (" + dup + " waren schon drin)" : ""));
    $("dl-imp-user").value = "";
    $("dl-imp-group").classList.add("hidden");
    renderListEntries();
  });

  $("b-add-list").addEventListener("click", () => openList(null));
  $("dl-close").addEventListener("click", () => $("d-list").close());
  $("dl-save").addEventListener("click", async () => {
    const name = $("dl-name").value.trim();
    if (!name) { msg("dl-msg", "Bitte einen Namen eingeben."); return $("dl-name").focus(); }
    const body = {
      name, sortedAz: listAz(), entries: list.entries,
      userIds: [...$("dl-users").querySelectorAll("input:checked")].map((c) => Number(c.value)),
    };
    try {
      const r = await api(list.id ? "PUT" : "POST", "/api/admin/lists" + (list.id ? "/" + list.id : ""), body);
      list = Object.assign(r, { sel: list.sel });
      $("dl-title").textContent = "Senderliste bearbeiten";
      msg("dl-msg", r.problems && r.problems.length ? "Gespeichert, aber: " + r.problems.join("; ")
        : "Gespeichert – " + (body.userIds.length ? body.userIds.length + " Benutzer bekommen sie beim nächsten Abgleich (spätestens nach 2 Minuten)."
          : "noch keinem Benutzer zugeordnet."), !(r.problems && r.problems.length));
      renderListEntries();
      loadLists();
    } catch (e) { msg("dl-msg", e.message); }
  });

  // ------------------------------------------------------------ Zugriff auf die Verwaltung
  async function loadAccess() {
    const box = $("access");
    let a;
    try { a = await api("GET", "/api/admin/access"); } catch (e) { box.replaceChildren(empty(e.message)); return; }
    const set = async (anywhere) => {
      if (anywhere && !confirm("Verwaltung von überall erreichbar machen?\n\nSie bleibt durch Passwort + 2FA-Code geschützt. " +
          "Am besten zusätzlich den Reverse-Proxy absichern (z. B. Zugriffsliste, VPN oder Cloudflare Access).")) return;
      try { await api("PUT", "/api/admin/access", { anywhere }); msg("access-msg", "Gespeichert", true); }
      catch (e) { msg("access-msg", e.message); }
      loadAccess();
    };
    box.replaceChildren(
      el("p", {}, a.anywhere ? el("b", {}, "Von überall erreichbar") : el("b", {}, "Nur aus dem Heimnetz erreichbar"),
        el("span", { class: "muted" }, " · deine Adresse gerade: " + a.ip + (a.home ? " (Heimnetz)" : " (von außen)"))),
      el("p", { class: "muted" }, a.anywhere
        ? "Schutz: Passwort + 2FA-Code, Sperre nach Fehlversuchen, Sitzung läuft nach 2 h Leerlauf ab." +
          (a.trustedProxy ? "" : " Tipp: die IP deines Reverse-Proxys als STREAMDOCK_TRUSTED_PROXIES eintragen – dann sieht der Server die echte Adresse (für Sperren und Protokoll).")
        : "Von außen (z. B. über deinen Reverse-Proxy) ist die Verwaltung gesperrt."),
      a.fixed ? el("p", { class: "muted" }, "Fest eingestellt in /etc/streamdock-sync.env (STREAMDOCK_ADMIN_NETWORKS=*).")
        : el("div", { class: "toolbar" },
          a.anywhere ? el("button", { type: "button", onclick: () => set(false), disabled: !a.home,
            title: a.home ? "" : "Nur im Heimnetz umstellbar – sonst sperrst du dich aus" }, "Nur noch aus dem Heimnetz")
            : el("button", { type: "button", class: "primary", onclick: () => set(true) }, "Von überall erreichbar machen")),
      el("p", { class: "muted" }, "Auf der Konsole: streamdock-sync admin-access anywhere | home"),
    );
  }

  // ------------------------------------------------------------ Fernseher im Browser (/tv)
  async function loadTv() {
    try { $("tv-relay").checked = (await api("GET", "/api/admin/tv")).relayAnywhere; } catch (e) { msg("tv-msg", e.message); }
  }
  $("tv-relay").addEventListener("change", async () => {
    try {
      await api("PUT", "/api/admin/tv", { relayAnywhere: $("tv-relay").checked });
      msg("tv-msg", "Gespeichert", true);
    } catch (e) { msg("tv-msg", e.message); loadTv(); }
  });

  // ------------------------------------------------------------ Geräte eines Benutzers
  let devUser = null;
  async function openDevices(u) {
    devUser = u;
    $("dd-title").textContent = "Geräte von " + (u.displayName || u.username);
    msg("dd-msg", "");
    await renderDevices();
    $("d-devices").showModal();
  }
  async function renderDevices() {
    const box = $("dd-list");
    let list = [];
    try { list = await api("GET", "/api/admin/users/" + devUser.id + "/devices"); } catch (e) { msg("dd-msg", e.message); }
    box.replaceChildren(...(list.length ? list.map((d) => el("div", { class: "fav-item" },
      el("div", { class: "lbl" }, d.name, el("small", {}, "zuletzt " + fmtTime(d.lastSeen) + " · Einstellungen " +
        (d.settingsSync === true ? "abgeglichen" : d.settingsSync === false ? "lokal" : "offen"))),
      el("button", { type: "button", class: "small danger", onclick: async () => {
        try { await api("DELETE", "/api/admin/users/" + devUser.id + "/devices/" + d.id); await renderDevices(); reload(); }
        catch (e) { msg("dd-msg", e.message); }
      } }, "Abmelden"),
    )) : [el("div", { class: "muted" }, "Keine Geräte angemeldet.")]));
  }
  $("dd-close").addEventListener("click", () => $("d-devices").close());
  $("dd-all").addEventListener("click", async () => {
    if (!confirm("Alle Geräte abmelden?")) return;
    try { await api("POST", "/api/admin/users/" + devUser.id + "/logout-devices"); await renderDevices(); reload(); }
    catch (e) { msg("dd-msg", e.message); }
  });

  // ------------------------------------------------------------ App-Updates
  const PLATFORM = { android: "Android / Google TV", windows: "Windows", linux: "Linux (deb)", enigma2: "Enigma2" };
  // ------------------------------------------------------------ Server-Version und Selbst-Update
  async function loadServer() {
    let r;
    try { r = await api("GET", "/api/admin/server"); } catch (e) { $("srv").replaceChildren(empty(e.message)); return null; }
    const st = r.status || {};
    const stateText = r.pending ? "Aktualisierung startet …" : st.state === "running" ? st.message
      : st.message ? st.message + (st.at ? " (" + fmtTime(st.at) + ")" : "") : "noch nicht geprüft";
    // Aussetzer bei GitHub: normal und nach ein paar Minuten vorbei – rot erst, wenn er länger als eine Stunde dauert
    const off = r.pending || st.state === "running" ? null : st.offline;
    $("srv").replaceChildren(
      el("div", { class: "stat" },
        el("div", {}, el("b", {}, r.version || "–"), "Version"),
        el("div", {}, el("b", {}, st.latest || "–"), "neueste"),
        el("div", {}, el("b", {}, r.installed ? (r.auto ? "an" : "aus") : "fehlt"), "automatisch")),
      r.installed
        ? el("p", { class: st.state === "error" ? "msg err" : "muted" }, stateText)
        : el("p", { class: "msg err" }, "Selbst-Update ist noch nicht eingerichtet: einmal am Proxmox-Host „streamdock-sync-update“ ausführen – danach aktualisiert sich der Server selbst."),
      ...(off ? [el("p", { class: off.at - off.since > 3600 ? "msg err" : "muted" },
        off.message + (off.at - off.since > 3600 ? " seit " + fmtTime(off.since) : "") + " – nächster Versuch in ein paar Minuten")] : []),
    );
    // Stand auch oben im Kopf: Version, aktuell bzw. neue Version
    const head = "Version " + (r.version || "–") + (st.latest && st.latest !== r.version ? " · neu: " + st.latest + (r.auto && r.installed ? " (wird installiert)" : "")
      : st.latest ? " · aktuell" : "");
    document.querySelectorAll(".ver").forEach((x) => { x.textContent = head; });
    $("srv-auto").checked = !!r.auto;
    $("srv-auto").disabled = !r.installed;
    $("b-srv-now").disabled = !r.installed;
    return r;
  }
  $("srv-auto").addEventListener("change", async () => {
    try { await api("PUT", "/api/admin/server", { auto: $("srv-auto").checked }); msg("srv-msg", "Gespeichert.", true); loadServer(); }
    catch (e) { msg("srv-msg", e.message); }
  });
  $("b-srv-now").addEventListener("click", async () => {
    try {
      await api("POST", "/api/admin/server/update-now");
      msg("srv-msg", "Aktualisierung gestartet – der Server startet dabei kurz neu.", true);
      // Fortschritt verfolgen (während des Neustarts antwortet der Server ein paar Sekunden nicht)
      for (let i = 0; i < 40; i++) {
        await new Promise((res) => setTimeout(res, 5000));
        const r = await loadServer().catch(() => null);
        if (r && !r.pending && r.status && r.status.state !== "running") {
          const o = r.status.offline;
          msg("srv-msg", o ? o.message : r.status.message, !o && r.status.state !== "error");
          break;
        }
      }
    } catch (e) { msg("srv-msg", e.message); }
  });

  async function loadUpdates() {
    loadServer();
    let st;
    try { st = await api("GET", "/api/admin/updates"); } catch (e) { $("upd").replaceChildren(empty(e.message)); return; }
    const files = Object.entries(st.files || {});
    $("upd").replaceChildren(...[
      el("div", { class: "stat" },
        el("div", {}, el("b", {}, st.build ? "Build " + st.build : "–"), "auf dem Server"),
        el("div", {}, el("b", {}, st.tokenSet ? "ja" : "nein"), "Token (optional)"),
        el("div", {}, el("b", {}, fmtTime(st.checkedAt)), "zuletzt geprüft")),
      files.length ? el("ul", {}, files.map(([p, f]) => el("li", {}, (PLATFORM[p] || p) + ": " + f.name + " (" + Math.round(f.size / 1048576 * 10) / 10 + " MB)"))) : null,
      st.error ? el("p", { class: "msg err" }, st.error) : null,
    ].filter(Boolean));   // replaceChildren(null) würde „null“ als Text einfügen
  }
  $("b-upd-token").addEventListener("click", async () => {
    const t = $("upd-token").value.trim();
    if (!t) return msg("upd-msg", "Bitte Token eingeben.");
    try {
      await api("PUT", "/api/admin/updates/token", { token: t });
      $("upd-token").value = "";
      msg("upd-msg", "Gespeichert – die Prüfung läuft im Hintergrund.", true);
      setTimeout(loadUpdates, 4000);
    } catch (e) { msg("upd-msg", e.message); }
  });
  $("b-upd-check").addEventListener("click", async () => {
    try { await api("POST", "/api/admin/updates/check"); msg("upd-msg", "Prüfung läuft …", true); setTimeout(loadUpdates, 5000); }
    catch (e) { msg("upd-msg", e.message); }
  });

  // ------------------------------------------------------------ Fehlerberichte
  async function loadCrashes() {
    const box = $("crashes");
    try { state.crashes = await api("GET", "/api/admin/crashes"); } catch (e) { box.replaceChildren(empty(e.message)); return; }
    box.replaceChildren();
    if (!state.crashes.length) { box.append(empty("Keine Fehlerberichte.")); return; }
    box.append(el("table", {},
      el("thead", {}, el("tr", {}, el("th", {}, "Zeit"), el("th", {}, "Benutzer"), el("th", {}, "Gerät"), el("th", {}, "Fehler"), el("th", {}))),
      el("tbody", {}, state.crashes.map((c) => {
        const lines = (c.text || "").split("\n");
        const why = lines.find((l) => l.startsWith("Meldung: "));                        // Absturz im System-Code
        const part = (name) => (lines.find((l) => l.startsWith(name + ": ")) || "").slice(name.length + 2);
        const native = lines[0].startsWith("Absturz im System-Code");
        const first = (native ? [lines[0], why ? why.slice(9) : part("Signal"), part("Lief gerade")].filter(Boolean).join(" · ")
          : lines.find((l) => /Exception|Error/.test(l)) || lines[0] || "").trim().slice(0, 200);
        return el("tr", {},
          el("td", {}, fmtTime(c.createdAt)),
          el("td", {}, c.user || "–"),
          el("td", {}, el("div", {}, c.device || "–"), el("div", { class: "sub" }, c.version || "")),
          el("td", {}, el("span", { class: "sub" }, first)),
          el("td", { class: "act" },
            el("button", { class: "small", onclick: () => {
              $("dcr-title").textContent = "Fehlerbericht vom " + fmtTime(c.createdAt);
              $("dcr-text").textContent = c.text;
              $("d-crash").showModal();
            } }, "Anzeigen"),
            el("button", { class: "small danger", onclick: async () => {
              try { await api("DELETE", "/api/admin/crashes/" + c.id); } catch (e) { alert(e.message); }
              loadCrashes();
            } }, "Löschen")));
      })),
    ));
  }
  $("b-clear-crashes").addEventListener("click", async () => {
    if (!confirm("Alle Fehlerberichte löschen?")) return;
    try { await api("DELETE", "/api/admin/crashes"); } catch (e) { alert(e.message); }
    loadCrashes();
  });
  $("dcr-close").addEventListener("click", () => $("d-crash").close());
  $("dcr-copy").addEventListener("click", async () => {
    const b = $("dcr-copy");
    try { await navigator.clipboard.writeText($("dcr-text").textContent); b.textContent = "Kopiert"; } catch (e) { b.textContent = "Geht hier nicht"; }
    setTimeout(() => { b.textContent = "Kopieren"; }, 1500);
  });

  // ------------------------------------------------------------ Passwort
  $("b-pass").addEventListener("click", () => { $("f-pass").reset(); msg("dp-msg", ""); $("d-pass").showModal(); });
  $("f-pass").addEventListener("submit", async (ev) => {
    if (ev.submitter && ev.submitter.value === "cancel") return;
    ev.preventDefault();
    try {
      await api("POST", "/api/admin/password", { old: $("p-old").value, new: $("p-new").value, code: $("p-code").value.trim() });
      msg("dp-msg", "Passwort geändert.", true);
      setTimeout(() => $("d-pass").close(), 900);
    } catch (e) { msg("dp-msg", e.message); }
  });

  boot();
})();
