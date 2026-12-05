// The TV Hub for Windows hub: one web server (port 8793) that paired TVs use for AI, dubbing, translation, PC
// folders, requests, playlists, backups and settings, and that the PC window uses for everything it shows.
const http = require('http');
const dgram = require('dgram');
const fs = require('fs');
const path = require('path');
const os = require('os');
const store = require('./store');
const ai = require('./ai');
const dub = require('./dub');
const media = require('./media');
const services = require('./services');
const devices = require('./devices');
const steam = require('./steam');
const cores = require('./cores');
const webapp = require('./webapp');
const ring = require('./ring');

const PORT = () => +store.get('port', 8793);
let UI_DIR = path.join(__dirname, '..', 'ui');
let WEB_DIR = path.join(__dirname, '..', '..', 'web');
let SERVER_DIR = path.join(__dirname, '..', '..', 'server');
let CATALOG = path.join(__dirname, '..', 'settings_catalog.json');

const STATIC = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css', '.svg': 'image/svg+xml',
  '.png': 'image/png', '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.ico': 'image/x-icon' };

function send(res, code, body, type = 'application/json') {
  const data = Buffer.isBuffer(body) ? body : Buffer.from(type === 'application/json' ? JSON.stringify(body) : String(body));
  res.writeHead(code, { 'Content-Type': type, 'Content-Length': data.length, 'Access-Control-Allow-Origin': '*', 'Cache-Control': 'no-store' });
  res.end(data);
}
function readBody(req, limit = 50e6) {
  return new Promise((resolve, reject) => {
    const parts = []; let n = 0;
    req.on('data', (d) => { n += d.length; if (n > limit) { reject(new Error('Too big')); req.destroy(); } else parts.push(d); });
    req.on('end', () => resolve(Buffer.concat(parts)));
    req.on('error', reject);
  });
}
const json = async (req) => { const b = await readBody(req); return b.length ? JSON.parse(b.toString('utf8')) : {}; };
const privateIp = (req) => /^(::ffff:)?(127\.|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.)|^::1$|^f[cd]/i.test(req.socket.remoteAddress || '');
const local = (req) => ['127.0.0.1', '::1', '::ffff:127.0.0.1'].includes(req.socket.remoteAddress);

function serveFile(res, dir, rel) {
  const p = path.resolve(dir, '.' + path.sep + rel);
  if (!p.startsWith(path.resolve(dir))) return send(res, 403, { error: 'No' });
  fs.readFile(p, (e, data) => e ? send(res, 404, { error: 'Not found' }) : send(res, 200, data, STATIC[path.extname(p)] || 'application/octet-stream'));
}

// Tools the PC assistant can use.
const TOOLS = [
  { name: 'servers', description: 'Status of the servers this PC runs or can set up (Plex, Sonarr, Radarr, Prowlarr, NZBGet, Jellyseerr, RomM, Apollo, catalog, lobby).', input_schema: { type: 'object', properties: {} } },
  { name: 'connect_servers', description: 'Link NZBGet to Sonarr and Radarr, Sonarr and Radarr to Prowlarr, and add library folders.', input_schema: { type: 'object', properties: { tvFolder: { type: 'string' }, movieFolder: { type: 'string' } } } },
  { name: 'request', description: 'Request a movie (Radarr) or show (Sonarr) to be downloaded.', input_schema: { type: 'object', properties: { type: { type: 'string', enum: ['movie', 'show'] }, title: { type: 'string' }, year: { type: 'integer' }, tmdb: { type: 'integer' }, tvdb: { type: 'integer' } }, required: ['type', 'title'] } },
  { name: 'downloads', description: 'What Radarr and Sonarr are downloading now.', input_schema: { type: 'object', properties: {} } },
  { name: 'devices', description: 'Paired TVs and when each was last seen.', input_schema: { type: 'object', properties: {} } },
  { name: 'device_settings', description: 'Read a TV\'s settings (prefs files with keys and values).', input_schema: { type: 'object', properties: { id: { type: 'string' } }, required: ['id'] } },
  { name: 'change_device_setting', description: 'Change a TV\'s setting; applied when it next checks in (within a minute while TV Hub is open). t: s string, b boolean, i int, l long, f float.', input_schema: { type: 'object', properties: { id: { type: 'string' }, file: { type: 'string', description: 'prefs file, usually tvhub' }, key: { type: 'string' }, t: { type: 'string', enum: ['s', 'b', 'i', 'l', 'f'] }, v: {} }, required: ['id', 'key', 't', 'v'] } },
  { name: 'dubbing', description: 'AI dubbing jobs running on this PC.', input_schema: { type: 'object', properties: {} } },
  { name: 'steam_games', description: 'Steam games on this PC (installed, downloading with progress, recently played) plus owned games if a Steam Web API key is set.', input_schema: { type: 'object', properties: {} } },
  { name: 'steam', description: 'Do something in Steam on this PC: run, install, uninstall or open the store page of a game (appid), or open bigpicture, downloads or friends.', input_schema: { type: 'object', properties: { action: { type: 'string', enum: ['run', 'install', 'uninstall', 'store', 'bigpicture', 'downloads', 'friends'] }, appid: { type: 'integer' } }, required: ['action'] } },
  { name: 'steam_store', description: 'Search the Steam store, or (no query) get featured, specials and top sellers.', input_schema: { type: 'object', properties: { query: { type: 'string' } } } },
  { name: 'steam_friends', description: 'Steam friends and what they are playing (needs a Steam Web API key).', input_schema: { type: 'object', properties: {} } },
  { name: 'vpn', description: 'VPN apps that can be installed here and VPN addresses this PC has (e.g. a Tailscale 100.x address TVs can pair with from outside).', input_schema: { type: 'object', properties: {} } },
  { name: 'pc_info', description: 'This PC: CPU, memory, graphics hints, IP address.', input_schema: { type: 'object', properties: {} } },
];
async function runTool(name, i) {
  switch (name) {
    case 'servers': return services.status();
    case 'connect_servers': return services.connectAll(i);
    case 'request': return services.request(i);
    case 'downloads': return services.queue();
    case 'devices': return devices.list();
    case 'device_settings': return devices.state(i.id);
    case 'change_device_setting': return devices.change(i.id, { [i.file || 'tvhub']: { [i.key]: { t: i.t, v: i.v } } });
    case 'dubbing': return dub.list();
    case 'steam_games': return (await steam.installed()).slice(0, 80).map(({ library, ...g }) => g);
    case 'steam': await steam.act(i.action, i.appid); return { ok: true };
    case 'steam_store': return i.query ? steam.search(i.query) : steam.featured();
    case 'steam_friends': return steam.friends();
    case 'vpn': return services.vpn();
    case 'pc_info': return { cpu: os.cpus()[0] && os.cpus()[0].model, cores: os.cpus().length, memoryGb: Math.round(os.totalmem() / 1e9), ip: services.lanIp(), gpu: store.get('gpu', 'unknown') };
  }
  throw new Error('Unknown tool');
}

async function handle(req, res) {
  const u = new URL(req.url, 'http://x');
  const parts = u.pathname.split('/').filter(Boolean).map(decodeURIComponent);
  const q = (k) => u.searchParams.get(k);
  if (req.method === 'OPTIONS') { res.writeHead(204, { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': '*', 'Access-Control-Allow-Methods': '*' }); return res.end(); }

  // ---- open to anyone on the network
  if (u.pathname === '/health' || u.pathname === '/hello') return send(res, 200, { app: 'TV Hub for Windows', name: store.get('hubName', os.hostname()), version: store.get('version', ''), pair: true, service: !!process.env.TVHUB_SERVICE });
  if (u.pathname === '/pair' && req.method === 'POST') { try { return send(res, 200, devices.pair(await json(req))); } catch (e) { return send(res, e.code || 400, { error: e.message }); } }
  if (parts[0] === 'ui' || u.pathname === '/') { if (!local(req)) return send(res, 403, { error: 'Open TV Hub for Windows on the PC.' }); return serveFile(res, UI_DIR, parts.slice(1).join('/') || 'index.html'); }
  // Libretro core mirror: any app on your home network (or Tailscale) can use it without pairing.
  if (parts[0] === 'buildbot') { if (!privateIp(req)) return send(res, 403, { error: 'Home network only' }); return cores.serve(req, res, parts, send); }
  if (await webapp.route(req, res, parts, u, send, json, serveFile, WEB_DIR, privateIp)) return;
  if (parts[0] === 'web') return serveFile(res, WEB_DIR, parts.slice(1).join('/') || 'index.html');

  // Ring live picture and snapshots: the token is part of the path (HLS players drop ?t= on segments).
  if (parts[0] === 'ring' && parts[1] === 's') {
    const ok = devices.byToken(parts[2]) || (local(req) && parts[2] === store.get('adminToken'));
    if (!ok) return send(res, 401, { error: 'Pair first' });
    return ring.serveLive(res, parts[3], parts[4] || 'stream.m3u8', send);
  }

  // ---- the PC window
  if (parts[0] === 'api') {
    if (!local(req) || req.headers['x-admin'] !== store.get('adminToken') && q('admin') !== store.get('adminToken')) return send(res, 403, { error: 'No' });
    return admin(req, res, parts.slice(1), u, q);
  }

  // ---- paired TVs
  const token = req.headers['x-tvhub-token'] || q('t') || (parts[0] === 'claude' ? req.headers['x-api-key'] : null);
  const dev = devices.byToken(token) || (local(req) && token === store.get('adminToken') ? { id: 'pc', name: 'This PC' } : null);
  if (!dev) return send(res, 401, { error: 'Pair this TV with TV Hub for Windows first (Settings > PC hub).' });

  if (parts[0] === 'claude') return ai.proxy(req, res, '/' + parts.slice(1).join('/') + u.search, (dev && dev.name) || 'TV');
  if (u.pathname === '/translate' && req.method === 'POST') {
    const b = await json(req); const many = Array.isArray(b.q);
    try { const out = await ai.translate(many ? b.q : [b.q], b.target || b.to, b.context || 'subtitles or live TV captions'); return send(res, 200, { translatedText: many ? out : out[0] }); }
    catch (e) { return send(res, 500, { error: e.message }); }
  }
  if (u.pathname === '/translate/subs' && req.method === 'POST') {
    const b = await json(req);
    try { return send(res, 200, await ai.translateSubtitles(b.text, b.to), 'text/plain; charset=utf-8'); } catch (e) { return send(res, 500, { error: e.message }); }
  }
  if (await dub.route(req, res, parts, () => json(req), (c, b, t) => send(res, c, b, t))) return;
  if (parts[0] === 'files') {
    if (!parts[1]) return send(res, 200, media.roots());
    const p = q('path') || '';
    if (dev.id !== 'pc' && !media.inside(p)) return send(res, 403, { error: 'That folder isn\'t shared with TVs.' });
    if (parts[1] === 'list') { try { return send(res, 200, media.listDir(p)); } catch (e) { return send(res, 404, { error: e.message }); } }
    if (parts[1] === 'raw') return media.stream(req, res, p);
  }
  if (parts[0] === 'device') {
    if (parts[1] === 'state' && req.method === 'POST') return send(res, 200, devices.report(dev.id, await json(req)));
    if (parts[1] === 'backup' && req.method === 'POST') { devices.saveBackup(dev.id, await readBody(req)); return send(res, 200, { ok: true }); }
    if (parts[1] === 'backups' && !parts[2]) return send(res, 200, devices.backups());
    if (parts[1] === 'backups') { try { return send(res, 200, fs.readFileSync(devices.backupFile(parts[2], parts[3])), 'application/octet-stream'); } catch (e) { return send(res, 404, { error: e.message }); } }
  }
  if (parts[0] === 'ring') {
    try {
      if (parts[1] === 'events') return send(res, 200, await ring.wait(+(q('after') || 0), +(q('wait') || 0)));
      if (parts[1] === 'status') return send(res, 200, ring.info());
      if (parts[1] === 'live' && req.method === 'POST') { await ring.startLive(parts[2]); return send(res, 200, { hls: `/ring/s/${token}/${parts[2]}/stream.m3u8` }); }
      if (parts[1] === 'live' && req.method === 'DELETE') { ring.stopLive(parts[2]); return send(res, 200, { ok: true }); }
      if (parts[1] === 'test' && req.method === 'POST') return send(res, 200, ring.test());
    } catch (e) { return send(res, 500, { error: e.message }); }
  }
  if (u.pathname === '/services') return send(res, 200, await services.forDevices());
  if (u.pathname === '/request' && req.method === 'POST') { try { return send(res, 200, await services.request(await json(req))); } catch (e) { return send(res, 500, { error: e.message }); } }
  if (u.pathname === '/requests/queue') return send(res, 200, await services.queue());
  if (u.pathname === '/romm/invite' && req.method === 'POST') { try { return send(res, 200, await services.rommInvite()); } catch (e) { return send(res, 500, { error: e.message }); } }
  if (parts[0] === 'steam') {
    try {
      if (parts[1] === 'library') {
        const inst = await steam.installed();
        let own = []; try { own = await steam.owned(); } catch (_) {}
        const have = new Set(inst.map((g) => g.appid));
        return send(res, 200, [...inst, ...own.filter((g) => !have.has(g.appid)).map((g) => ({ ...g, installed: false }))].map((g) => ({ ...g, ...steam.art(g.appid) })));
      }
      if (parts[1] === 'launch' && req.method === 'POST') { const o = await json(req); await steam.act(o.action || 'run', o.appid); return send(res, 200, { ok: true }); }
      if (parts[1] === 'bigpicture' && req.method === 'POST') { await steam.act('bigpicture'); return send(res, 200, { ok: true }); }
    } catch (e) { return send(res, 500, { error: e.message }); }
  }
  if (u.pathname === '/playlists') return send(res, 200, devices.playlists());
  if (parts[0] === 'playlist' && parts[1]) { const p = devices.playlist(parts[1].replace(/\.m3u8?$/, '')); return p ? send(res, 200, devices.toM3u(p), 'audio/x-mpegurl') : send(res, 404, { error: 'No such playlist' }); }
  return send(res, 404, { error: 'Not found' });
}

async function admin(req, res, p, u, q) {
  const ok = (v) => send(res, 200, v ?? { ok: true });
  try {
    const [a, b, c] = p;
    if (a === 'config' && req.method === 'GET') return ok({ ...store.publicView(), lanIp: services.lanIp(), port: PORT(), dubLangs: { local: Object.keys(dub.VOICES), elevenlabs: dub.EL_LANGS } });
    if (a === 'config' && req.method === 'POST') { const o = await json(req); for (const [k, v] of Object.entries(o)) if (!['adminToken', 'devices'].includes(k) && v !== '••••••') store.set(k, v); return ok(); }
    if (a === 'pair-code') return ok(devices.newCode());
    if (a === 'devices' && !b) return ok(devices.list());
    if (a === 'devices' && req.method === 'DELETE') { devices.remove(b); return ok(); }
    if (a === 'devices' && c === 'state') return ok(devices.state(b));
    if (a === 'devices' && c === 'set') return ok(devices.change(b, await json(req)));
    if (a === 'devices' && c === 'copy') return ok(devices.copy((await json(req)).from, b));
    if (a === 'backups' && !b) return ok(devices.backups());
    if (a === 'backups') return send(res, 200, fs.readFileSync(devices.backupFile(b, c)), 'application/octet-stream');
    if (a === 'settings-catalog') return send(res, 200, fs.existsSync(CATALOG) ? fs.readFileSync(CATALOG) : '[]', 'application/json');
    if (a === 'servers' && !b) return ok(await services.status());
    if (a === 'servers' && b === 'connect') return ok(await services.connectAll(await json(req)));
    if (a === 'servers' && b === 'romm') return ok(await services.setupRomm(await json(req)));
    if (a === 'servers' && b === 'seerr') return ok(await services.setupSeerr());
    if (a === 'servers' && b === 'builtins') { services.startBuiltins(SERVER_DIR); return ok({ running: Object.keys(services.children), logs: services.logs }); }
    if (a === 'servers' && c === 'install') { services.install(b).catch(() => {}); return ok(); }
    if (a === 'request') return ok(await services.request(await json(req)));
    if (a === 'queue') return ok(await services.queue());
    if (a === 'dubs' && req.method === 'GET') return ok(dub.list());
    if (a === 'dubs' && req.method === 'POST') { const o = await json(req); const s = dub.start({ ...o, ahead: true }); return ok({ id: s.id }); }
    if (a === 'files' && b === 'roots' && req.method === 'POST') { store.set('folders', (await json(req)).folders || []); return ok(); }
    if (a === 'files' && b === 'roots') return ok(media.roots());
    if (a === 'files' && b === 'list') return ok(media.listDir(q('path') || (process.platform === 'win32' ? 'C:\\' : '/')));
    if (a === 'files' && b === 'shares') return ok(await media.shares(q('host')));
    if (a === 'files' && b === 'drives') return ok(process.platform === 'win32' ? 'CDEFGHIJKLMNOPQRSTUVWXYZ'.split('').map((l) => l + ':\\').filter((d) => fs.existsSync(d)) : ['/']);
    if (a === 'raw') return media.stream(req, res, q('path'));
    if (a === 'enhance' && req.method === 'POST') { const o = await json(req); const j = media.enhance(o.path, +o.scale || 2, +o.frames || 1, o.model); return ok({ id: j.id }); }
    if (a === 'enhance') { if (b && req.method === 'DELETE') { const j = media.jobs.find((x) => x.id === b); if (j) j.stop = true; return ok(); } return ok(media.jobs); }
    if (a === 'playlists' && !b && req.method === 'GET') return ok(devices.playlists());
    if (a === 'playlists' && b === 'import') { const o = await json(req); return ok({ id: await devices.importPlaylist(o.name, o.url, o.text, o.epg) }); }
    if (a === 'playlists' && req.method === 'GET') return ok(devices.playlist(b));
    if (a === 'playlists' && req.method === 'PUT') return ok({ id: devices.savePlaylist(b, await json(req)) });
    if (a === 'playlists' && req.method === 'DELETE') { fs.rmSync(path.join(store.root, 'playlists', b + '.json'), { force: true }); return ok(); }
    if (a === 'steam') {
      if (b === 'running') return send(res, 200, (await steam.running()) || { none: true });
      if (b === 'user') return send(res, 200, (await steam.user()) || { none: true });
      if (b === 'installed') return ok((await steam.installed()).map((g) => ({ ...g, ...steam.art(g.appid) })));
      if (b === 'owned') return ok((await steam.owned()).map((g) => ({ ...g, ...steam.art(g.appid) })));
      if (b === 'friends') return ok(await steam.friends());
      if (b === 'featured') return ok(await steam.featured());
      if (b === 'search') return ok(await steam.search(q('q') || ''));
      if (b === 'app') return ok(await steam.details(c));
      if (b === 'act') { const o = await json(req); await steam.act(o.action, o.appid); return ok(); }
    }
    if (a === 'cores') {
      if (!b) return ok({ custom: cores.customAll(), job: cores.job, retroarch: await cores.retroarchDir(), url: `http://${services.lanIp()}:${PORT()}/buildbot`, platforms: cores.PLATFORMS });
      if (b === 'custom' && req.method === 'POST') { const o = await json(req); return ok({ file: await cores.addCustom(o.os, o.arch, o.path) }); }
      if (b === 'custom' && req.method === 'DELETE') { cores.removeCustom(q('os'), q('arch'), q('name')); return ok(); }
      if (b === 'all') return ok(await cores.installAll((await json(req)).arch));
    }
    if (a === 'ai-usage') return ok({ ...ai.usage(), cap: +store.get('aiCapUsd', 0) });
    if (a === 'ring') {
      if (!b) return ok(ring.info());
      if (b === 'login') { const o = await json(req); return ok(await ring.login(o.email, o.password)); }
      if (b === 'verify') return ok(await ring.verify((await json(req)).code));
      if (b === 'logout') { ring.logout(); return ok(); }
      if (b === 'motion') { ring.setMotion((await json(req)).on); return ok(); }
      if (b === 'test') return ok(ring.test());
      if (b === 'events') return ok(await ring.wait(+(q('after') || 0), +(q('wait') || 0)));
    }
    if (a === 'vpn') return ok(services.vpn());
    if (a === 'friends-id') {
      if (!store.get('friendId')) { store.set('friendId', require('crypto').randomBytes(12).toString('hex')); store.set('friendKey', require('crypto').randomBytes(24).toString('hex')); }
      return ok({ id: store.get('friendId'), key: store.get('friendKey'), name: store.get('hubName', os.hostname()) });
    }
    if (a === 'nearby') return ok(await nearby());
    if (a === 'qr') return send(res, 200, await require('qrcode').toString(q('text') || '', { type: 'svg', margin: 1, width: +(q('size') || 220) }), 'image/svg+xml');
    if (a === 'romm-invite') return ok(await services.rommInvite());
    if (a === 'assistant') { const o = await json(req); return ok(await ai.assistant(o.messages || [], TOOLS, runTool)); }
    if (a === 'translate') { const o = await json(req); return ok({ text: await ai.translateSubtitles(o.text, o.to) }); }
    return send(res, 404, { error: 'Not found' });
  } catch (e) { return send(res, 500, { error: e.message }); }
}

/** Other TV Hubs on this network (TVs and phones answer the same discovery casting apps use), with their friend codes. */
async function nearby() {
  const bases = new Set();
  await new Promise((done) => {
    const s = dgram.createSocket('udp4');
    const msg = Buffer.from('M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: "ssdp:discover"\r\nMX: 2\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n');
    s.on('message', (m) => { const l = /LOCATION:\s*(\S+)/i.exec(String(m)); if (l && l[1].includes('/dlna/desc.xml')) { const u = new URL(l[1]); bases.add(`http://${u.host}`); } });
    s.on('error', () => done());
    s.bind(() => { try { s.send(msg, 1900, '239.255.255.250'); s.send(msg, 1900, '239.255.255.250'); } catch (_) {} });
    setTimeout(() => { try { s.close(); } catch (_) {} done(); }, 2500);
  });
  const out = [];
  await Promise.all([...bases].map(async (b) => {
    try { const o = await (await fetch(b + '/tvhub', { signal: AbortSignal.timeout(1500) })).json(); if (o.app === 'TV Hub') out.push({ name: o.name, base: b, fid: o.fid || null, code: o.code || null, playing: o.game || null }); } catch (_) {}
  }));
  return out;
}

let server = null, udp = null;
function start(opts = {}) {
  if (opts.uiDir) UI_DIR = opts.uiDir;
  if (opts.webDir) WEB_DIR = opts.webDir;
  if (opts.serverDir) SERVER_DIR = opts.serverDir;
  if (opts.catalog) CATALOG = opts.catalog;
  if (opts.version) store.raw.version = opts.version;
  server = http.createServer((req, res) => handle(req, res).catch((e) => { try { send(res, 500, { error: e.message }); } catch (_) {} }));
  server.listen(PORT(), '0.0.0.0');
  // TVs on the same network find this PC by sending "TVHUB?" to UDP port 8793.
  udp = dgram.createSocket({ type: 'udp4', reuseAddr: true });
  udp.on('message', (m, r) => { if (String(m).startsWith('TVHUB?')) udp.send(JSON.stringify({ app: 'TV Hub for Windows', name: store.get('hubName', os.hostname()), port: PORT(), fid: store.get('friendId') || null, code: store.get('friendCode') || null }), r.port, r.address); });
  udp.on('error', () => {});
  udp.bind(PORT());
  services.startBuiltins(SERVER_DIR);
  ring.start().catch(() => {});   // Ring doorbells, when signed in
  return server;
}
function stop() { ring.stop(); if (server) server.close(); if (udp) udp.close(); for (const k of Object.keys(services.children)) services.stopChild(k); }

module.exports = { start, stop, PORT };
