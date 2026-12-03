// TVs paired with this PC: pairing codes, each TV's settings (seen and changed from the PC), backups kept on the
// PC (restore on any TV), and playlists edited on the PC that every TV can use.
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const store = require('./store');

let code = null;
function newCode() { code = { code: String(crypto.randomInt(100000, 1000000)), until: Date.now() + 10 * 60000 }; return code; }

function devices() { return store.raw.devices || (store.raw.devices = {}); }
function pair({ code: c, name, model }) {
  if (!code || Date.now() > code.until || String(c).trim() !== code.code) throw Object.assign(new Error('That code is wrong or too old. Make a new one in TV Hub for Windows > Devices.'), { code: 403 });
  code = null;
  const id = crypto.randomBytes(6).toString('hex');
  const token = crypto.randomBytes(24).toString('hex');
  devices()[id] = { name: name || 'TV', model: model || '', token, paired: Date.now(), seen: Date.now() };
  store.save();
  return { id, token };
}
function byToken(t) {
  if (!t) return null;
  for (const [id, d] of Object.entries(devices())) {
    if (d.token.length === t.length && crypto.timingSafeEqual(Buffer.from(d.token), Buffer.from(t))) { d.seen = Date.now(); return { id, ...d }; }
  }
  return null;
}
function remove(id) { delete devices()[id]; store.save(); }
function list() {
  return Object.entries(devices()).map(([id, d]) => ({ id, name: d.name, model: d.model, seen: d.seen, paired: d.paired,
    hasState: fs.existsSync(path.join(store.root, 'devices', id, 'state.json')), pending: Object.keys(store.readJson(`devices/${id}/pending.json`, {})).length }));
}

// ------------------------------------------------------------------------------------------- settings
/** A TV sends its settings (same layout as a TV Hub backup) and gets back changes made on the PC. */
function report(id, state) {
  store.writeJson(`devices/${id}/state.json`, { at: Date.now(), ...state });
  const pending = store.readJson(`devices/${id}/pending.json`, {});
  if (Object.keys(pending).length) store.writeJson(`devices/${id}/pending.json`, {});
  return { pending };
}
function state(id) { return store.readJson(`devices/${id}/state.json`, null); }
/** changes: { "<prefs file>": { "<key>": {t, v} | null } } */
function change(id, changes) {
  const p = store.readJson(`devices/${id}/pending.json`, {});
  for (const [file, kv] of Object.entries(changes)) p[file] = { ...(p[file] || {}), ...kv };
  store.writeJson(`devices/${id}/pending.json`, p);
  return p;
}
/** Copies all settings from one TV to another (applied when it next checks in). */
function copy(from, to) {
  const s = state(from);
  if (!s || !s.prefs) throw new Error('That TV hasn\'t sent its settings yet.');
  return change(to, s.prefs);
}

// -------------------------------------------------------------------------------------------- backups
function saveBackup(id, bytes) {
  const dir = store.dir('devices', id, 'backups');
  fs.writeFileSync(path.join(dir, `${Date.now()}.tvhb`), bytes);
  const all = fs.readdirSync(dir).sort();
  for (const f of all.slice(0, Math.max(0, all.length - +store.get('keepBackups', 20)))) fs.rmSync(path.join(dir, f));
}
function backups() {
  const out = [];
  for (const [id, d] of Object.entries(devices())) {
    const dir = path.join(store.root, 'devices', id, 'backups');
    if (!fs.existsSync(dir)) continue;
    for (const f of fs.readdirSync(dir)) out.push({ device: id, name: d.name, file: f, at: +f.replace('.tvhb', ''), size: fs.statSync(path.join(dir, f)).size });
  }
  return out.sort((a, b) => b.at - a.at);
}
function backupFile(device, file) {
  if (!/^\d+\.tvhb$/.test(file) || !/^[a-f0-9]+$/.test(device)) throw new Error('Bad name');
  return path.join(store.root, 'devices', device, 'backups', file);
}

// ------------------------------------------------------------------------------------------ playlists
function parseM3u(text) {
  const out = []; let cur = null;
  for (const raw of text.split(/\r?\n/)) {
    const l = raw.trim();
    if (l.startsWith('#EXTINF')) {
      const a = (k) => (new RegExp(k + '="([^"]*)"').exec(l) || [])[1] || '';
      cur = { name: l.slice(l.lastIndexOf(',') + 1).trim(), group: a('group-title'), logo: a('tvg-logo'), tvgId: a('tvg-id'), chno: a('tvg-chno'), hidden: false };
    } else if (l && !l.startsWith('#') && cur) { cur.url = l; out.push(cur); cur = null; }
  }
  return out;
}
function toM3u(p) {
  const head = '#EXTM3U' + (p.epg ? ` url-tvg="${p.epg}"` : '');
  const lines = [head];
  const order = p.groups || [];
  const sorted = p.channels.filter((c) => !c.hidden && !(p.hiddenGroups || []).includes(c.group))
    .map((c, i) => ({ c, i })).sort((x, y) => {
      const gx = order.indexOf(x.c.group), gy = order.indexOf(y.c.group);
      return ((gx < 0 ? 1e6 : gx) - (gy < 0 ? 1e6 : gy)) || (x.i - y.i);
    }).map((x) => x.c);
  for (const c of sorted) {
    lines.push(`#EXTINF:-1 tvg-id="${c.tvgId || ''}" tvg-logo="${c.logo || ''}" group-title="${c.group || ''}"${c.chno ? ` tvg-chno="${c.chno}"` : ''},${c.name}`, c.url);
  }
  return lines.join('\n') + '\n';
}
const slug = (s) => String(s).toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '') || 'playlist';
function playlists() { const d = store.dir('playlists'); return fs.readdirSync(d).filter((f) => f.endsWith('.json')).map((f) => { const p = store.readJson('playlists/' + f, {}); return { id: f.slice(0, -5), name: p.name, count: (p.channels || []).length, source: p.source || '' }; }); }
function playlist(id) { return store.readJson(`playlists/${slug(id)}.json`, null); }
function savePlaylist(id, p) { store.writeJson(`playlists/${slug(id)}.json`, p); return slug(id); }
async function importPlaylist(name, source, text, epg) {
  if (!text) { const r = await fetch(source, { headers: { 'User-Agent': 'TVHub' } }); if (!r.ok) throw new Error('Playlist download: ' + r.status); text = await r.text(); }
  const channels = parseM3u(text);
  if (!channels.length) throw new Error('No channels found in that playlist.');
  const old = playlist(name);
  if (old) { // keep edits (hidden, renamed, moved) for channels with the same address
    const was = new Map(old.channels.map((c) => [c.url, c]));
    channels.forEach((c) => { const o = was.get(c.url); if (o) Object.assign(c, { hidden: o.hidden, name: o.name, group: o.group, chno: o.chno }); });
  }
  return savePlaylist(name, { name, source: source || '', epg: epg || (old && old.epg) || '', channels, groups: old ? old.groups : [], hiddenGroups: old ? old.hiddenGroups : [] });
}

module.exports = { newCode, get code() { return code; }, pair, byToken, remove, list, report, state, change, copy, saveBackup, backups, backupFile,
  playlists, playlist, savePlaylist, importPlaylist, toM3u, parseM3u };
