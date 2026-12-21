/* BipPic web viewer. Read only. Talks only to this server (/web/api/...); no other site, no storage of photos.
 * The page never sees a key: the server keeps it and checks this browser's HttpOnly cookie on every call. */
"use strict";
(() => {
  const app = document.getElementById("app");
  const viewerEl = document.getElementById("viewer");
  let S = null;                          // this browser's session (name, role, csrf...)

  // ---------- tiny helpers (DOM built with text nodes only: nothing from the server is ever parsed as HTML) ----------

  function h(tag, attrs, ...kids) {
    const el = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (v === null || v === undefined || v === false) continue;
      if (k === "class") el.className = v;
      else if (k === "text") el.textContent = v;
      else if (k.startsWith("on")) el.addEventListener(k.slice(2), v);
      else el.setAttribute(k, v === true ? "" : v);
    }
    for (const kid of kids.flat()) {
      if (kid === null || kid === undefined || kid === false) continue;
      el.append(kid instanceof Node ? kid : document.createTextNode(String(kid)));
    }
    return el;
  }

  const PATHS = {
    family: "M16 11a3 3 0 1 0-3-3 3 3 0 0 0 3 3zm-8 0a3 3 0 1 0-3-3 3 3 0 0 0 3 3zm0 2c-2.3 0-7 1.2-7 3.5V19h14v-2.5C15 14.2 10.3 13 8 13zm8 0c-.3 0-.6 0-1 .1 1.2.8 2 2 2 3.4V19h6v-2.5c0-2.3-4.7-3.5-7-3.5z",
    photos: "M21 19V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2zM8.5 13.5l2.5 3 3.5-4.5 4.5 6H5l3.5-4.5z",
    albums: "M4 6H2v14a2 2 0 0 0 2 2h14v-2H4V6zm16-4H8a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V4a2 2 0 0 0-2-2zm0 14H8V4h12v12zm-8-2.5l2-2.5 2 2.7 2.5-3.2 3 4H9l3-1z",
    back: "M20 11H7.8l5.6-5.6L12 4l-8 8 8 8 1.4-1.4L7.8 13H20v-2z",
    close: "M19 6.4L17.6 5 12 10.6 6.4 5 5 6.4 10.6 12 5 17.6 6.4 19 12 13.4 17.6 19 19 17.6 13.4 12z",
    download: "M5 20h14v-2H5v2zM19 9h-4V3H9v6H5l7 7 7-7z",
    heart: "M12 21.4l-1.5-1.3C5.4 15.4 2 12.3 2 8.5 2 5.4 4.4 3 7.5 3c1.7 0 3.4.8 4.5 2.1C13.1 3.8 14.8 3 16.5 3 19.6 3 22 5.4 22 8.5c0 3.8-3.4 6.9-8.5 11.5L12 21.4z",
    prev: "M15.4 7.4L14 6l-6 6 6 6 1.4-1.4L10.8 12z",
    next: "M8.6 16.6L10 18l6-6-6-6-1.4 1.4 4.6 4.6z",
    lock: "M18 8h-1V6A5 5 0 0 0 7 6v2H6a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V10a2 2 0 0 0-2-2zm-6 9a2 2 0 1 1 2-2 2 2 0 0 1-2 2zm3.1-9H8.9V6a3.1 3.1 0 0 1 6.2 0z",
    shield: "M12 1L3 5v6c0 5.6 3.8 10.7 9 12 5.2-1.3 9-6.4 9-12V5l-9-4zm-2 16l-4-4 1.4-1.4 2.6 2.6 6.6-6.6L18 9l-8 8z",
    home: "M10 20v-6h4v6h5v-8h3L12 3 2 12h3v8z",
    play: "M8 5v14l11-7z",
  };

  function icon(name, size = 24, fill = "currentColor") {
    const ns = "http://www.w3.org/2000/svg";
    const svg = document.createElementNS(ns, "svg");
    svg.setAttribute("viewBox", "0 0 24 24");
    svg.setAttribute("width", size);
    svg.setAttribute("height", size);
    svg.setAttribute("aria-hidden", "true");
    const p = document.createElementNS(ns, "path");
    p.setAttribute("d", PATHS[name]);
    p.setAttribute("fill", fill);
    svg.append(p);
    return svg;
  }

  async function api(path, opts = {}) {
    const o = { credentials: "same-origin", cache: "no-store", headers: { "X-BipPic-Web": "1" } };
    if (opts.method && opts.method !== "GET") {
      o.method = opts.method;
      o.headers["Content-Type"] = "application/json";
      if (S && S.csrf) o.headers["X-BipPic-CSRF"] = S.csrf;
      o.body = JSON.stringify(opts.body || {});
    }
    const r = await fetch(path, o);
    let data = null;
    try { data = await r.json(); } catch (_) { /* not JSON */ }
    if (!r.ok) {
      if (r.status === 401 && S && S.signed_in && !opts.quiet) { location.replace("/web/"); }
      const e = new Error((data && typeof data.detail === "string" && data.detail) || "Something went wrong (" + r.status + ")");
      e.status = r.status;
      throw e;
    }
    return data;
  }

  function store(k, v) {
    try { if (v === undefined) return sessionStorage.getItem(k); sessionStorage.setItem(k, v); } catch (_) { return null; }
    return null;
  }

  function when(t) {
    if (t === null || t === undefined || t === "") return null;
    if (typeof t === "string" && /^\d{4}-\d{2}-\d{2}$/.test(t)) return { d: new Date(t + "T12:00:00Z"), dateOnly: true };
    const d = new Date(t);
    return isNaN(d) ? null : { d, dateOnly: false };
  }

  function dateText(t) {
    const w = when(t);
    if (!w) return "";
    return w.d.toLocaleDateString(undefined, { day: "numeric", month: "long", year: "numeric", timeZone: w.dateOnly ? "UTC" : undefined });
  }

  function timeText(t) {
    const w = when(t);
    return !w || w.dateOnly ? "" : w.d.toLocaleTimeString(undefined, { hour: "numeric", minute: "2-digit" });
  }

  function monthText(bucket) {
    const [y, m] = bucket.slice(0, 7).split("-").map(Number);
    return new Date(Date.UTC(y, m - 1, 1)).toLocaleDateString(undefined, { month: "long", year: "numeric", timeZone: "UTC" });
  }

  function place(...parts) { return parts.filter(Boolean).join(", "); }

  function plural(n, one, many) { return n === 1 ? "1 " + one : n + " " + (many || one + "s"); }

  function img(src, alt = "") { return h("img", { src, alt, loading: "lazy", decoding: "async", draggable: "false" }); }

  function show(...nodes) { app.dataset.ready = "1"; app.replaceChildren(...nodes); window.scrollTo(0, 0); }

  function errorNote(e) { return h("div", { class: "note err", role: "alert", text: e.message || String(e) }); }

  function loading() { return h("p", { class: "empty", text: "Loading…" }); }

  // ---------- items for the viewer ----------

  const asMember = (x) => ({
    src: `/web/api/asset/${x.id}/thumb?size=preview`, thumb: `/web/api/asset/${x.id}/thumb?size=thumbnail`,
    video: x.video ? `/web/api/asset/${x.id}/video` : null, taken: x.taken, where: place(x.city, x.country),
    download: S && S.download ? `/web/api/asset/${x.id}/original` : null,
  });
  const asDigest = (x) => ({
    src: `/web/api/x/family/digest/photo/${x.id}?size=preview`, thumb: `/web/api/x/family/digest/photo/${x.id}?size=thumbnail`,
    taken: x.taken, where: x.city || "", by: x.by,
  });
  const asFriend = (album, x) => {
    const src = `/web/api/x/friends/albums/${album.id}/p/${x.n}.jpg`;
    return { src, thumb: src, taken: x.date, where: x.place || "", download: album.download ? src + "?download=1" : null,
      like: { url: `/web/api/x/friends/albums/${album.id}/p/${x.n}/like`, liked: x.liked, likes: x.likes } };
  };

  function tile(item, onOpen) {
    return h("button", { class: "t", "aria-label": dateText(item.taken) || "Photo", onclick: onOpen },
      img(item.thumb), item.video ? h("span", { class: "v" }, icon("play", 16, "#fff")) : null);
  }

  function grid(items, list) {
    return h("div", { class: "grid" }, items.map((it) => tile(it, (e) => openViewer(list || items, (list || items).indexOf(it), e.currentTarget))));
  }

  // ---------- signing in ----------

  const ERRORS = {
    expired: "That sign-in took too long, or was started in another window. Please try again.",
    cancelled: "Sign-in was cancelled. You can try again whenever you like.",
    refused: "The sign-in wasn't accepted. Try again, or ask the family admin.",
    not_family: "This account isn't in the family (or was removed). Ask the family admin.",
    server: "Your family server had a small problem. Try again in a moment.",
    passkey_off: "Passkey sign-in for the web viewer isn't set up on this server yet. Ask the family admin: it needs one more address in the sign-in settings.",
  };

  function trust() {
    return h("div", { class: "trust" },
      h("div", {}, icon("lock", 20, "#7DD3A8"), h("span", { text: "Private: the photos come from your family's own server, straight to this screen." })),
      h("div", {}, icon("shield", 20, "#7DD3A8"), h("span", { text: "No ads, no trackers, nothing loaded from other sites. Only a sign-in cookie for this browser." })),
      h("div", {}, icon("home", 20, "#8AB4FF"), h("span", { text: "On an iPhone: tap Share, then Add to Home Screen, to open it like an app." })));
  }

  function signIn(s, err) {
    const page = h("main", { class: "narrow" },
      h("img", { class: "logo", src: "/web/icon-192.png", alt: "" }),
      h("h1", { text: "BipPic" }),
      h("p", { text: "Your family's photos, kept on your family's own server." }),
      err ? h("div", { class: "note err", role: "alert", text: ERRORS[err] || ERRORS.server }) : null,
      h("a", { class: "btn", href: "/web/auth/start", text: "Sign in with your passkey" }),
      h("p", { class: "small", text: "Face ID, Touch ID or your device's screen lock. No password to remember." }));
    if (s.password) {
      const email = h("input", { type: "email", autocomplete: "username", required: true, id: "em" });
      const pw = h("input", { type: "password", autocomplete: "current-password", required: true, id: "pw" });
      const msg = h("div");
      const go = h("button", { class: "btn o", type: "submit", text: "Sign in" });
      page.append(h("div", { class: "or", text: "Home Wi-Fi server" }),
        h("p", { class: "small", text: "This server is reached on your home Wi-Fi. Passkeys need Tailscale or the server's own address, so here you can use your password. It isn't kept: this browser gets its own sign-in instead." }),
        h("form", { onsubmit: async (e) => {
          e.preventDefault(); go.disabled = true; msg.replaceChildren();
          try { await api("/web/auth/password", { method: "POST", body: { email: email.value, password: pw.value } }); location.replace("/web/"); }
          catch (x) { msg.replaceChildren(errorNote(x)); go.disabled = false; }
        } }, h("label", { for: "em", text: "Email" }), email, h("label", { for: "pw", text: "Password" }), pw, msg, go));
    }
    page.append(h("div", { class: "note" }, h("b", { text: "New here? " }),
      "Open the invite link your family sent you: it brings you to the right place."), trust());
    show(page);
  }

  // ---------- joining with an invite (an iPhone or a computer; no app needed) ----------

  async function join(code) {
    show(h("main", { class: "narrow" }, loading()));
    let waiting = null;
    try { waiting = await api("/web/api/joining", { quiet: true }); } catch (_) { waiting = null; }
    if (waiting && waiting.status !== "refused") return joinWaiting(code, waiting);
    let about;
    try { about = await api(`/web/api/join/${encodeURIComponent(code)}`); }
    catch (e) {
      return show(h("main", { class: "narrow" }, h("h1", { text: "This invite has ended" }), errorNote(e),
        h("p", { text: "Already joined? Sign in instead." }), h("a", { class: "btn", href: "/web/", text: "Go to sign in" })));
    }
    const page = h("main", { class: "narrow" }, h("img", { class: "logo", src: "/web/icon-192.png", alt: "" }),
      h("h1", { text: "Hi " + about.name }));
    if (about.kind === "kid_qr") {
      page.append(h("p", { text: "This code signs a kid's phone in, in the BipPic app. Ask a parent to help you." }));
      return show(page);
    }
    const msg = h("div");
    if (about.kind === "friend") {
      const go = h("button", { class: "btn", text: "Join in this browser" });
      go.onclick = async () => {
        go.disabled = true; msg.replaceChildren();
        try {
          const r = await api(`/web/api/join/${encodeURIComponent(code)}/friend`, { method: "POST" });
          if (r.status === "signed_in") location.replace("/web/"); else join(code);
        } catch (e) { msg.replaceChildren(errorNote(e)); go.disabled = false; }
      };
      page.append(h("p", { text: `${about.from} invites you, as a friend, to see the photos they share with you. No email, no password.` }),
        msg, go, h("p", { class: "small", text: "You'll see only what is shared with you, and they can stop sharing at any time." }), trust());
      return show(page);
    }
    const name = h("input", { id: "nm", value: about.name, maxlength: "40", autocomplete: "name", required: true });
    const email = h("input", { id: "em", type: "email", maxlength: "120", autocomplete: "email", required: true });
    const go = h("button", { class: "btn", type: "submit", text: "Ask to join" });
    page.append(h("p", { text: `${about.from} invites you to the family photos, kept on the family's own server.` }),
      h("form", { onsubmit: async (e) => {
        e.preventDefault(); go.disabled = true; msg.replaceChildren();
        try { await api(`/web/api/join/${encodeURIComponent(code)}`, { method: "POST", body: { name: name.value, email: email.value } }); join(code); }
        catch (x) { msg.replaceChildren(errorNote(x)); go.disabled = false; }
      } }, h("label", { for: "nm", text: "Your name" }), name, h("label", { for: "em", text: "Your email (to sign in; never shared)" }), email, msg, go),
      trust());
    show(page);
  }

  function joinWaiting(code, w) {
    const page = h("main", { class: "narrow" }, h("img", { class: "logo", src: "/web/icon-192.png", alt: "" }));
    const msg = h("div");
    const again = h("button", { class: "btn o", text: "Check again", onclick: () => join(code) });
    if (w.status === "pending") {
      page.append(h("h1", { text: "Almost there" }),
        h("p", { text: "Waiting for the family admin to say yes. You can close this page and come back with the same link." }), again);
      return show(page);
    }
    if (w.status === "signed_in") { location.replace("/web/"); return; }
    if (w.status !== "approved") {
      page.append(h("h1", { text: "Not this time" }), h("p", { text: "This request wasn't approved. Ask for a new invite if you think it's a mistake." }));
      return show(page);
    }
    if (w.password) {
      const pw = h("input", { id: "pw", type: "password", minlength: "10", autocomplete: "new-password", required: true });
      const go = h("button", { class: "btn", type: "submit", text: "Save and sign in" });
      page.append(h("h1", { text: "You're in" }),
        h("p", { text: "This family server is reached on the home Wi-Fi, so you sign in with a password (at least 10 characters)." }),
        h("form", { onsubmit: async (e) => {
          e.preventDefault(); go.disabled = true; msg.replaceChildren();
          try { await api("/web/api/joining/password", { method: "POST", body: { password: pw.value } }); location.replace("/web/"); }
          catch (x) { msg.replaceChildren(errorNote(x)); go.disabled = false; }
        } }, h("label", { for: "pw", text: "Choose your password" }), pw, msg, go));
      return show(page);
    }
    const signInBtn = h("button", { class: "btn", text: "Sign in with my passkey", hidden: true, onclick: async () => {
      try { await api("/web/api/joining/done", { method: "POST" }); } catch (_) { /* already done */ }
      location.assign("/web/auth/start");
    } });
    const create = w.setup_url ? h("a", { class: "btn", href: w.setup_url, target: "_blank", rel: "noopener noreferrer",
      text: "Create my passkey", onclick: () => { signInBtn.hidden = false; } }) : null;
    page.append(h("h1", { text: "You're in" }),
      h("p", { text: "Now create your passkey: your iPhone asks for Face ID or Touch ID. Nothing to remember, nothing to type next time." }),
      create, h("p", { class: "small", text: "Passkey made? Come back to this page and sign in." }), signInBtn,
      h("button", { class: "btn o", text: "I already have a passkey", onclick: () => { signInBtn.hidden = false; } }), msg);
    show(page);
  }

  // ---------- the signed-in app ----------

  function header(title, sub, onBack) {
    return h("header", { class: "top" },
      onBack ? h("button", { class: "back", "aria-label": "Back", onclick: onBack }, icon("back", 22)) : null,
      h("h1", {}, title, sub ? h("span", { class: "sub", text: sub }) : null),
      h("button", { class: "me", "aria-label": "You and this browser", onclick: sheet, text: (S.name || "?").slice(0, 1).toUpperCase() }));
  }

  async function sheet() {
    const role = { admin: "Family admin", adult: "Adult", kid: "Kid", friend: "Friend" }[S.role] || "";
    const list = h("div", {}, loading());
    const bg = h("div", { class: "sheet-bg", onclick: (e) => { if (e.target === bg) bg.remove(); } });
    const msg = h("div");
    bg.append(h("div", { class: "sheet", role: "dialog", "aria-label": "This browser" },
      h("h2", { text: S.name }), h("p", { class: "small", text: role + (S.from ? " · invited by " + S.from : "") }),
      list, msg,
      h("button", { class: "btn o", text: "Sign out of this browser", onclick: async () => {
        try { await api("/web/api/sign-out", { method: "POST" }); } catch (_) { /* gone already */ }
        location.replace("/web/");
      } }),
      h("button", { class: "btn d", text: "Sign out of all browsers", onclick: async () => {
        if (!confirm("Sign out of the web viewer in every browser? Phones with the BipPic app stay signed in.")) return;
        try { await api("/web/api/sign-out-all", { method: "POST" }); location.replace("/web/"); }
        catch (e) { msg.replaceChildren(errorNote(e)); }
      } }),
      h("p", { class: "small", text: "Read only: nothing can be changed or deleted from here. Signing out never touches your photos." })));
    document.body.append(bg);
    try {
      const rows = await api("/web/api/sessions");
      list.replaceChildren(h("p", { class: "small", text: plural(rows.length, "browser") + " signed in" }),
        ...rows.map((r) => h("div", { class: "line" }, h("b", { text: r.label + (r.this ? " (this one)" : "") }),
          h("span", { text: "since " + dateText(r.since * 1000) }))));
    } catch (e) { list.replaceChildren(errorNote(e)); }
  }

  function tabs(current, onPick) {
    const t = [["family", "Family"], ["photos", "Photos"], ["albums", "Albums"]];
    return h("nav", { class: "tabs" }, t.map(([k, label]) =>
      h("button", { class: k === current ? "on" : "", "aria-current": k === current ? "page" : null, onclick: () => onPick(k) }, icon(k, 22), label)));
  }

  function member(tab) {
    tab = tab || store("tab") || "family";
    store("tab", tab);
    const body = h("main", { class: "page" });
    const titles = { family: ["Family", S.role === "kid" ? "Your family's photos" : "This week, and memories"],
      photos: ["Photos", "Your photos on the family server"], albums: ["Albums", "Yours and the ones shared with you"] };
    show(header(...titles[tab]), body, tabs(tab, member));
    ({ family: familyTab, photos: photosTab, albums: albumsTab })[tab](body);
  }

  async function familyTab(body) {
    const top = h("div", {}, loading());
    const mem = h("div");
    const shared = h("div");
    body.append(top, mem, shared);
    const tz = -new Date().getTimezoneOffset();
    api(`/web/api/x/family/digest?tz=${tz}`).then((d) => top.replaceChildren(digestCard(d))).catch((e) => top.replaceChildren(errorNote(e)));
    const today = new Date();
    const day = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, "0")}-${String(today.getDate()).padStart(2, "0")}`;
    api(`/web/api/memories?day=${day}`).then((list) => {
      if (!list.length) return;
      mem.append(h("h2", { text: "On this day" }));
      for (const m of list) {
        const items = m.items.map(asMember);
        mem.append(h("p", { class: "small", text: m.title }),
          h("div", { class: "strip" }, items.map((it, i) => h("button", { class: "t", "aria-label": dateText(it.taken) || "Photo", onclick: (e) => openViewer(items, i, e.currentTarget) }, img(it.thumb)))));
      }
    }).catch(() => {});
    api("/web/api/albums").then((list) => {
      const s = list.filter((a) => a.shared).slice(0, 6);
      if (!s.length) return;
      shared.append(h("h2", { text: "Shared albums" }), albumGrid(s),
        h("button", { class: "more", text: "All albums", onclick: () => member("albums") }));
    }).catch(() => {});
  }

  function digestCard(d) {
    const kid = d.audience === "kid";
    const title = d.empty ? (d.message || "A quiet week") : kid ? "This week's highlights"
      : `${plural(d.photos || 0, "new photo")} from ${d.people === 1 ? "1 of you" : (d.people || 0) + " of you"}`;
    const pics = d.highlights.slice(0, 4).map(asDigest);
    return h("div", { class: "card digest", role: "button", tabindex: "0", onclick: () => digestPage(d),
      onkeydown: (e) => { if (e.key === "Enter") digestPage(d); } },
      h("div", { class: "k", text: "THIS WEEK IN OUR FAMILY" }), h("h2", { text: title }),
      d.empty ? null : h("p", { class: "small", text: "Tap to look through the week" }),
      pics.length ? h("div", { class: "row" }, pics.map((p) => h("img", { src: p.thumb, alt: "", loading: "lazy" }))) : null);
  }

  function digestPage(d) {
    const kid = d.audience === "kid";
    const body = h("main", { class: "page" });
    show(header("This week", dateText(d.from) + " – " + dateText(d.to), () => member("family")), body);
    if (!kid && !d.empty) {
      body.append(h("div", { class: "stats" },
        h("span", { text: plural(d.photos, "photo") }), d.videos ? h("span", { text: plural(d.videos, "video") }) : null,
        ...(d.by || []).map((b) => h("span", { text: `${b.name} ${b.count}` })),
        d.hearts && d.hearts.total ? h("span", { text: plural(d.hearts.total, "heart") + " from photo frames" }) : null));
    }
    const joined = (d.joined && d.joined.members) || [];
    if (joined.length) body.append(h("p", { text: "Welcome to the family, " + joined.join(", ") + "!" }));
    const high = d.highlights.map(asDigest);
    if (high.length) body.append(h("h2", { text: "The best of the week" }), grid(high));
    else body.append(h("p", { class: "empty", text: d.message || "A quiet week." }));
    const mem = d.memories.map(asDigest);
    if (mem.length) body.append(h("h2", { text: "On this day" }), grid(mem));
  }

  async function photosTab(body) {
    body.append(loading());
    let months;
    try { months = await api("/web/api/timeline"); } catch (e) { return body.replaceChildren(errorNote(e)); }
    body.replaceChildren();
    if (!months.length) {
      return body.append(h("div", { class: "empty" }, h("p", { text: "No photos of your own here yet." }),
        h("p", { class: "small", text: "Photos shared with you are in Albums and on the Family tab." })));
    }
    const all = [];
    let next = 0;
    const sentinel = h("div", { style: null });
    body.append(sentinel);
    let busy = false;
    async function more() {
      if (busy || next >= months.length) return;
      busy = true;
      const m = months[next++];
      try {
        const items = (await api(`/web/api/timeline/${encodeURIComponent(m.bucket)}`)).map(asMember);
        all.push(...items);
        sentinel.before(h("div", { class: "month", text: monthText(m.bucket) }), grid(items, all));
      } catch (e) { sentinel.before(errorNote(e)); }
      busy = false;
      if (sentinel.getBoundingClientRect().top < innerHeight * 2) more();
    }
    if ("IntersectionObserver" in window) {
      new IntersectionObserver((es) => { if (es.some((e) => e.isIntersecting)) more(); }, { rootMargin: "1200px" }).observe(sentinel);
    }
    more();
  }

  function albumGrid(list) {
    return h("div", { class: "albums" }, list.map((a) => h("button", { class: "album", onclick: () => albumPage(a) },
      h("div", { class: "c" }, a.cover ? img(`/web/api/asset/${a.cover}/thumb?size=thumbnail`) : null),
      h("b", { text: a.name }), h("span", { text: plural(a.count, "item") + (a.shared && !a.mine && a.by ? " · from " + a.by : "") }))));
  }

  async function albumsTab(body) {
    body.append(loading());
    try {
      const list = await api("/web/api/albums");
      body.replaceChildren(list.length ? albumGrid(list) : h("p", { class: "empty", text: "No albums yet." }));
    } catch (e) { body.replaceChildren(errorNote(e)); }
  }

  async function albumPage(a) {
    const body = h("main", { class: "page" }, loading());
    show(header(a.name, a.shared ? "Shared album" : "Album", () => member("albums")), body);
    try {
      const d = await api(`/web/api/albums/${a.id}`);
      const items = d.items.map(asMember);
      body.replaceChildren(items.length ? grid(items) : h("p", { class: "empty", text: "Nothing in this album yet." }));
    } catch (e) { body.replaceChildren(errorNote(e)); }
  }

  // ---------- a friend: "Shared with you" ----------

  async function friend() {
    const body = h("main", { class: "page" }, loading());
    show(header("Shared with you", S.from ? "From " + S.from + " and the family" : null), body);
    try {
      const list = await api("/web/api/x/friends/albums");
      if (!list.length) return body.replaceChildren(h("div", { class: "empty" }, h("p", { text: "Nothing is shared with you right now." }),
        h("p", { class: "small", text: "When someone shares photos with you, they show up here." })));
      body.replaceChildren(h("div", { class: "albums" }, list.map((a) => h("button", { class: "album", onclick: () => friendAlbum(a.id) },
        h("div", { class: "c" }, a.cover !== null ? img(`/web/api/x/friends/albums/${a.id}/p/${a.cover}.jpg`) : null),
        h("b", { text: a.title || "Photos" }), h("span", { text: plural(a.count, "photo") + " · from " + a.from })))));
    } catch (e) { body.replaceChildren(errorNote(e)); }
  }

  async function friendAlbum(id) {
    const body = h("main", { class: "page" }, loading());
    show(header("Shared with you", null, friend), body);
    try {
      const a = await api(`/web/api/x/friends/albums/${id}`);
      const items = a.items.map((x) => asFriend(a, x));
      body.replaceChildren(h("h2", { text: a.title || "Photos" }),
        h("p", { class: "small", text: "From " + a.from + (a.download ? " · downloads allowed" : " · view only") }), grid(items));
      if (a.comments && a.comments.length) {
        body.append(h("div", { class: "comments" }, h("h2", { text: "Comments" }),
          a.comments.map((c) => h("div", {}, h("b", { text: c.by }), c.text))));
      }
    } catch (e) { body.replaceChildren(errorNote(e)); }
  }

  // ---------- the viewer: swipe, pinch zoom, double tap, date and place ----------

  function openViewer(items, start, trigger = document.activeElement) {
    if (!items.length) return;
    let i = Math.max(0, Math.min(start, items.length - 1));
    let media = null, base = null, scale = 1, tx = 0, ty = 0;
    const ptrs = new Map();
    let gesture = null, lastTap = 0, tapTimer = 0;
    const prevFocus = trigger;
    const prevOverflow = document.body.style.overflow;
    const wasInert = app.inert;
    viewerEl.hidden = false;
    viewerEl.classList.remove("bare");
    app.inert = true;
    document.body.style.overflow = "hidden";

    function apply(animate) {
      if (!media) return;
      media.style.transition = animate ? "transform .2s" : "none";
      media.style.transform = `translate(${tx}px, ${ty}px) scale(${scale})`;
    }
    function reset(animate) { scale = 1; tx = 0; ty = 0; apply(animate); }

    function render() {
      const it = items[i];
      viewerEl.classList.remove("bare");
      scale = 1; tx = 0; ty = 0; base = null;
      media = it.video
        ? h("video", { src: it.video, poster: it.src, controls: true, playsinline: true, preload: "metadata" })
        : h("img", { src: it.src, alt: [dateText(it.taken), it.where].filter(Boolean).join(", "), draggable: "false" });
      const stage = h("div", { class: "stage" }, media);
      const sub = [it.where, timeText(it.taken), it.by ? "by " + it.by : null].filter(Boolean).join(" · ");
      const top = h("div", { class: "bar t" },
        h("button", { class: "ib", "aria-label": "Close", onclick: close }, icon("close", 22)),
        h("div", { class: "cap" }, h("b", { text: dateText(it.taken) || "Photo" }), sub ? h("span", { text: sub }) : null),
        h("span", { class: "count", text: `${i + 1} / ${items.length}` }));
      const bottom = h("div", { class: "bar b" },
        h("button", { class: "act", "aria-label": "Previous", disabled: i === 0, onclick: () => go(-1) }, icon("prev", 26), "Previous"),
        it.like ? likeButton(it) : null,
        it.download ? h("a", { class: "act", href: it.download, download: "", "aria-label": "Download the original" }, icon("download", 26), "Download") : null,
        h("button", { class: "act", "aria-label": "Next", disabled: i === items.length - 1, onclick: () => go(1) }, icon("next", 26), "Next"));
      viewerEl.replaceChildren(stage, top, bottom);
      for (const j of [i - 1, i + 1]) if (items[j] && !items[j].video) { const p = new Image(); p.src = items[j].src; }
      top.querySelector("button").focus({ preventScroll: true });
    }

    function likeButton(it) {
      const b = h("button", { class: "act" + (it.like.liked ? " on" : ""), "aria-pressed": String(!!it.like.liked) }, icon("heart", 26),
        it.like.likes ? String(it.like.likes) : "Like");
      b.onclick = async () => {
        try {
          const r = await api(it.like.url, { method: "POST" });
          it.like.liked = r.liked; it.like.likes = r.likes; b.replaceWith(likeButton(it));
        } catch (_) { /* stays as it was */ }
      };
      return b;
    }

    function go(d) {
      const j = i + d;
      if (j < 0 || j >= items.length) { reset(true); return; }
      i = j; render();
    }

    function close() {
      clearTimeout(tapTimer);
      viewerEl.hidden = true;
      viewerEl.replaceChildren();
      document.body.style.overflow = prevOverflow;
      app.inert = wasInert;
      document.removeEventListener("keydown", keys);
      if (prevFocus && prevFocus.isConnected && prevFocus.focus) prevFocus.focus({ preventScroll: true });
    }

    function keys(e) {
      if (e.key === "Escape") { e.preventDefault(); close(); return; }
      if (e.key === "Tab") {
        viewerEl.classList.remove("bare");
        const controls = [...viewerEl.querySelectorAll("button:not(:disabled), a[href], video[controls]")];
        if (!controls.length) return;
        const first = controls[0], last = controls[controls.length - 1];
        const active = document.activeElement;
        if (!viewerEl.contains(active) || (e.shiftKey && active === first) || (!e.shiftKey && active === last)) {
          e.preventDefault();
          (e.shiftKey ? last : first).focus();
        }
        return;
      }
      // Let native video controls handle seeking/volume instead of changing photos underneath them.
      if (e.target && e.target.closest && e.target.closest("video")) return;
      if (e.key === "ArrowLeft") { e.preventDefault(); go(-1); }
      else if (e.key === "ArrowRight") { e.preventDefault(); go(1); }
    }

    function zoomAt(px, py, to) {
      if (!base) { const r = media.getBoundingClientRect(); base = { left: r.left - tx, top: r.top - ty }; }
      const u = (px - base.left - tx) / scale, v = (py - base.top - ty) / scale;
      scale = to; tx = px - base.left - scale * u; ty = py - base.top - scale * v;
      if (scale <= 1.01) { scale = 1; tx = 0; ty = 0; }
    }

    viewerEl.onpointerdown = (e) => {
      if (!media || e.target.closest(".bar") || e.target.tagName === "VIDEO") return;
      viewerEl.setPointerCapture(e.pointerId);
      ptrs.set(e.pointerId, { x: e.clientX, y: e.clientY });
      if (ptrs.size === 1) gesture = { kind: "one", x: e.clientX, y: e.clientY, tx, ty, t: Date.now(), moved: false };
      if (ptrs.size === 2) {
        const [a, b] = [...ptrs.values()];
        if (!base) { const r = media.getBoundingClientRect(); base = { left: r.left - tx, top: r.top - ty }; }
        gesture = { kind: "pinch", d: Math.hypot(a.x - b.x, a.y - b.y) || 1, scale, mx: (a.x + b.x) / 2, my: (a.y + b.y) / 2, tx, ty };
      }
    };
    viewerEl.onpointermove = (e) => {
      if (!ptrs.has(e.pointerId) || !gesture) return;
      ptrs.set(e.pointerId, { x: e.clientX, y: e.clientY });
      if (gesture.kind === "pinch" && ptrs.size >= 2) {
        const [a, b] = [...ptrs.values()];
        const d = Math.hypot(a.x - b.x, a.y - b.y);
        const to = Math.min(5, Math.max(1, gesture.scale * d / gesture.d));
        const mx = (a.x + b.x) / 2, my = (a.y + b.y) / 2;
        const u = (gesture.mx - base.left - gesture.tx) / gesture.scale, v = (gesture.my - base.top - gesture.ty) / gesture.scale;
        scale = to; tx = mx - base.left - scale * u; ty = my - base.top - scale * v;
        apply(false);
      } else if (gesture.kind === "one") {
        const dx = e.clientX - gesture.x, dy = e.clientY - gesture.y;
        if (Math.abs(dx) > 6 || Math.abs(dy) > 6) gesture.moved = true;
        if (scale > 1) { tx = gesture.tx + dx; ty = gesture.ty + dy; apply(false); }
        else { media.style.transition = "none"; media.style.transform = `translate(${dx}px, ${Math.max(0, dy)}px)`; }
      }
    };
    viewerEl.onpointerup = viewerEl.onpointercancel = (e) => {
      if (!ptrs.has(e.pointerId)) return;
      ptrs.delete(e.pointerId);
      const g = gesture;
      if (!g) return;
      if (g.kind === "pinch") {
        if (ptrs.size === 0) { gesture = null; if (scale <= 1.01) reset(true); }
        else { const [p] = [...ptrs.values()]; gesture = { kind: "one", x: p.x, y: p.y, tx, ty, t: Date.now(), moved: true }; }
        return;
      }
      gesture = null;
      const dx = e.clientX - g.x, dy = e.clientY - g.y;
      if (scale === 1 && g.moved) {
        if (Math.abs(dx) > 60 && Math.abs(dx) > Math.abs(dy)) return go(dx < 0 ? 1 : -1);
        if (dy > 110 && dy > Math.abs(dx)) return close();
        return reset(true);
      }
      if (!g.moved && Date.now() - g.t < 300) {
        if (Date.now() - lastTap < 300) {                      // double tap: zoom in there, or back out
          clearTimeout(tapTimer); lastTap = 0;
          if (!items[i].video) { zoomAt(e.clientX, e.clientY, scale > 1 ? 1 : 2.5); apply(true); }
        } else {
          lastTap = Date.now();
          tapTimer = setTimeout(() => viewerEl.classList.toggle("bare"), 280);
        }
      }
    };
    document.addEventListener("keydown", keys);
    render();
  }

  // ---------- start ----------

  async function start() {
    const path = location.pathname;
    const err = (location.hash.match(/error=([a-z_]+)/) || [])[1];
    if (err) history.replaceState(null, "", location.pathname);
    const joinCode = (path.match(/^\/web\/join\/([A-Za-z0-9_-]{1,64})$/) || [])[1];
    try { S = await api("/web/api/session", { quiet: true }); }
    catch (e) { return show(h("main", { class: "narrow" }, h("h1", { text: "BipPic" }), errorNote(e),
      h("button", { class: "btn o", text: "Try again", onclick: () => location.reload() }))); }
    if (joinCode && !S.signed_in) return join(joinCode);
    if (joinCode) history.replaceState(null, "", "/web/");
    if (!S.signed_in) return signIn(S, err);
    // Keep the session fresh (a new cookie every few hours; the server decides).
    setInterval(() => api("/web/api/session", { quiet: true }).then((s) => { if (s.signed_in) S = s; else location.replace("/web/"); }).catch(() => {}), 30 * 60 * 1000);
    if (S.kind === "friend") friend(); else member();
  }

  start();
})();
