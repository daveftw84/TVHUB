// TV Hub for Windows: Steam (Big Picture style), libretro cores for the house, VPN, and watch parties with invites.
// Loaded after app.js; adds its pages to PAGES and gamepad navigation to the whole app.
"use strict";

// ------------------------------------------------------------------------------- gamepad / arrow navigation
// D-pad or left stick moves focus to the nearest control in that direction, A clicks, B goes back, Y opens search,
// Start toggles full screen. Arrow keys do the same on a keyboard while Big Picture is on.
const Pad = {
  last: {}, repeat: 0,
  items() { return [...document.querySelectorAll("button, a[data-p], input, select, textarea, [tabindex='0']")].filter((e) => e.offsetParent && !e.disabled && !e.closest("[hidden]")); },
  move(dx, dy) {
    const items = this.items(); if (!items.length) return;
    const cur = document.activeElement && items.includes(document.activeElement) ? document.activeElement : null;
    if (!cur) { (items.find((e) => view.contains(e)) || items[0]).focus(); return; }
    const a = cur.getBoundingClientRect(); const ax = a.left + a.width / 2, ay = a.top + a.height / 2;
    let best = null, bd = Infinity;
    for (const el of items) {
      if (el === cur) continue;
      const b = el.getBoundingClientRect(); const bx = b.left + b.width / 2, by = b.top + b.height / 2;
      const ddx = bx - ax, ddy = by - ay;
      if (dx && Math.sign(ddx) !== dx || dy && Math.sign(ddy) !== dy) continue;
      const main = dx ? Math.abs(ddx) : Math.abs(ddy), side = dx ? Math.abs(ddy) : Math.abs(ddx);
      if (main < 4) continue;
      const d = main + side * 2.5; if (d < bd) { bd = d; best = el; }
    }
    if (best) { best.focus(); best.scrollIntoView({ block: "nearest", inline: "nearest", behavior: "smooth" }); }
  },
  back() {
    if (!$("#player").hidden) return stopPlayer();
    const close = document.querySelector(".bp-detail .close, .modal .close"); if (close) return close.click();
    if (document.fullscreenElement) return document.exitFullscreen();
  },
  poll() {
    const gp = [...(navigator.getGamepads ? navigator.getGamepads() : [])].find(Boolean);
    if (gp) {
      const b = (i) => !!(gp.buttons[i] && gp.buttons[i].pressed);
      const ax = gp.axes[0] || 0, ay = gp.axes[1] || 0;
      const dir = b(12) || ay < -0.6 ? "u" : b(13) || ay > 0.6 ? "d" : b(14) || ax < -0.6 ? "l" : b(15) || ax > 0.6 ? "r" : null;
      const now = performance.now();
      if (dir && (dir !== this.last.dir || now > this.repeat)) {
        this.repeat = now + (dir === this.last.dir ? 110 : 380);
        ({ u: () => this.move(0, -1), d: () => this.move(0, 1), l: () => this.move(-1, 0), r: () => this.move(1, 0) })[dir]();
      }
      this.last.dir = dir;
      const edge = (i, fn) => { const p = b(i); if (p && !this.last[i]) fn(); this.last[i] = p; };
      edge(0, () => document.activeElement && document.activeElement.click());
      edge(1, () => this.back());
      edge(3, () => { const s = document.querySelector("#bpSearch"); if (s) s.focus(); });
      edge(9, () => toggleFull());
      edge(4, () => bpTab(-1)); edge(5, () => bpTab(1));
    }
    requestAnimationFrame(() => this.poll());
  },
};
window.addEventListener("gamepadconnected", () => { toast("Controller connected — D-pad to move, A to select, B to go back"); if (!document.activeElement || document.activeElement === document.body) Pad.move(0, 1); });
requestAnimationFrame(() => Pad.poll());
document.addEventListener("keydown", (e) => {
  if (!document.body.classList.contains("bp")) return;
  if (["INPUT", "TEXTAREA", "SELECT"].includes((document.activeElement || {}).tagName) && !["ArrowUp", "ArrowDown"].includes(e.key)) return;
  const m = { ArrowUp: [0, -1], ArrowDown: [0, 1], ArrowLeft: [-1, 0], ArrowRight: [1, 0] }[e.key];
  if (m) { e.preventDefault(); Pad.move(...m); } else if (e.key === "Backspace" && document.activeElement.tagName !== "INPUT") Pad.back();
});
function toggleFull() { document.fullscreenElement ? document.exitFullscreen() : document.documentElement.requestFullscreen().catch(() => {}); }

// ------------------------------------------------------------------------------------------- Steam
const BP = { tab: "library", data: {}, filter: "" };
const TABS = [["library", "Library"], ["downloads", "Downloads"], ["store", "Store"], ["friends", "Friends"]];
function bpTab(d) { if (current !== "steam") return; const i = TABS.findIndex(([k]) => k === BP.tab); BP.tab = TABS[(i + d + TABS.length) % TABS.length][0]; steamRender(); }
const steamAct = async (action, appid) => { try { await post("/steam/act", { action, appid }); toast({ run: "Starting…", install: "Steam is installing it — see Downloads", uninstall: "Steam will ask to confirm", store: "Opened in Steam" }[action] || "Opened in Steam"); } catch (e) { toast(e.message); } };
const tile = (g, sub) => `<div class="bp-tile" tabindex="0" data-app="${g.appid}" title="${esc(g.name)}"><img loading="lazy" src="${esc(g.cover || g.image || "")}" onerror="this.onerror=null;this.src='https://cdn.cloudflare.steamstatic.com/steam/apps/${g.appid}/header.jpg';this.className='wide'"><span>${esc(g.name)}</span>${sub ? `<small>${sub}</small>` : ""}</div>`;

async function steam() {
  document.body.classList.add("bp");
  view.innerHTML = `<div class="bp-top"><div class="row"><h1>Steam</h1><span id="bpUser" class="meta"></span></div>
    <div class="bp-tabs">${TABS.map(([k, t]) => `<button class="bp-tab" data-tab="${k}">${t}</button>`).join("")}</div>
    <div class="row"><input id="bpSearch" placeholder="Search (Y)"><button class="btn" id="bpBig" title="Open Steam's own Big Picture">Steam Big Picture</button><button class="btn" id="bpFull">⛶ Full screen</button></div></div>
    <div id="bpBody"></div><div id="bpDetail"></div>`;
  view.querySelectorAll("[data-tab]").forEach((b) => (b.onclick = () => { BP.tab = b.dataset.tab; steamRender(); }));
  $("#bpBig").onclick = () => steamAct("bigpicture"); $("#bpFull").onclick = toggleFull;
  $("#bpSearch").oninput = () => { BP.filter = $("#bpSearch").value.trim(); clearTimeout(BP.st); BP.st = setTimeout(steamRender, 300); };
  api("/steam/user").then((u) => ($("#bpUser").textContent = u && !u.none ? "Signed in as " + (u.name || u.account) : "Steam isn't signed in on this PC")).catch(() => {});
  await steamRender();
  timer = setInterval(() => { if (BP.tab === "downloads") steamRender(true); }, 3000);
}

async function steamRender(quiet) {
  view.querySelectorAll("[data-tab]").forEach((b) => b.classList.toggle("on", b.dataset.tab === BP.tab));
  const body = $("#bpBody"); if (!body) return;
  if (!quiet) body.innerHTML = `<p class="meta">Loading…</p>`;
  const f = BP.filter.toLowerCase();
  try {
    if (BP.tab === "library") {
      const inst = await api("/steam/installed");
      let owned = [], ownedErr = "";
      try { owned = await api("/steam/owned"); } catch (e) { ownedErr = e.message; }
      const have = new Set(inst.map((g) => g.appid));
      const match = (g) => !f || g.name.toLowerCase().includes(f);
      const recent = inst.filter((g) => g.installed && g.lastPlayed).slice(0, 8);
      body.innerHTML = `${!f && recent.length ? `<h2>Recent</h2><div class="bp-row">${recent.map((g) => tile(g, "Played " + ago(g.lastPlayed))).join("")}</div>` : ""}
        <h2>Installed (${inst.filter((g) => g.installed).length})</h2><div class="bp-grid">${inst.filter((g) => g.installed && match(g)).map((g) => tile(g)).join("") || `<p class="meta">Nothing installed${f ? " matches" : ""}.</p>`}</div>
        <h2>Not installed</h2>${ownedErr ? `<p class="meta">${esc(ownedErr)}</p>` : `<div class="bp-grid">${owned.filter((g) => !have.has(g.appid) && match(g)).map((g) => tile(g, g.playtime ? Math.round(g.playtime / 60) + " h played" : "")).join("")}</div>`}`;
      BP.data.games = [...inst, ...owned];
    } else if (BP.tab === "downloads") {
      const list = (await api("/steam/installed")).filter((g) => g.downloading || g.updating || !g.installed);
      body.innerHTML = `<div class="row"><button class="btn" id="bpDl">Open Steam downloads</button></div>
        ${list.length ? `<div class="bp-list">${list.map((g) => `<div class="bp-dl" tabindex="0" data-app="${g.appid}"><img src="${esc(g.header)}"><div style="flex:1"><b>${esc(g.name)}</b>
          <div class="meta">${g.downloading ? `${Math.round(g.progress * 100)}% · ${size(g.size)}` : g.updating ? "Update queued" : "Paused or not finished"}</div><div class="bar"><i style="width:${Math.round(g.progress * 100)}%"></i></div></div></div>`).join("")}</div>`
          : `<p class="meta">No downloads. Install a game from your library or the store.</p>`}`;
      $("#bpDl").onclick = () => steamAct("downloads");
    } else if (BP.tab === "store") {
      if (f) { const r = await api("/steam/search?q=" + encodeURIComponent(BP.filter)); body.innerHTML = `<h2>Results</h2><div class="bp-grid">${r.map((g) => tile({ ...g, cover: `https://cdn.cloudflare.steamstatic.com/steam/apps/${g.appid}/library_600x900.jpg` }, g.price ? (g.price / 100).toFixed(2) + " " + g.currency : "Free")).join("")}</div>`; }
      else {
        const s = await api("/steam/featured");
        const price = (g) => (g.discount ? `-${g.discount}% · ` : "") + (g.price ? (g.price / 100).toFixed(2) + " " + g.currency : "Free");
        const row = (t, l) => l.length ? `<h2>${t}</h2><div class="bp-row">${l.map((g) => tile({ ...g, cover: `https://cdn.cloudflare.steamstatic.com/steam/apps/${g.appid}/library_600x900.jpg` }, price(g))).join("")}</div>` : "";
        body.innerHTML = row("Specials", s.specials) + row("Top sellers", s.topSellers) + row("New releases", s.newReleases) + row("Coming soon", s.comingSoon);
      }
    } else if (BP.tab === "friends") {
      const fr = await api("/steam/friends");
      const st = ["Offline", "Online", "Busy", "Away", "Snooze", "Looking to trade", "Looking to play"];
      body.innerHTML = `<div class="row"><button class="btn" id="bpFr">Open Steam friends & chat</button></div><div class="bp-friends">${fr.filter((x) => !f || x.name.toLowerCase().includes(f)).map((x) => `<div class="bp-friend ${x.game ? "ingame" : x.state ? "on" : ""}" tabindex="0" data-chat="${x.steamid}">
        <img src="${esc(x.avatar)}"><div><b>${esc(x.name)}</b><div class="meta">${x.game ? "Playing " + esc(x.game) : st[x.state] || "Offline"}</div></div></div>`).join("")}</div>`;
      $("#bpFr").onclick = () => steamAct("friends");
    }
  } catch (e) { body.innerHTML = `<p class="meta">${esc(e.message)}</p>${BP.tab !== "store" ? steamKeyForm() : ""}`; bindKey(); }
  body.querySelectorAll("[data-app]").forEach((t) => { t.onclick = () => steamDetail(+t.dataset.app); t.onkeydown = (e) => { if (e.key === "Enter") t.click(); }; });
  body.querySelectorAll("[data-chat]").forEach((t) => { t.onclick = () => steamAct("chat", t.dataset.chat); t.onkeydown = (e) => { if (e.key === "Enter") t.click(); }; });
  if (!quiet && BP.tab === "library" && !BP.data.keyShown && !cfg.steamKey) { BP.data.keyShown = true; body.insertAdjacentHTML("beforeend", steamKeyForm()); bindKey(); }
}
const steamKeyForm = () => `<div class="card" style="max-width:620px;margin-top:18px"><h3>Owned games and friends</h3><p class="meta">Steam only shares these with a Steam Web API key. Get one free at steamcommunity.com/dev/apikey (any domain name works), and make your game details visible to friends in Steam's privacy settings.</p>
  ${field("steamKey", "Steam Web API key", "password")}${field("steamCountry", "Store country (US, GB, DE…)", "text", "US")}<button class="btn primary" id="bpKey">Save</button></div>`;
function bindKey() { const b = $("#bpKey"); if (b) b.onclick = async () => { await saveFields(b.closest(".card")); steamRender(); }; }

async function steamDetail(appid) {
  const g = (BP.data.games || []).find((x) => x.appid === appid) || {};
  const d = await api("/steam/app/" + appid).catch(() => ({ name: g.name, about: "" }));
  const inst = !!g.installed;
  $("#bpDetail").innerHTML = `<div class="bp-detail"><div class="bp-hero" style="background-image:url('https://cdn.cloudflare.steamstatic.com/steam/apps/${appid}/library_hero.jpg'),url('${esc(d.header || "")}')"></div>
    <div class="bp-info"><h1>${esc(d.name || g.name)}</h1><p>${d.about || ""}</p>
    <p class="meta">${[d.genres && d.genres.join(", "), d.release, d.price, d.metacritic && "Metacritic " + d.metacritic, d.controller && "Controller: " + d.controller].filter(Boolean).map(esc).join(" · ")}</p>
    <div class="row">${inst ? `<button class="btn primary big" data-a="run">▶ Play</button>` : `<button class="btn primary big" data-a="install">⬇ Install</button>`}
      <button class="btn big" data-a="store">Store page</button>${inst ? `<button class="btn big" data-a="validate">Verify files</button><button class="btn big danger" data-a="uninstall">Uninstall</button>` : ""}
      <button class="btn big" data-party="${appid}">👥 Invite friends</button><button class="btn big close">✕ Back (B)</button></div>
    <div class="bp-shots">${(d.screenshots || []).map((s) => `<img src="${esc(s)}" loading="lazy">`).join("")}</div></div></div>`;
  const box = $("#bpDetail");
  box.querySelectorAll("[data-a]").forEach((b) => (b.onclick = () => steamAct(b.dataset.a, appid)));
  box.querySelector(".close").onclick = () => (box.innerHTML = "");
  box.querySelector("[data-party]").onclick = () => inviteDialog({ title: "Play " + (d.name || g.name), text: `Play ${d.name || g.name} with me on Steam!`, link: `https://store.steampowered.com/app/${appid}`,
    note: "In the game, use Steam's own invite (Shift+Tab › Friends) once they've installed it. Or stream it to their TV with Apollo + Moonlight." });
  (box.querySelector("[data-a]") || {}).focus && box.querySelector("[data-a]").focus();
}

// ------------------------------------------------------------------------------------------- cores
async function coresPage() {
  const c = await api("/cores");
  const j = c.job;
  view.innerHTML = `<h1>Cores</h1><p class="meta">Every libretro core, served to every device at home. RetroArch, TV Hub and other libretro apps can download cores from this PC instead of the internet, and you can add your own builds.</p>
    <div class="grid" style="margin-top:14px">
    <div class="card"><h3>Core server for your network</h3><p>Buildbot cores URL:</p><p class="code" style="font-size:16px;letter-spacing:0">${esc(c.url)}</p>
      <p class="meta">RetroArch: Settings › Network › Updater › “Buildbot Cores URL” = <b>${esc(c.url)}/&lt;platform&gt;/&lt;arch&gt;/</b> e.g. ${esc(c.url)}/android/arm64-v8a/ or ${esc(c.url)}/windows/x86_64/. TV Hub on your TVs uses it automatically once paired (Games › cores).
      Open to home-network and Tailscale addresses only. Official cores are fetched once from buildbot.libretro.com and cached here.</p></div>
    <div class="card"><h3>All cores on this PC</h3><p class="meta">${c.retroarch ? "RetroArch found: " + esc(c.retroarch) : "RetroArch isn't installed; cores go to TV Hub's folder."}</p>
      <div class="row">${c.retroarch ? "" : `<button class="btn" id="raInst">Install RetroArch</button>`}<button class="btn primary" id="allCores">${j.running ? "Downloading…" : "Download all Windows cores"}</button></div>
      ${j.total ? `<div class="bar" style="margin-top:10px"><i style="width:${Math.round(j.done / j.total * 100)}%"></i></div><p class="meta">${j.done} / ${j.total}${j.current ? " · " + esc(j.current) : ""}${j.failed.length ? " · failed: " + j.failed.length : ""}${!j.running && j.dest ? " · in " + esc(j.dest) : ""}</p>` : ""}</div>
    <div class="card"><h3>Add a custom core</h3><p class="meta">Your own or a newer build. It replaces the official one with the same file name for every device on that platform.</p>
      <label class="f">Platform<select id="cOs">${Object.entries(c.platforms).map(([os, a]) => a.map((x) => `<option value="${os}|${x}">${os} · ${x}</option>`).join("")).join("")}</select></label>
      <button class="btn primary" id="cAdd">Choose core file (.dll, .so or .zip)…</button></div></div>
    <h2>Custom cores</h2>${c.custom.length ? `<table><tr><th>Platform</th><th>File</th><th></th></tr>${c.custom.map((x) => `<tr><td>${esc(x.os)} · ${esc(x.arch)}</td><td>${esc(x.name)}</td><td><button class="btn small danger" data-rm="${esc(x.os)}|${esc(x.arch)}|${esc(x.name)}">Remove</button></td></tr>`).join("")}</table>` : `<p class="meta">None yet.</p>`}`;
  $("#allCores").onclick = async () => { await post("/cores/all", { arch: "x86_64" }); toast("Downloading every core…"); coresPage(); };
  if ($("#raInst")) $("#raInst").onclick = async () => { await post("/servers/retroarch/install"); toast("Installing RetroArch…"); };
  $("#cAdd").onclick = async () => {
    const p = window.desktop ? await desktop.pickFile() : prompt("Path to the core file"); if (!p) return;
    const [os, arch] = $("#cOs").value.split("|");
    try { await post("/cores/custom", { os, arch, path: p }); toast("Added"); coresPage(); } catch (e) { toast(e.message); }
  };
  view.querySelectorAll("[data-rm]").forEach((b) => (b.onclick = async () => { const [os, arch, name] = b.dataset.rm.split("|"); await api(`/cores/custom?os=${encodeURIComponent(os)}&arch=${encodeURIComponent(arch)}&name=${encodeURIComponent(name)}`, { method: "DELETE" }); coresPage(); }));
  if (j.running) timer = setInterval(() => current === "cores" && coresPage(), 2500);
}

// --------------------------------------------------------------------------------------------- VPN
async function vpnPage() {
  const [v, st] = await Promise.all([api("/vpn"), api("/servers")]);
  view.innerHTML = `<h1>VPN & remote access</h1><p class="meta">Use your PC hub, Plex, RomM and game streaming away from home, or change where you appear to be. A mesh VPN (Tailscale or ZeroTier) is the easy, safe way in: no ports to open.</p>
    <h2>This PC's VPN addresses</h2>${v.adapters.length ? `<table><tr><th>Adapter</th><th>Address</th><th>TVs pair with</th></tr>${v.adapters.map((a, i) => `<tr><td>${esc(a.adapter)}</td><td>${esc(a.ip)}</td><td>${esc(v.pairUrls[i])}</td></tr>`).join("")}</table>` : `<p class="meta">No VPN connected right now.</p>`}
    <h2>Install a VPN</h2><div class="grid">${v.apps.map((a) => `<div class="card"><h3>${esc(a.name)}</h3><p class="meta">${esc(a.note)}${a.status ? " · " + esc(a.status) : ""}</p><button class="btn small" data-inst="${a.key}">Install</button></div>`).join("")}</div>
    <div class="card" style="margin-top:14px;max-width:820px"><h3>Away from home</h3><ol class="meta"><li>Install Tailscale here and sign in.</li><li>Install Tailscale on the TV, phone or Fire TV (TV Hub › Settings › VPN lists it) with the same account.</li>
    <li>In TV Hub › Settings › PC hub, type this PC's 100.x address and pair. Cores, RomM and Moonlight work the same way over the VPN.</li></ol></div>`;
  view.querySelectorAll("[data-inst]").forEach((b) => (b.onclick = async () => { await post(`/servers/${b.dataset.inst}/install`); toast("Installing…"); setTimeout(() => current === "vpn" && vpnPage(), 5000); }));
}

// ------------------------------------------------------------------------------------- invites
const MESSENGERS = [
  ["WhatsApp", (t) => "https://wa.me/?text=" + encodeURIComponent(t)],
  ["Telegram", (t, l) => `https://t.me/share/url?url=${encodeURIComponent(l)}&text=${encodeURIComponent(t.replace(l, "").trim())}`],
  ["X", (t) => "https://x.com/intent/post?text=" + encodeURIComponent(t)],
  ["LINE", (t) => "https://line.me/R/msg/text/?" + encodeURIComponent(t)],
  ["Viber", (t) => "viber://forward?text=" + encodeURIComponent(t)],
  ["Email", (t) => "mailto:?subject=" + encodeURIComponent("TV Hub invite") + "&body=" + encodeURIComponent(t)],
  ["SMS (phone link)", (t) => "sms:?body=" + encodeURIComponent(t)],
];
function inviteDialog({ title, text, link, code, note }) {
  const full = `${text}\n${link}`;
  const m = document.createElement("div"); m.className = "modal";
  m.innerHTML = `<div class="card"><div class="row between"><h2 style="margin:0">${esc(title)}</h2><button class="btn close">✕</button></div>
    ${code ? `<p>Code: <span class="code">${esc(code)}</span></p>` : ""}<div class="row" style="align-items:flex-start"><img class="qr" src="/api/qr?text=${encodeURIComponent(link)}&admin=${ADMIN}" alt="QR code">
    <div style="flex:1"><p class="meta">Scan with a phone, or send it:</p><div class="row">${MESSENGERS.map(([n], i) => `<button class="btn" data-m="${i}">${n}</button>`).join("")}
      <button class="btn" data-copy="discord">Discord (copy)</button><button class="btn" data-copy="1">Copy link</button></div>
      <p class="meta" style="margin-top:8px">Discord, Messenger, Signal, Teams, Slack and others have no “send to” link on PC: press Copy and paste it into the chat. From the TV or phone, TV Hub's invite button opens those apps directly.</p>
      ${note ? `<p class="meta">${esc(note)}</p>` : ""}<p class="meta" style="word-break:break-all">${esc(link)}</p></div></div></div>`;
  document.body.appendChild(m);
  const open = (u) => window.desktop ? desktop.openExternal(u) : window.open(u);
  m.querySelector(".close").onclick = () => m.remove();
  m.onclick = (e) => { if (e.target === m) m.remove(); };
  m.querySelectorAll("[data-m]").forEach((b) => (b.onclick = () => open(MESSENGERS[+b.dataset.m][1](full, link))));
  m.querySelectorAll("[data-copy]").forEach((b) => (b.onclick = async () => { await navigator.clipboard.writeText(full); toast(b.dataset.copy === "discord" ? "Copied — paste it in Discord" : "Copied"); }));
  m.querySelector("[data-m]").focus();
}

// --------------------------------------------------------------------------------------- watch party
// Up to 3 people. Everyone plays the same thing from their own source (their Plex access, their channel list, the
// same link); TV Hub keeps play, pause and position in step and carries chat and reactions.
const P = { ws: null, code: null, members: [], media: null, chat: [], server: "", me: null };
const partyServer = () => (cfg.partyServer || cfg.lobbyUrl || `http://${cfg.lanIp}:8790`).replace(/\/$/, "");
function partyConnect(code) {
  if (P.ws) P.ws.close();
  P.server = partyServer();
  const ws = new WebSocket(P.server.replace(/^http/, "ws") + `/party?name=${encodeURIComponent(cfg.hubName || "PC")}` + (code ? "&code=" + encodeURIComponent(code) : ""));
  P.ws = ws;
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.type === "party") { Object.assign(P, { code: m.code, me: m.you, members: m.members, media: m.media }); if (m.media) partyOpen(m.media, m.state); }
    else if (m.type === "members") { P.members = m.members; if (m.joined) partyChat("", m.joined + " joined"); }
    else if (m.type === "media") { P.media = m.media; partyChat("", `${m.from} put on ${m.media.title || "something"}`); partyOpen(m.media, { pos: 0, playing: true }); }
    else if (m.type === "state") partySeek(m);
    else if (m.type === "chat") partyChat(m.from, m.text);
    else if (m.type === "react") partyChat(m.from, m.emoji);
    if (current === "party") partyRender();
  };
  ws.onclose = (e) => { if (P.ws === ws) { P.ws = null; P.code = null; P.members = []; toast(e.reason || "The party ended"); if (current === "party") partyRender(); } };
  ws.onerror = () => toast("Can't reach the party server " + P.server + " (Servers › run game lobbies, or set a public one in Settings).");
}
function partyChat(from, text) { P.chat.push({ from, text, at: Date.now() }); P.chat = P.chat.slice(-60); }
function partyOpen(md, state) {
  if (md.type === "url" && md.url) { play(md.url, md.title); partySeek(state || {}); }
  else toast(`Party: ${md.title || "something"} (${md.type}) — open it on your TV Hub, it syncs there automatically.`);
}
let partyHold = 0;
function partySeek(s) {
  const v = $("#video"); if ($("#player").hidden || !s) return;
  partyHold = Date.now() + 1500;
  const pos = (+s.pos || 0) + (s.playing ? Math.max(0, (Date.now() - (s.at || Date.now())) / 1000) : 0);
  if (Math.abs(v.currentTime - pos) > 2.5 && isFinite(v.duration)) v.currentTime = pos;
  s.playing ? v.play().catch(() => {}) : v.pause();
}
const partySend = (o) => P.ws && P.ws.readyState === 1 && P.ws.send(JSON.stringify(o));
["play", "pause", "seeked"].forEach((ev) => $("#video").addEventListener(ev, () => { if (P.code && Date.now() > partyHold) partySend({ type: "state", pos: $("#video").currentTime, playing: !$("#video").paused }); }));

async function partyPage() { partyRender(); }
function partyRender() {
  const on = !!P.code;
  view.innerHTML = `<h1>Watch party</h1><p class="meta">Watch together with up to 3 people. Everyone plays it from their own TV Hub (or this PC) and TV Hub keeps it in step, with chat and reactions. Each person needs access to what's playing (shared Plex, the same channel list, or a link).</p>
    ${on ? `<div class="grid" style="margin-top:14px"><div class="card"><h3>Party <span class="code" style="font-size:22px">${esc(P.code)}</span></h3>
        <p>${P.members.map((m) => esc(m.name) + (m.host ? " ★" : "")).join(" · ")} <span class="meta">(${P.members.length}/3)</span></p>
        <p class="meta">${P.media ? "Watching: " + esc(P.media.title || P.media.url || "") : "Nothing on yet."}</p>
        <div class="row"><button class="btn primary" id="pInv">📨 Invite (WhatsApp, Telegram, Discord…)</button><button class="btn danger" id="pLeave">Leave</button></div>
        <h3 style="margin-top:14px">Put something on</h3><div class="row"><input id="pUrl" placeholder="Video or stream link (http… .m3u8, .mp4)" style="flex:1"><input id="pTitle" placeholder="Title"><button class="btn" id="pShare">Share</button></div>
        <p class="meta">Or pick something on a TV in this party; this PC follows along.</p></div>
      <div class="card"><h3>Chat</h3><div class="chat" id="pChat" style="max-height:300px;overflow:auto">${P.chat.map((c) => `<div class="msg ${c.from === (cfg.hubName || "PC") ? "me" : ""}">${c.from ? `<b>${esc(c.from)}</b> ` : ""}${esc(c.text)}</div>`).join("")}</div>
        <div class="row" style="margin-top:8px"><input id="pMsg" placeholder="Say something" style="flex:1"><button class="btn" id="pSend">Send</button></div>
        <div class="row" style="margin-top:6px">${["😂", "😮", "❤️", "👏", "🔥", "😱"].map((e) => `<button class="btn small" data-e="${e}">${e}</button>`).join("")}</div></div></div>`
    : `<div class="grid" style="margin-top:14px"><div class="card"><h3>Start a party</h3><p class="meta">Then invite friends from any messenger or with the QR code.</p><button class="btn primary" id="pStart">Start</button></div>
        <div class="card"><h3>Join one</h3><div class="row"><input id="pCode" placeholder="Code" maxlength="8" style="text-transform:uppercase"><button class="btn" id="pJoin">Join</button></div></div>
        <div class="card"><h3>Invite to my game servers</h3><p class="meta">Send a friend a sign-up link for your RomM, or the address of your PC games (Moonlight) for people on your Tailscale.</p>
          <div class="row"><button class="btn" id="rInv">🎮 Invite to my RomM</button></div></div></div>
      <p class="meta" style="margin-top:12px">Party server: ${esc(partyServer())} — friends outside your house need a public one (your Linux server's lobby, or this PC through a VPN/port 8790). Change it in Settings.</p>`}`;
  const v = (s) => view.querySelector(s);
  if (on) {
    v("#pInv").onclick = () => inviteDialog({ title: "Invite to the watch party", code: P.code, text: `Watch ${P.media && P.media.title || "with me"} together on TV Hub (party ${P.code}, up to 3 people).`,
      link: `${P.server}/i?k=party&code=${encodeURIComponent(P.code)}&server=${encodeURIComponent(P.server)}&t=${encodeURIComponent(P.media && P.media.title || "")}&from=${encodeURIComponent(cfg.hubName || "PC")}` });
    v("#pLeave").onclick = () => { P.ws && P.ws.close(1000, "left"); P.code = null; partyRender(); };
    v("#pShare").onclick = () => { const url = v("#pUrl").value.trim(); if (!url) return; const md = { type: "url", url, title: v("#pTitle").value.trim() || url.split("/").pop() }; P.media = md; partySend({ type: "media", media: md }); play(url, md.title); partyRender(); };
    const sendMsg = () => { const t = v("#pMsg").value.trim(); if (t) partySend({ type: "chat", text: t }); v("#pMsg").value = ""; };
    v("#pSend").onclick = sendMsg; v("#pMsg").onkeydown = (e) => e.key === "Enter" && sendMsg();
    view.querySelectorAll("[data-e]").forEach((b) => (b.onclick = () => partySend({ type: "react", emoji: b.dataset.e })));
    const c = v("#pChat"); c.scrollTop = c.scrollHeight;
  } else {
    v("#pStart").onclick = () => partyConnect(null);
    v("#pJoin").onclick = () => partyConnect(v("#pCode").value.trim().toUpperCase());
    v("#rInv").onclick = rommInvite;
  }
}
async function rommInvite() {
  try {
    const r = await post("/romm-invite");
    inviteDialog({ title: "Invite to my RomM", text: "Here's a sign-up link for my game library (RomM). It works for 7 days.", link: r.url,
      note: "Friends outside your house need to reach RomM: share it over Tailscale/ZeroTier, or put it behind your own domain." });
  } catch (e) { toast(e.message); }
}

// ------------------------------------------------------------------------------------- register
Object.assign(PAGES, { steam: ["🎮", "Steam", steam], party: ["👥", "Watch party", partyPage], cores: ["🕹", "Cores", coresPage], vpn: ["🛡", "VPN", vpnPage] });
const _go = go;
go = async function (p) { document.body.classList.toggle("bp", p === "steam"); return _go(p); };
