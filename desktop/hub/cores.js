// Libretro cores for every app on your network. The PC serves a buildbot-compatible mirror at
//   http://<pc>:8793/buildbot/<os>/<arch>/<core>_libretro....zip   (plus .index-extended)
// so RetroArch (Settings › Network › Updater › Buildbot cores URL), TV Hub, or any other libretro front end can use it.
// Your own custom cores (dropped into the "custom cores" folder) win over the official ones; everything else is fetched
// once from buildbot.libretro.com and cached, so the whole house downloads each core only once.
const fs = require('fs');
const path = require('path');
const store = require('./store');
const tools = require('./tools');

const UP = 'https://buildbot.libretro.com/nightly';
const root = () => store.get('coresDir') || path.join(store.dir(), 'cores');
const customDir = (os, arch) => path.join(root(), 'custom', os, arch);
const cacheDir = (os, arch) => path.join(root(), 'cache', os, arch);
const safe = (s) => String(s || '').replace(/[^\w.\-+]/g, '');

const PLATFORMS = { windows: ['x86_64', 'x86'], android: ['arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86'], linux: ['x86_64', 'armhf', 'aarch64'],
  apple: ['osx/x86_64', 'osx/arm64'] };

function customList(os, arch) { try { return fs.readdirSync(customDir(os, arch)).filter((f) => f.endsWith('.zip')); } catch (_) { return []; } }

async function upstreamIndex(os, arch) {
  const f = path.join(cacheDir(os, arch), '.index-extended');
  try { const st = fs.statSync(f); if (Date.now() - st.mtimeMs < 6 * 3600e3) return fs.readFileSync(f, 'utf8'); } catch (_) {}
  try {
    const r = await fetch(`${UP}/${os}/latest/${arch}/.index-extended`); if (!r.ok) throw new Error(r.status);
    const t = await r.text(); fs.mkdirSync(path.dirname(f), { recursive: true }); fs.writeFileSync(f, t); return t;
  } catch (e) { try { return fs.readFileSync(f, 'utf8'); } catch (_) { return ''; } }
}

/** .index-extended lines are "date crc file"; custom cores are added (or replace the official one with the same name). */
async function index(os, arch) {
  const lines = (await upstreamIndex(os, arch)).split('\n').filter(Boolean);
  const map = new Map(lines.map((l) => [l.split(' ').pop(), l]));
  for (const f of customList(os, arch)) {
    const st = fs.statSync(path.join(customDir(os, arch), f));
    map.set(f, `${new Date(st.mtimeMs).toISOString().slice(0, 10)} ${(st.size >>> 0).toString(16).padStart(8, '0')} ${f}`);
  }
  return [...map.values()].join('\n') + '\n';
}

const fetching = {};
async function file(os, arch, name) {
  name = safe(name);
  const c = path.join(customDir(os, arch), name); if (fs.existsSync(c)) return c;
  const f = path.join(cacheDir(os, arch), name);
  if (fs.existsSync(f) && Date.now() - fs.statSync(f).mtimeMs < 7 * 86400e3) return f;
  const key = f;
  if (!fetching[key]) fetching[key] = tools.download(`${UP}/${os}/latest/${arch}/${name}`, f + '.part')
    .then(() => { fs.renameSync(f + '.part', f); return f; })
    .catch((e) => { if (fs.existsSync(f)) return f; throw e; })
    .finally(() => delete fetching[key]);
  return fetching[key];
}

/** Handles GET /buildbot/<os>/<arch...>/<file>. */
async function serve(req, res, parts, send) {
  const os = safe(parts[1]); const name = parts[parts.length - 1]; const arch = parts.slice(2, -1).map(safe).join('/');
  if (!PLATFORMS[os] || !arch) return send(res, 404, { error: 'Unknown platform' });
  if (name === '.index-extended' || name === '.index') {
    const t = await index(os, arch);
    return send(res, 200, name === '.index' ? t.split('\n').filter(Boolean).map((l) => l.split(' ').pop()).join('\n') + '\n' : t, 'text/plain');
  }
  try {
    const f = await file(os, arch, name);
    const st = fs.statSync(f);
    res.writeHead(200, { 'Content-Type': 'application/zip', 'Content-Length': st.size, 'Access-Control-Allow-Origin': '*' });
    fs.createReadStream(f).pipe(res);
  } catch (e) { send(res, 404, { error: 'No such core: ' + e.message }); }
}

function addCustom(os, arch, src) {
  if (!PLATFORMS[os]) throw new Error('Unknown platform');
  const d = customDir(os, safe(arch).replace(/^osx/, 'osx')); fs.mkdirSync(d, { recursive: true });
  let base = path.basename(src);
  // A bare .dll / .so becomes the zip the buildbot layout expects.
  if (!base.endsWith('.zip')) {
    const zip = path.join(d, base + '.zip');
    const ps = `Compress-Archive -Force -LiteralPath '${src.replace(/'/g, "''")}' -DestinationPath '${zip.replace(/'/g, "''")}'`;
    if (!tools.WIN) throw new Error('Zip the core first (name_libretro.dll.zip)');
    return tools.run('powershell', ['-NoProfile', '-Command', ps]).then(() => zip);
  }
  fs.copyFileSync(src, path.join(d, base)); return Promise.resolve(path.join(d, base));
}
function removeCustom(os, arch, name) { fs.rmSync(path.join(customDir(safe(os), safe(arch)), safe(name)), { force: true }); }
function customAll() {
  const out = [];
  for (const [os, archs] of Object.entries(PLATFORMS)) for (const a of archs) for (const f of customList(os, a)) out.push({ os, arch: a, name: f });
  return out;
}

// ------------------------------------------------------------- RetroArch on this PC: every core, kept up to date
async function retroarchDir() {
  if (store.get('retroarchDir')) return store.get('retroarchDir');
  for (const p of ['C:\\RetroArch-Win64', 'C:\\RetroArch', path.join(process.env.APPDATA || '', 'RetroArch'),
    'C:\\Program Files\\RetroArch', 'C:\\Program Files (x86)\\Steam\\steamapps\\common\\RetroArch']) if (p && fs.existsSync(path.join(p, 'retroarch.exe'))) return p;
  return null;
}
const job = { running: false, done: 0, total: 0, failed: [], current: '' };
async function installAll(arch = 'x86_64') {
  if (job.running) return job;
  const ra = await retroarchDir();
  const dest = ra ? path.join(ra, 'cores') : path.join(root(), 'windows-cores');
  fs.mkdirSync(dest, { recursive: true });
  const names = (await index('windows', arch)).split('\n').filter(Boolean).map((l) => l.split(' ').pop()).filter((n) => n.endsWith('.dll.zip'));
  Object.assign(job, { running: true, done: 0, total: names.length, failed: [], current: '', dest });
  (async () => {
    for (const n of names) {
      job.current = n;
      try { const z = await file('windows', arch, n); await tools.unzip(z, dest); } catch (e) { job.failed.push(n); }
      job.done++;
    }
    job.running = false; job.current = '';
  })();
  return job;
}

module.exports = { serve, index, addCustom, removeCustom, customAll, installAll, job, retroarchDir, PLATFORMS, root };
