// Helper programs TV Hub for Windows uses, downloaded the first time they're needed into the data folder:
// ffmpeg (bundled), whisper.cpp (speech to text), Piper (AI voices), Real-ESRGAN and RIFE (AI upscaling and
// frame generation, any GPU through Vulkan).
const fs = require('fs');
const path = require('path');
const { spawn, execFile } = require('child_process');
const store = require('./store');

const WIN = process.platform === 'win32';
const EXE = WIN ? '.exe' : '';

function ffmpeg() {
  try { const p = require('ffmpeg-static'); if (p && fs.existsSync(p.replace('app.asar', 'app.asar.unpacked'))) return p.replace('app.asar', 'app.asar.unpacked'); } catch (_) {}
  return 'ffmpeg';
}
function ffprobe() {
  try { const p = require('ffprobe-static').path; if (p && fs.existsSync(p.replace('app.asar', 'app.asar.unpacked'))) return p.replace('app.asar', 'app.asar.unpacked'); } catch (_) {}
  return 'ffprobe';
}

/** Runs a program; resolves with stdout, rejects with the end of stderr. */
function run(cmd, args, opts = {}) {
  return new Promise((resolve, reject) => {
    const p = spawn(cmd, args, { windowsHide: true, ...opts });
    let out = '', err = '';
    p.stdout && p.stdout.on('data', (d) => { out += d; if (opts.onOut) opts.onOut(String(d)); });
    p.stderr && p.stderr.on('data', (d) => { err = (err + d).slice(-4000); if (opts.onErr) opts.onErr(String(d)); });
    if (opts.input !== undefined) { p.stdin.write(opts.input); p.stdin.end(); }
    if (opts.signal) opts.signal.onabort = () => p.kill();
    p.on('error', reject);
    p.on('close', (c) => c === 0 ? resolve(out) : reject(new Error(`${path.basename(cmd)} failed (${c}): ${err.trim().split('\n').slice(-3).join(' ')}`)));
  });
}

async function download(url, dest, onProgress) {
  const r = await fetch(url, { redirect: 'follow', headers: { 'User-Agent': 'TVHub-Windows' } });
  if (!r.ok) throw new Error(`Download failed (${r.status}): ${url}`);
  const total = +r.headers.get('content-length') || 0;
  fs.mkdirSync(path.dirname(dest), { recursive: true });
  const part = dest + '.part';
  const f = fs.createWriteStream(part);
  let got = 0;
  for await (const chunk of r.body) { f.write(chunk); got += chunk.length; if (onProgress && total) onProgress(got / total); }
  await new Promise((res) => f.end(res));
  fs.renameSync(part, dest);
  return dest;
}

async function unzip(zip, to) {
  fs.mkdirSync(to, { recursive: true });
  if (WIN) await run('powershell.exe', ['-NoProfile', '-Command', `Expand-Archive -LiteralPath '${zip}' -DestinationPath '${to}' -Force`]);
  else await run('unzip', ['-o', '-q', zip, '-d', to]);
}

function find(dir, names) {
  if (!fs.existsSync(dir)) return null;
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) { const f = find(p, names); if (f) return f; }
    else if (names.includes(e.name.toLowerCase())) return p;
  }
  return null;
}

/** The latest release asset of a GitHub project whose name matches. */
async function githubAsset(repo, re) {
  const r = await fetch(`https://api.github.com/repos/${repo}/releases/latest`, { headers: { 'User-Agent': 'TVHub-Windows', Accept: 'application/vnd.github+json' } });
  if (!r.ok) throw new Error(`GitHub (${repo}) said ${r.status}`);
  const rel = await r.json();
  const a = (rel.assets || []).find((x) => re.test(x.name));
  if (!a) throw new Error(`No download for this PC in ${repo} ${rel.tag_name}`);
  return a.browser_download_url;
}

const TOOLS = {
  whisper: { repo: 'ggml-org/whisper.cpp', asset: /whisper-bin-x64\.zip$/i, exe: ['whisper-cli.exe', 'main.exe', 'whisper-cli'] },
  piper: { repo: 'rhasspy/piper', asset: /piper_windows_amd64\.zip$/i, exe: ['piper.exe', 'piper'] },
  realesrgan: { repo: 'xinntao/Real-ESRGAN-ncnn-vulkan', asset: /windows\.zip$/i, exe: ['realesrgan-ncnn-vulkan.exe'],
    fallback: 'https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesrgan-ncnn-vulkan-20220424-windows.zip' },
  rife: { repo: 'nihui/rife-ncnn-vulkan', asset: /windows\.zip$/i, exe: ['rife-ncnn-vulkan.exe'] },
};
const busy = {};

/** Path of a helper program, downloading it once. */
async function tool(name, onProgress) {
  const t = TOOLS[name];
  const dir = store.dir('tools', name);
  const have = find(dir, t.exe);
  if (have) return have;
  if (!busy[name]) busy[name] = (async () => {
    let url;
    try { url = await githubAsset(t.repo, t.asset); } catch (e) { if (!t.fallback) throw e; url = t.fallback; }
    const zip = await download(url, path.join(dir, 'download.zip'), onProgress);
    await unzip(zip, dir);
    fs.rmSync(zip, { force: true });
    const exe = find(dir, t.exe);
    if (!exe) throw new Error(`${name}: program not found in the download`);
    return exe;
  })().finally(() => { delete busy[name]; });
  return busy[name];
}

/** A file from the internet kept in the data folder (AI models, voices). */
async function asset(sub, name, url, onProgress) {
  const p = path.join(store.dir('models', sub), name);
  if (fs.existsSync(p)) return p;
  return download(url, p, onProgress);
}

async function durationOf(file) {
  const out = await run(ffprobe(), ['-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', file]);
  return parseFloat(out.trim()) || 0;
}

module.exports = { ffmpeg, ffprobe, run, download, unzip, tool, asset, durationOf, githubAsset, WIN, EXE };
