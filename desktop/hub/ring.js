// Ring doorbells and cameras for every TV Hub at home.
// Ring has no public API, so this uses ring-client-api (the community library Home Assistant and Homebridge use).
// When someone rings: paired TVs and phones get the event right away (long polling), pause what they're playing and
// show the camera; the PC does the same. The live picture is made here: Ring's WebRTC stream -> ffmpeg -> HLS, which
// every TV Hub can play.
const fs = require('fs');
const path = require('path');
const os = require('os');
const store = require('./store');

let api = null;               // RingApi
let cams = [];                // RingCamera[]
let pending = null;           // RingRestClient waiting for the 2-step code
let status = 'off';           // off | starting | on | error
let lastError = null;
const events = [];            // newest last: { id, kind, cameraId, camera, at }
let nextId = Date.now();
const waiters = new Set();    // long-poll callbacks
const lives = new Map();      // cameraId -> { session, dir, touched, started }

const ESM = () => import('ring-client-api');
const ffmpegPath = () => { try { return require('./tools').ffmpeg(); } catch (_) { return undefined; } };
const liveRoot = () => path.join(os.tmpdir(), 'tvhub-ring');

function info() {
  return {
    status, error: lastError, signedIn: !!store.get('ringToken'),
    motion: !!store.get('ringMotion', false),
    cameras: cams.map((c) => ({ id: String(c.id), name: c.name, doorbell: !!c.isDoorbot, battery: c.hasBattery ? c.batteryLevel : null })),
  };
}

/** Step 1 of signing in. Ring always asks for a code (text, email or authenticator app) the first time. */
async function login(email, password) {
  const { RingRestClient } = await import('ring-client-api/rest-client');
  const rc = new RingRestClient({ email, password });
  try {
    const auth = await rc.getCurrentAuth();
    await saveToken(auth.refresh_token);
    return { ok: true };
  } catch (e) {
    if (rc.promptFor2fa) { pending = rc; return { need2fa: true, prompt: rc.promptFor2fa }; }
    throw new Error(e.message || 'Ring didn\'t accept that email and password');
  }
}
/** Step 2: the code Ring sent. */
async function verify(code) {
  if (!pending) throw new Error('Sign in again first');
  const auth = await pending.getAuth(String(code).trim());
  pending = null;
  await saveToken(auth.refresh_token);
  return { ok: true };
}
async function saveToken(t) { store.set('ringToken', t); await start(); }
function logout() { stop(); store.set('ringToken', ''); cams = []; status = 'off'; }

async function start() {
  stop();
  const refreshToken = store.get('ringToken');
  if (!refreshToken) { status = 'off'; return; }
  status = 'starting'; lastError = null;
  try {
    const { RingApi } = await ESM();
    api = new RingApi({ refreshToken, ffmpegPath: ffmpegPath(), cameraStatusPollingSeconds: 60 });
    // Ring hands out a new token now and then: keep the newest so sign-in lasts.
    api.onRefreshTokenUpdated.subscribe(({ newRefreshToken }) => store.set('ringToken', newRefreshToken));
    cams = await api.getCameras();
    for (const c of cams) {
      c.onDoorbellPressed.subscribe(() => push('ding', c));
      c.onMotionStarted.subscribe(() => { if (store.get('ringMotion', false)) push('motion', c); });
    }
    status = 'on';
  } catch (e) {
    status = 'error'; lastError = e.message;
    // A network hiccup at start: try again in a minute.
    setTimeout(() => { if (status === 'error') start().catch(() => {}); }, 60000);
  }
}
function stop() {
  for (const id of [...lives.keys()]) stopLive(id);
  try { if (api) api.disconnect(); } catch (_) {}
  api = null;
}

function push(kind, cam) {
  // One event per ring: doorbells can report a press more than once.
  const last = events[events.length - 1];
  if (last && last.cameraId === String(cam.id) && last.kind === kind && Date.now() - last.at < 15000) return;
  const ev = { id: ++nextId, kind, cameraId: String(cam.id), camera: cam.name, at: Date.now() };
  events.push(ev); while (events.length > 30) events.shift();
  // Start the live picture straight away, so it's ready by the time the TVs open it.
  startLive(ev.cameraId).catch(() => {});
  for (const w of [...waiters]) w();
}

/** Events newer than [after] (only from the last 2 minutes); waits up to [wait] seconds for one. */
function wait(after, waitSec) {
  const fresh = () => events.filter((e) => e.id > after && Date.now() - e.at < 120000);
  const now = fresh();
  if (now.length || !waitSec) return Promise.resolve({ events: now, latest: nextId, status });
  return new Promise((resolve) => {
    const done = () => { waiters.delete(done); clearTimeout(t); resolve({ events: fresh(), latest: nextId, status }); };
    const t = setTimeout(done, Math.min(+waitSec, 30) * 1000);
    waiters.add(done);
  });
}

async function startLive(cameraId) {
  const cam = cams.find((c) => String(c.id) === String(cameraId));
  if (!cam) throw new Error('No such camera');
  const have = lives.get(cam.id + '');
  if (have) { have.touched = Date.now(); return have; }
  const dir = path.join(liveRoot(), String(cam.id));
  fs.rmSync(dir, { recursive: true, force: true }); fs.mkdirSync(dir, { recursive: true });
  const live = { dir, touched: Date.now(), started: Date.now(), session: null };
  lives.set(cam.id + '', live);
  try {
    live.session = await cam.streamVideo({
      output: ['-preset', 'veryfast', '-tune', 'zerolatency', '-g', '25', '-sc_threshold', '0',
        '-f', 'hls', '-hls_time', '1', '-hls_list_size', '6', '-hls_flags', 'delete_segments+omit_endlist', path.join(dir, 'stream.m3u8')],
    });
    live.session.onCallEnded.subscribe(() => { if (lives.get(cam.id + '') === live) lives.delete(cam.id + ''); });
  } catch (e) { lives.delete(cam.id + ''); throw e; }
  return live;
}
function stopLive(id) {
  const l = lives.get(String(id)); if (!l) return;
  lives.delete(String(id));
  try { l.session && l.session.stop(); } catch (_) {}
  setTimeout(() => fs.rmSync(l.dir, { recursive: true, force: true }), 5000);
}
// Nobody watching for 45 s (or 10 minutes in all): hang up, to save the doorbell's battery.
setInterval(() => { for (const [id, l] of lives) if (Date.now() - l.touched > 45000 || Date.now() - l.started > 600000) stopLive(id); }, 10000).unref();

async function snapshot(cameraId) {
  const cam = cams.find((c) => String(c.id) === String(cameraId));
  if (!cam) throw new Error('No such camera');
  return cam.getSnapshot();
}

/**
 * Files for players: /ring/s/<token>/<cameraId>/stream.m3u8 (+ its segments) and /ring/s/<token>/<cameraId>/snapshot.jpg.
 * The token is in the path because HLS players fetch segments by relative address and would drop a ?t= query.
 */
async function serveLive(res, cameraId, file, send) {
  if (file === 'snapshot.jpg') {
    try { return send(res, 200, await snapshot(cameraId), 'image/jpeg'); } catch (e) { return send(res, 503, { error: e.message }); }
  }
  let l = lives.get(String(cameraId));
  if (!l) { try { l = await startLive(cameraId); } catch (e) { return send(res, 503, { error: e.message }); } }
  l.touched = Date.now();
  if (!/^[\w.-]+\.(m3u8|ts)$/.test(file)) return send(res, 400, { error: 'Bad file' });
  const p = path.join(l.dir, file);
  // The first segments take a few seconds to appear: the player retries until they're there.
  fs.readFile(p, (e, data) => e ? send(res, 404, { error: 'Starting…' })
    : send(res, 200, data, file.endsWith('.m3u8') ? 'application/vnd.apple.mpegurl' : 'video/mp2t'));
}

/** Pretend someone rang (the Test button), using the first doorbell or camera. */
function test() {
  const c = cams.find((x) => x.isDoorbot) || cams[0];
  if (!c) throw new Error('No Ring cameras found');
  push('ding', c);
  return { ok: true, camera: c.name };
}

module.exports = { info, login, verify, logout, start, stop, wait, startLive, stopLive, serveLive, snapshot, test,
  setMotion: (on) => store.set('ringMotion', !!on) };
