// The TV Hub web app for everyone on your Wi-Fi: http://<pc>:8793/app on any phone, tablet, laptop or smart-TV
// browser. It uses this PC's accounts and data, so guests don't sign in to anything: your Plex (through the PC, the
// Plex token never leaves it), your playlists (live TV), requests to Radarr/Sonarr, and the watch party server.
// Home network only, off until you turn it on, with an optional PIN.
const crypto = require('crypto');
const http = require('http');
const https = require('https');
const store = require('./store');
const devices = require('./devices');
const services = require('./services');

const PLEX_OK = /^\/(library|hubs|photo|video\/:\/transcode|:\/timeline|:\/scrobble|:\/unscrobble|identity|search|status\/sessions\/terminate\/player)/;
const secret = () => { let s = store.get('webSecret'); if (!s) { s = crypto.randomBytes(24).toString('hex'); store.set('webSecret', s); } return s; };
const sign = (v) => crypto.createHmac('sha256', secret()).update(String(v)).digest('hex').slice(0, 32);
const cookie = (req) => (/(?:^|;\s*)tvhub_web=([a-f0-9]+)/.exec(req.headers.cookie || '') || [])[1];
const authed = (req) => !store.get('webPin') || cookie(req) === sign('pin:' + store.get('webPin'));
const kindOf = (u) => /\.m3u8(\?|$)/i.test(u) ? 'hls' : /\.(mp4|m4v|webm|mkv)(\?|$)/i.test(u) ? 'file' : 'ts';

function channels(id) {
  const p = devices.playlist(id); if (!p) return null;
  const hid = new Set(p.hiddenGroups || []);
  return (p.channels || []).map((c, n) => ({ n, name: c.name, group: c.group, logo: c.logo, kind: kindOf(c.url), hidden: c.hidden || hid.has(c.group) })).filter((c) => !c.hidden);
}

/** Streams url to res, passing Range through; HLS playlists are rewritten so every piece comes through here too. */
function pipe(url, req, res, send, depth = 0) {
  const lib = url.startsWith('https') ? https : http;
  const headers = { 'User-Agent': store.get('liveUserAgent', 'TVHub') };
  if (req.headers.range) headers.Range = req.headers.range;
  const up = lib.get(url, { headers, timeout: 20000 }, (r) => {
    if ([301, 302, 303, 307, 308].includes(r.statusCode) && r.headers.location && depth < 5) { r.resume(); return pipe(new URL(r.headers.location, url).href, req, res, send, depth + 1); }
    const type = r.headers['content-type'] || '';
    if (/mpegurl/i.test(type) || /\.m3u8(\?|$)/i.test(url)) {
      let body = ''; r.setEncoding('utf8'); r.on('data', (d) => (body += d));
      r.on('end', () => {
        const fix = (u) => { const abs = new URL(u, url).href; return `/webapp/seg?u=${encodeURIComponent(abs)}&s=${sign(abs)}`; };
        const out = body.split(/\r?\n/).map((l) => !l || l.startsWith('#') ? l.replace(/URI="([^"]+)"/g, (_, u) => `URI="${fix(u)}"`) : fix(l.trim())).join('\n');
        send(res, 200, out, 'application/vnd.apple.mpegurl');
      });
      return;
    }
    const h = { 'Content-Type': type || 'video/mp2t', 'Access-Control-Allow-Origin': '*' };
    for (const k of ['content-length', 'content-range', 'accept-ranges']) if (r.headers[k]) h[k] = r.headers[k];
    res.writeHead(r.statusCode, h);
    r.pipe(res);
    req.on('close', () => r.destroy());
  });
  up.on('error', (e) => { try { send(res, 502, { error: e.message }); } catch (_) {} });
  up.on('timeout', () => up.destroy(new Error('timeout')));
}

function plex(req, res, sub, search, send) {
  const base = store.get('plexUrl', 'http://127.0.0.1:32400').replace(/\/$/, '').replace(services.lanIp(), '127.0.0.1');
  const token = store.get('plexToken');
  if (!token) return send(res, 404, { error: 'Plex isn\'t set up on the PC (Servers › Plex catalog).' });
  if (!PLEX_OK.test(sub)) return send(res, 403, { error: 'Not shared with the web app' });
  const q = new URLSearchParams(search); q.delete('X-Plex-Token'); q.set('X-Plex-Token', token);
  const u = new URL(base + sub + '?' + q.toString());
  const lib = u.protocol === 'https:' ? https : http;
  const headers = { Accept: req.headers.accept || 'application/json', 'X-Plex-Token': token, 'X-Plex-Product': 'TV Hub', 'X-Plex-Client-Identifier': req.headers['x-plex-client-identifier'] || 'tvhub-web-' + sign(req.socket.remoteAddress).slice(0, 8),
    'X-Plex-Platform': 'Chrome', 'X-Plex-Device-Name': 'TV Hub web app' };
  if (req.headers.range) headers.Range = req.headers.range;
  const up = lib.request(u, { method: req.method === 'POST' || req.method === 'PUT' ? req.method : 'GET', headers, rejectUnauthorized: false }, (r) => {
    const h = { 'Access-Control-Allow-Origin': '*' };
    for (const k of ['content-type', 'content-length', 'content-range', 'accept-ranges', 'cache-control']) if (r.headers[k]) h[k] = r.headers[k];
    res.writeHead(r.statusCode, h); r.pipe(res);
    req.on('close', () => r.destroy());
  });
  up.on('error', (e) => { try { send(res, 502, { error: 'Plex: ' + e.message }); } catch (_) {} });
  up.end();
}

/** Handles /app and /webapp/*. Returns true when it answered. */
async function route(req, res, parts, u, send, json, serveFile, WEB_DIR, privateIp) {
  if (parts[0] !== 'app' && parts[0] !== 'webapp') return false;
  if (!privateIp(req)) { send(res, 403, { error: 'Home network only' }); return true; }
  if (!store.get('webAppOn', false)) { send(res, 403, 'The TV Hub web app is off. Turn it on in TV Hub for Windows › Web app.', 'text/plain; charset=utf-8'); return true; }
  if (parts[0] === 'app') {
    if (u.pathname === '/app') { res.writeHead(302, { Location: '/app/' }); res.end(); return true; }
    serveFile(res, WEB_DIR, parts.slice(1).join('/') || 'index.html'); return true;
  }
  const [, a, b, c] = parts;
  if (a === 'config') {
    send(res, 200, { hub: true, host: 'pc', name: store.get('hubName', require('os').hostname()), pin: !authed(req),
      plex: !!store.get('plexToken'), live: devices.playlists().map(({ id, name, count }) => ({ id, name, count })),
      requests: store.get('webAppRequests', true) && !!(await services.forDevices()).requests, party: store.get('partyServer', '') || `http://${services.lanIp()}:8790` });
    return true;
  }
  if (a === 'login' && req.method === 'POST') {
    const o = await json(req);
    if (String(o.pin || '') !== String(store.get('webPin'))) { send(res, 401, { error: 'Wrong PIN' }); return true; }
    res.setHeader('Set-Cookie', `tvhub_web=${sign('pin:' + store.get('webPin'))}; Path=/; Max-Age=31536000; SameSite=Lax; HttpOnly`);
    send(res, 200, { ok: true }); return true;
  }
  if (!authed(req)) { send(res, 401, { error: 'PIN needed' }); return true; }
  if (a === 'plex') { plex(req, res, '/' + parts.slice(2).join('/'), u.search, send); return true; }
  if (a === 'live' && b) { const ch = channels(b); ch ? send(res, 200, ch) : send(res, 404, { error: 'No such playlist' }); return true; }
  if (a === 'ch' && b && c !== undefined) {
    const p = devices.playlist(b); const ch = p && p.channels[+c];
    if (!ch) { send(res, 404, { error: 'No such channel' }); return true; }
    pipe(ch.url, req, res, send); return true;
  }
  if (a === 'seg') {
    const url = u.searchParams.get('u') || '';
    if (sign(url) !== u.searchParams.get('s')) { send(res, 403, { error: 'No' }); return true; }
    pipe(url, req, res, send); return true;
  }
  if (a === 'request' && req.method === 'POST') {
    if (!store.get('webAppRequests', true)) { send(res, 403, { error: 'Requests are off' }); return true; }
    try { send(res, 200, await services.request(await json(req))); } catch (e) { send(res, 500, { error: e.message }); }
    return true;
  }
  send(res, 404, { error: 'Not found' }); return true;
}

module.exports = { route };
