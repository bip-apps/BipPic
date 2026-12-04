/* BipPic web viewer: the safety net, loaded before app.js. If the page's script fails (an error, or still on the
 * splash after 12 seconds), say so on screen with a Reload button instead of leaving only the icon, and tell this
 * server what went wrong (the error text and where; no photos, no names, no cookies). */
"use strict";
(() => {
  let reported = 0;
  function report(what) {
    if (reported++ >= 3) return;
    try {
      fetch("/web/api/client-error", {
        method: "POST", credentials: "same-origin", keepalive: true,
        headers: { "Content-Type": "application/json", "X-BipPic-Web": "1" },
        body: JSON.stringify({ what: String(what).slice(0, 500), page: location.pathname }),
      }).catch(() => {});
    } catch (_) { /* nothing more to do */ }
  }

  function stuck(title, detail) {
    const app = document.getElementById("app");
    if (!app || app.dataset.ready === "1") return;
    const main = document.createElement("main");
    main.className = "narrow";
    const h = document.createElement("h1");
    h.textContent = "BipPic";
    const p = document.createElement("p");
    p.textContent = title;
    const small = document.createElement("p");
    small.className = "small";
    small.textContent = detail;
    const b = document.createElement("button");
    b.className = "btn";
    b.textContent = "Reload";
    b.addEventListener("click", () => location.reload());
    main.append(h, p, small, b);
    app.replaceChildren(main);
  }

  window.addEventListener("error", (e) => {
    const where = e.filename ? ` (${e.filename.split("/").pop()}:${e.lineno}:${e.colno})` : "";
    report(`error: ${e.message}${where}`);
    stuck("Something went wrong on this page.", `${e.message}${where}. The family's server was told.`);
  });
  window.addEventListener("unhandledrejection", (e) => {
    const r = e.reason;
    report(`promise: ${(r && (r.stack || r.message)) || r}`);
  });
  // Still only the splash after 12 seconds: the script didn't start, or an answer never came.
  setTimeout(() => {
    const app = document.getElementById("app");
    if (app && app.dataset.ready !== "1" && app.querySelector(".splash")) {
      report("stuck on the splash after 12 s");
      stuck("BipPic is taking too long to open.", "Check the connection, then reload. The family's server was told.");
    }
  }, 12000);
})();
