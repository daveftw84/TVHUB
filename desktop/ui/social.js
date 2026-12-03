// TV Hub for Windows: friends (codes, QR, links, people nearby and from online games, what friends are doing),
// the web app for your Wi-Fi, and running the hub as a Windows service. Loaded after games.js.
"use strict";

// ------------------------------------------------------------------------------------------- friends
// The same friends as TV Hub on TVs and phones, through the lobby server (Settings › watch party / invite server).
const F = { ws: null, me: null, friends: [], requests: [], status: "", activity: null, retry: 0 };
const ACT = (a) => !a ? "" : a.kind === "watching" ? "Watching " + (a.title || "something") : a.kind === "playing" ? "Playing " + (a.title || "a game") + (a.console ? " · " + a.console : "")
  : a.kind === "party" ? "In a watch party" + (a.title ? ": " + a.title : "") : a.text || "";
async function friendsConnect() {
  if (F.ws && F.ws.readyState <= 1) return;
  let id; try { id = await api("/friends-id"); } catch (_) { return; }
  const ws = new WebSocket(partyServer().replace(/^http/, "ws") + `/me?id=${id.id}&key=${encodeURIComponent(id.key)}&name=${encodeURIComponent(cfg.hubName || id.name)}&app=windows`);
  F.ws = ws;
  ws.onopen = () => { F.status = ""; F.retry = 0; friendsActivity(true); };
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.type === "me") { F.me = m; F.friends = m.friends; F.requests = m.requests; if (cfg.friendCode !== m.code) post("/config", { friendCode: m.code }).then(loadCfg).catch(() => {}); }
    else if (m.type === "presence") { const f = F.friends.find((x) => x.id === m.id); if (f) { const was = f.online; Object.assign(f, { online: m.online, activity: m.activity, app: m.app }); if (m.online && !was) toast(f.name + " is online"); } }
    else if (m.type === "request") { if (!F.requests.some((r) => r.id === m.from.id)) F.requests.push(m.from); toast(`${m.from.name} wants to be friends — see Friends`); }
    else if (m.type === "friend") { F.friends = F.friends.filter((x) => x.id !== m.friend.id).concat(m.friend); F.requests = F.requests.filter((r) => r.id !== m.friend.id); toast("You and " + m.friend.name + " are friends"); }
    else if (m.type === "removed") F.friends = F.friends.filter((x) => x.id !== m.id);
    else if (m.type === "sent") toast("Friend request sent to " + m.to.name);
    else if (m.type === "invited") toast("Invite sent to " + m.to);
    else if (m.type === "error") toast(m.text);
    else if (m.type === "link") { F.link && F.link(m); F.link = null; }
    else if (m.type === "invite") friendInvited(m.from, m.what);
    if (current === "friends") friendsRender();
  };
  ws.onclose = (e) => { if (F.ws !== ws) return; F.ws = null; F.status = e.reason || "Can't reach the friends server (" + partyServer() + ")"; if (current === "friends") friendsRender(); setTimeout(friendsConnect, Math.min(60000, 5000 * ++F.retry)); };
}
const fsend = (o) => F.ws && F.ws.readyState === 1 && F.ws.send(JSON.stringify(o));
async function friendsActivity(force) {
  let a = null;
  if (P.code) a = { kind: "party", title: P.media && P.media.title || "", party: P.code, server: P.server };
  else if (!$("#player").hidden) a = { kind: "watching", title: $("#ptitle").textContent };
  else { try { const r = await api("/steam/running"); if (!r.none) a = { kind: "playing", title: r.name, console: "PC (Steam)", appid: r.appid }; } catch (_) {} }
  const k = JSON.stringify(a);
  if (force || k !== F.lastAct) { F.lastAct = k; fsend({ type: "status", activity: a }); }
}
setInterval(() => friendsActivity(false), 20000);
function friendInvited(from, w) {
  const what = w.kind === "party" ? "a watch party" + (w.title ? ": " + w.title : "") : w.kind === "game" ? "play " + (w.title || "a game") : w.kind === "romm" ? "their RomM" : "something";
  const m = document.createElement("div"); m.className = "modal";
  m.innerHTML = `<div class="card"><h2>${esc(from.name)} invited you to ${esc(what)}</h2><div class="row"><button class="btn primary" id="iYes">Join</button><button class="btn close">Not now</button></div></div>`;
  document.body.appendChild(m);
  m.querySelector(".close").onclick = () => m.remove();
  m.querySelector("#iYes").onclick = () => { m.remove(); joinWhat(w); };
  m.querySelector("#iYes").focus();
}
function joinWhat(w) {
  const open = (u) => window.desktop ? desktop.openExternal(u) : window.open(u);
  if (w.kind === "party" && w.code) { if (w.server) cfg.partyServer = w.server; partyConnect(w.code); go("party"); }
  else if (w.kind === "game" && w.room) open(`${w.server || partyServer()}/play?room=${encodeURIComponent(w.room)}&name=${encodeURIComponent(cfg.hubName || "PC")}&fid=${(F.me || {}).id || ""}`);
  else if (w.url) open(w.url);
}

async function friendsPage() { friendsConnect(); friendsRender(); friendsExtras(); }
function friendsRender() {
  const me = F.me;
  const fr = [...F.friends].sort((a, b) => (b.online - a.online) || a.name.localeCompare(b.name));
  const html = `<h1>Friends</h1><p class="meta">The same friends list as TV Hub on your TVs and phones. Friends see what you're watching or playing, and you can invite them to watch parties and games.</p>
    ${F.status ? `<p class="meta" style="color:var(--bad)">${esc(F.status)}</p>` : ""}
    <div class="grid" style="margin-top:14px">
      <div class="card"><h3>Your friend code</h3><p class="code">${esc(me ? me.code : "…")}</p>
        <div class="row"><button class="btn primary" id="fInv">📨 Invite (QR, WhatsApp, Telegram, Discord…)</button></div>
        <p class="meta">An invite link adds you straight away when they open it. A typed code sends a request.</p></div>
      <div class="card"><h3>Add a friend</h3><div class="row"><input id="fCode" placeholder="Friend code, e.g. K7QX-2MPD" style="flex:1;text-transform:uppercase"><button class="btn" id="fAdd">Add</button></div>
        <h3 style="margin-top:14px">Requests</h3>${F.requests.length ? F.requests.map((r) => `<div class="row between"><span>${esc(r.name)} <span class="meta">${esc(r.code)}</span></span><span><button class="btn small primary" data-acc="${r.id}">Accept</button><button class="btn small" data-dec="${r.id}">No</button></span></div>`).join("") : `<p class="meta">None.</p>`}</div>
    </div>
    <h2>Your friends (${fr.length})</h2>${fr.length ? `<div class="bp-friends">${fr.map((f) => `<div class="bp-friend ${f.activity ? "ingame" : f.online ? "on" : ""}">
      <div style="font-size:30px">${f.app === "windows" ? "🖥" : f.app === "phone" ? "📱" : "📺"}</div><div style="flex:1"><b>${esc(f.name)}</b><div class="meta">${f.online ? esc(ACT(f.activity) || "Online") : "Offline" + (f.seen ? " · " + ago(f.seen) : "")}</div>
      <div class="row" style="margin-top:4px">${f.online && P.code ? `<button class="btn small" data-invp="${f.id}">Invite to party</button>` : ""}
        ${f.activity && (f.activity.party || f.activity.room) ? `<button class="btn small primary" data-join="${f.id}">Join</button>` : ""}<button class="btn small danger" data-rm="${f.id}">Remove</button></div></div></div>`).join("")}</div>`
      : `<p class="meta">No friends yet. Send your invite or type their code.</p>`}
    <h2>Nearby on your network</h2><div id="fNear" class="meta">Looking…</div>
    <h2>People in online games</h2><div id="fRooms" class="meta">Looking…</div>`;
  const near = $("#fNear") && $("#fNear").innerHTML, rooms = $("#fRooms") && $("#fRooms").innerHTML;
  view.innerHTML = html;
  if (near && near !== "Looking…") $("#fNear").innerHTML = near;
  if (rooms && rooms !== "Looking…") $("#fRooms").innerHTML = rooms;
  bindFriendButtons(view);
  $("#fInv").onclick = () => {
    if (!F.ws) return toast(F.status || "Not connected");
    F.link = (l) => inviteDialog({ title: "Be friends on TV Hub", code: l.code, text: `Add me on TV Hub! My friend code is ${l.code}.`,
      link: `${partyServer()}/i?k=friend&code=${encodeURIComponent(l.code)}&tok=${l.tok}&from=${encodeURIComponent(cfg.hubName || "PC")}`, note: "Works for 14 days. On a TV they can type the code in Friends › Add." });
    fsend({ type: "link" });
  };
  const add = () => { const c = $("#fCode").value.trim(); if (c) fsend({ type: "add", code: c }); $("#fCode").value = ""; };
  $("#fAdd").onclick = add; $("#fCode").onkeydown = (e) => e.key === "Enter" && add();
  view.querySelectorAll("[data-acc]").forEach((b) => (b.onclick = () => fsend({ type: "accept", id: b.dataset.acc })));
  view.querySelectorAll("[data-dec]").forEach((b) => (b.onclick = () => { fsend({ type: "decline", id: b.dataset.dec }); F.requests = F.requests.filter((r) => r.id !== b.dataset.dec); friendsRender(); }));
  view.querySelectorAll("[data-rm]").forEach((b) => (b.onclick = () => confirm("Remove this friend?") && fsend({ type: "remove", id: b.dataset.rm })));
  view.querySelectorAll("[data-invp]").forEach((b) => (b.onclick = () => fsend({ type: "invite", id: b.dataset.invp, what: { kind: "party", code: P.code, server: P.server, title: P.media && P.media.title || "" } })));
  view.querySelectorAll("[data-join]").forEach((b) => (b.onclick = () => { const f = F.friends.find((x) => x.id === b.dataset.join); const a = f.activity;
    joinWhat(a.party ? { kind: "party", code: a.party, server: a.server } : { kind: "game", room: a.room, server: a.server }); }));
}
function bindFriendButtons(root) {
  root.querySelectorAll("[data-addf]").forEach((b) => (b.onclick = () => { fsend(b.dataset.addf.includes("-") || b.dataset.addf.length < 12 ? { type: "add", code: b.dataset.addf } : { type: "add", id: b.dataset.addf }); b.disabled = true; b.textContent = "Sent"; }));
}
async function friendsExtras() {
  const mine = new Set(F.friends.map((f) => f.id).concat((F.me || {}).id));
  const addBtn = (fid, code) => fid && !mine.has(fid) ? `<button class="btn small" data-addf="${esc(fid || code)}">+ Add friend</button>` : fid && mine.has(fid) ? `<span class="pill">Friend</span>` : "";
  api("/nearby").then((list) => {
    if (current !== "friends") return;
    $("#fNear").innerHTML = list.length ? list.map((n) => `<div class="row between card" style="margin:6px 0;max-width:640px"><span>📺 <b>${esc(n.name)}</b> <span class="meta">${esc(n.base)}${n.playing ? " · playing " + esc(n.playing) : ""}</span></span>${addBtn(n.fid, n.code) || `<span class="meta">Update TV Hub there to add</span>`}</div>`).join("")
      : "No other TV Hubs answered on this network.";
    bindFriendButtons($("#fNear"));
  }).catch((e) => ($("#fNear").textContent = e.message));
  fetch(partyServer() + "/rooms").then((r) => r.json()).then((rooms) => {
    if (current !== "friends") return;
    const people = rooms.flatMap((r) => [{ name: r.host, fid: r.hostFid, game: r.game, host: true }, ...(r.people || []).map((p) => ({ ...p, game: r.game }))]);
    $("#fRooms").innerHTML = people.length ? people.map((p) => `<div class="row between card" style="margin:6px 0;max-width:640px"><span>🎮 <b>${esc(p.name)}</b> <span class="meta">${p.host ? "hosting" : "playing"} ${esc(p.game)}</span></span>${addBtn(p.fid) || `<span class="meta">Browser player</span>`}</div>`).join("")
      : "No one is playing online right now.";
    bindFriendButtons($("#fRooms"));
  }).catch(() => ($("#fRooms").textContent = "Can't reach the lobby server."));
}

// ------------------------------------------------------------------------------------------ web app
async function webAppPage() {
  const url = `http://${cfg.lanIp}:${cfg.port}/app`;
  view.innerHTML = `<h1>Web app</h1><p class="meta">TV Hub in any browser on your Wi-Fi — phones, iPads, laptops, smart-TV browsers. It uses this PC's accounts and data, so guests don't sign in to anything: your Plex (the Plex token stays on this PC), your playlists for live TV, and requests.</p>
    <div class="grid" style="margin-top:14px"><div class="card"><h3>Share it</h3>${cfg.webAppOn ? `<p class="code" style="font-size:18px;letter-spacing:0">${esc(url)}</p><img class="qr" src="/api/qr?text=${encodeURIComponent(url)}&admin=${ADMIN}">
      <div class="row" style="margin-top:8px"><button class="btn" id="wOpen">Open it here</button><button class="btn" id="wInv">📨 Send to someone at home</button></div>` : `<p class="meta">Turn it on first.</p>`}</div>
    <div class="card"><h3>Settings</h3>${check("webAppOn", "Web app on (home network only)")}<br>${check("webAppRequests", "Guests can request movies and shows", true)}
      ${field("webPin", "PIN (optional; asked once per browser)", "password")}<button class="btn primary" id="wSave">Save</button>
      <p class="meta">What it shows: Plex from Servers › Plex catalog (address + owner token), live TV from Playlists, requests through Radarr/Sonarr.</p></div></div>`;
  $("#wSave").onclick = async () => { await saveFields(view); webAppPage(); };
  if ($("#wOpen")) $("#wOpen").onclick = () => window.desktop ? desktop.openExternal(url) : window.open(url);
  if ($("#wInv")) $("#wInv").onclick = () => inviteDialog({ title: "TV Hub web app", text: "Watch on TV Hub from your phone or laptop (on our Wi-Fi):", link: url });
}

// ---------------------------------------------------------------------------------- Windows service
async function serviceCard() {
  const box = document.createElement("div"); box.className = "card";
  let st = null; try { st = window.desktop && desktop.service ? await desktop.service("status") : null; } catch (_) {}
  box.innerHTML = `<h3>Run as a Windows service</h3><p class="meta">Starts with the PC before anyone signs in, restarts by itself, and keeps serving TVs with this window closed. Windows asks for permission once.
    Starting Steam games from a TV needs you signed in on the PC with TV Hub in the tray.</p>
    <p>${!st ? "Only in TV Hub for Windows." : !st.supported ? "Needs Windows." : st.installed ? (st.running ? "✅ Running as a service" : "Installed, not running") : "Not installed (the hub runs inside this app)"}</p>
    ${st && st.supported ? `<button class="btn ${st.installed ? "danger" : "primary"}" id="svc">${st.installed ? "Stop and remove the service" : "Install the service"}</button>` : ""}`;
  const b = box.querySelector("#svc");
  if (b) b.onclick = async () => {
    b.disabled = true; b.textContent = "Working… (approve the Windows prompt)";
    try { await desktop.service(st.installed ? "uninstall" : "install"); toast(st.installed ? "The hub runs in the app again" : "The hub now runs as a Windows service"); }
    catch (e) { toast(e.message); }
    setTimeout(() => location.reload(), 1500);
  };
  return box;
}
const _settings = PAGES.settings[2];
PAGES.settings[2] = async function () { await _settings(); const g = view.querySelector(".grid"); if (g) g.prepend(await serviceCard()); };

Object.assign(PAGES, { friends: ["🧑‍🤝‍🧑", "Friends", friendsPage], webapp: ["🌐", "Web app", webAppPage] });
setTimeout(friendsConnect, 1500);
