// Settings and data for TV Hub for Windows, kept in the app's data folder.
// Keys and passwords are encrypted with Windows' own protection (Electron safeStorage) when available.
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

let DIR = process.env.TVHUB_DATA || path.join(require('os').homedir(), '.tvhub');
let enc = (s) => s, dec = (s) => s;
let cfg = null;

const SECRET = /key|token|pass|secret/i;

function init(dir, crypt) {
  if (dir) DIR = dir;
  if (crypt) { enc = crypt.enc; dec = crypt.dec; }
  fs.mkdirSync(DIR, { recursive: true });
  try { cfg = JSON.parse(fs.readFileSync(file(), 'utf8')); } catch (_) { cfg = {}; }
  if (!cfg.adminToken) { cfg.adminToken = crypto.randomBytes(24).toString('hex'); save(); }
}
function file() { return path.join(DIR, 'config.json'); }
function save() {
  const tmp = file() + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(cfg, null, 1));
  fs.renameSync(tmp, file());
}
function get(k, d) {
  const v = cfg[k];
  if (v === undefined || v === null || v === '') return d;
  if (typeof v === 'object' && v.$enc) { try { return dec(v.$enc); } catch (_) { return d; } }
  return v;
}
function set(k, v) {
  cfg[k] = (typeof v === 'string' && v && SECRET.test(k)) ? { $enc: enc(v) } : v;
  save();
}
/** Re-saves every secret with another protection (used when switching to the Windows service). */
function recrypt(next) {
  for (const [k, v] of Object.entries(cfg)) if (v && typeof v === 'object' && v.$enc) {
    try { const plain = dec(v.$enc); cfg[k] = { $enc: next.enc(plain) }; } catch (_) {}
  }
  enc = next.enc; dec = next.dec; save();
}
/** Settings for the PC screen: secrets show only whether they're set. */
function publicView() {
  const o = {};
  for (const [k, v] of Object.entries(cfg)) {
    if (k === 'adminToken' || k === 'devices') continue;
    o[k] = (v && typeof v === 'object' && v.$enc) ? '••••••' : v;
  }
  return o;
}
function dir(...p) { const d = path.join(DIR, ...p); fs.mkdirSync(d, { recursive: true }); return d; }
function readJson(name, d) { try { return JSON.parse(fs.readFileSync(path.join(DIR, name), 'utf8')); } catch (_) { return d; } }
function writeJson(name, v) { fs.mkdirSync(path.dirname(path.join(DIR, name)), { recursive: true }); fs.writeFileSync(path.join(DIR, name), JSON.stringify(v, null, 1)); }

module.exports = { init, recrypt, get, set, save, publicView, dir, readJson, writeJson, get root() { return DIR; }, get raw() { return cfg; } };
