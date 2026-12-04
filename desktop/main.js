// TV Hub for Windows: the window, the tray icon, and the hub that serves every TV Hub at home.
const { app, BrowserWindow, Tray, Menu, shell, safeStorage, nativeImage, dialog, ipcMain } = require('electron');
const path = require('path');
const fs = require('fs');
const store = require('./hub/store');

// NVIDIA RTX Video Super Resolution / AMD Video Upscale work on Chromium's hardware video path: keep it on.
app.commandLine.appendSwitch('enable-features', 'D3D11VideoDecoder,PlatformHEVCDecoderSupport');
app.commandLine.appendSwitch('ignore-gpu-blocklist');

if (!app.requestSingleInstanceLock()) { app.quit(); }
let win = null, tray = null, quitting = false;

function res(...p) { return app.isPackaged ? path.join(process.resourcesPath, ...p) : path.join(__dirname, '..', ...p); }

function openWindow() {
  if (win) { win.show(); win.focus(); return; }
  win = new BrowserWindow({
    width: 1400, height: 880, minWidth: 900, minHeight: 600, backgroundColor: '#0b0d12', title: 'TV Hub', autoHideMenuBar: true,
    icon: path.join(__dirname, 'ui', 'icon.png'),
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, sandbox: true, webSecurity: true },
  });
  win.loadURL(`http://127.0.0.1:${store.get('port', 8793)}/ui/index.html#${store.get('adminToken')}`);
  win.webContents.setWindowOpenHandler(({ url }) => { shell.openExternal(url); return { action: 'deny' }; });
  win.on('close', (e) => { if (!quitting && store.get('keepRunning', true)) { e.preventDefault(); win.hide(); } });
  win.on('closed', () => { win = null; });
}

app.on('second-instance', openWindow);
// The hub runs inside this app, unless it's installed as a Windows service (then this app is just the window).
let ownHub = false, agent = null;
function startHub() {
  if (ownHub) return;
  require('./hub/server').start({
    uiDir: path.join(__dirname, 'ui'), webDir: res('web'), serverDir: res('server'),
    catalog: path.join(__dirname, 'settings_catalog.json'), version: app.getVersion(),
  });
  ownHub = true;
}
function stopHub() { if (ownHub) { require('./hub/server').stop(); ownHub = false; } }
async function serviceUp(tries = 1) {
  for (let i = 0; i < tries; i++) {
    try { const r = await fetch(`http://127.0.0.1:${store.get('port', 8793)}/health`, { signal: AbortSignal.timeout(1500) }); if (r.ok && (await r.json()).service) return true; } catch (_) {}
    if (i < tries - 1) await new Promise((r) => setTimeout(r, 1000));
  }
  return false;
}
// Lets the service open things on your desktop (Steam), which a service can't do itself.
function startAgent() {
  if (agent) return;
  agent = require('http').createServer((req, resp) => {
    if (req.headers['x-admin'] !== store.get('adminToken') || req.url !== '/open') { resp.writeHead(403); return resp.end(); }
    let b = ''; req.on('data', (d) => (b += d)); req.on('end', () => {
      if (/^(steam|https?):/.test(b)) shell.openExternal(b);
      resp.writeHead(200); resp.end('ok');
    });
  }).listen(+store.get('port', 8793) + 1, '127.0.0.1');
  agent.on('error', () => {});
}

app.whenReady().then(async () => {
  const dataDir = path.join(app.getPath('userData'), 'hub');
  const service = require('./hub/service');
  const safe = safeStorage.isEncryptionAvailable()
    ? { enc: (s) => safeStorage.encryptString(s).toString('base64'), dec: (s) => safeStorage.decryptString(Buffer.from(s, 'base64')) }
    : null;
  store.init(dataDir, safe);
  if (service.hasLocalKey(dataDir)) store.init(dataDir, service.fileCrypt());   // secrets the service can read too
  store.raw.version = app.getVersion();
  if (await serviceUp(store.get('serviceMode') ? 20 : 1)) startAgent(); else startHub();
  app.setLoginItemSettings({ openAtLogin: store.get('startWithWindows', true), args: ['--hidden'] });
  tray = new Tray(nativeImage.createFromPath(path.join(__dirname, 'ui', 'icon.png')).resize({ width: 16, height: 16 }));
  tray.setToolTip(ownHub ? 'TV Hub: serving your TVs' : 'TV Hub: the Windows service is serving your TVs');
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: 'Open TV Hub', click: openWindow },
    { label: 'Data folder', click: () => shell.openPath(store.root) },
    { type: 'separator' },
    { label: 'Quit (TVs lose the PC hub)', click: () => { quitting = true; app.quit(); } },
  ]));
  tray.on('click', openWindow);
  if (!process.argv.includes('--hidden')) openWindow();
});

// ---- Ring: when someone rings, pause what's playing on this PC and pop up the camera on top of everything.
let ringWin = null, ringPaused = [];
const PORT = () => +store.get('port', 8793);
function mediaScript(action, ids) {
  // Windows' media controls (the volume flyout's player): pauses Spotify, browsers, Netflix, VLC... and resumes them.
  return `Add-Type -AssemblyName System.Runtime.WindowsRuntime
$asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | ? { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation\`1' })[0]
function Await($op, $t) { $task = $asTask.MakeGenericMethod($t).Invoke($null, @($op)); $task.Wait(-1) | Out-Null; $task.Result }
[Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager,Windows.Media.Control,ContentType=WindowsRuntime] | Out-Null
$m = Await ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager])
$ids = @(${(ids || []).map((i) => `'${String(i).replace(/'/g, "''")}'`).join(',')})
foreach ($s in $m.GetSessions()) {
  ${action === 'pause'
    ? `if ($s.GetPlaybackInfo().PlaybackStatus -eq 'Playing') { Await ($s.TryPauseAsync()) ([bool]) | Out-Null; Write-Output $s.SourceAppUserModelId }`
    : `if ($ids -contains $s.SourceAppUserModelId) { Await ($s.TryPlayAsync()) ([bool]) | Out-Null }`}
}`;
}
function windowsMedia(action, ids) {
  if (process.platform !== 'win32') return Promise.resolve([]);
  return new Promise((resolve) => {
    const enc = Buffer.from(mediaScript(action, ids), 'utf16le').toString('base64');
    const ps = require('child_process').spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-EncodedCommand', enc], { windowsHide: true });
    let out = ''; ps.stdout.on('data', (d) => (out += d)); ps.on('error', () => resolve([])); ps.on('close', () => resolve(out.split(/\r?\n/).map((x) => x.trim()).filter(Boolean)));
  });
}
async function ringOpen(ev) {
  if (!store.get('ringPc', true)) return;
  // TV Hub's own window first, then every other player on the PC.
  if (win) win.webContents.executeJavaScript('document.querySelectorAll("video,audio").forEach(v=>{if(!v.paused){v.pause();v.dataset.ringPaused=1}})').catch(() => {});
  const paused = await windowsMedia('pause');
  ringPaused = [...new Set([...ringPaused, ...paused])];
  const url = `http://127.0.0.1:${PORT()}/ui/ring.html?cam=${encodeURIComponent(ev.cameraId)}&name=${encodeURIComponent(ev.camera)}&kind=${ev.kind}#${store.get('adminToken')}`;
  if (ringWin) { ringWin.loadURL(url); ringWin.show(); ringWin.focus(); return; }
  ringWin = new BrowserWindow({ width: 960, height: 600, alwaysOnTop: true, backgroundColor: '#000', title: 'Front door', autoHideMenuBar: true,
    icon: path.join(__dirname, 'ui', 'icon.png'), webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, sandbox: true } });
  ringWin.setAlwaysOnTop(true, 'screen-saver');
  ringWin.loadURL(url);
  ringWin.on('closed', async () => {
    ringWin = null;
    if (!store.get('ringResume', true)) { ringPaused = []; return; }
    const ids = ringPaused; ringPaused = [];
    await windowsMedia('play', ids);
    if (win) win.webContents.executeJavaScript('document.querySelectorAll("video,audio").forEach(v=>{if(v.dataset.ringPaused){delete v.dataset.ringPaused;v.play()}})').catch(() => {});
  });
}
ipcMain.handle('ring-close', () => { if (ringWin) ringWin.close(); });
async function ringWatch() {
  let after = 0;
  for (;;) {
    try {
      const r = await fetch(`http://127.0.0.1:${PORT()}/api/ring/events?after=${after}&wait=25`, { headers: { 'X-Admin': store.get('adminToken') }, signal: AbortSignal.timeout(35000) });
      const o = await r.json();
      if (after === 0) { after = o.latest || 0; continue; }   // only rings from now on
      after = o.latest || after;
      const ev = (o.events || [])[o.events.length - 1];
      if (ev) ringOpen(ev);
    } catch (_) { await new Promise((r) => setTimeout(r, 5000)); }
  }
}
app.whenReady().then(() => setTimeout(ringWatch, 4000));

ipcMain.handle('pick-folder', async () => {
  const r = await dialog.showOpenDialog(win, { properties: ['openDirectory'] });
  return r.canceled ? null : r.filePaths[0];
});
ipcMain.handle('pick-file', async (_e, filters) => {
  const r = await dialog.showOpenDialog(win, { properties: ['openFile'], filters: filters || [] });
  return r.canceled ? null : r.filePaths[0];
});
ipcMain.handle('service', async (_e, action) => {
  const service = require('./hub/service');
  if (action === 'install') {
    const script = path.join(__dirname, 'hub', 'standalone.js');
    stopHub();
    try {
      await service.install({ execPath: process.execPath, script, res: app.isPackaged ? process.resourcesPath : path.join(__dirname, '..') });
      if (!(await serviceUp(25))) throw new Error('The service didn\'t start; see its logs in the data folder (service\\logs).');
      startAgent();
    } catch (e) { startHub(); throw e; }
  } else if (action === 'uninstall') {
    await service.uninstall();
    startHub();
    if (agent) { agent.close(); agent = null; }
  }
  return { ...(await service.status()), ownHub };
});
ipcMain.handle('open-external', (_e, url) => shell.openExternal(url));
ipcMain.handle('open-path', (_e, p) => shell.openPath(p));
ipcMain.handle('gpu', async () => { try { const i = await app.getGPUInfo('complete'); return (i.gpuDevice || []).map((g) => g.deviceString || g.description || g.vendorId).filter(Boolean); } catch (_) { return []; } });

app.on('window-all-closed', (e) => { if (!quitting && store.get('keepRunning', true)) e.preventDefault(); else app.quit(); });
app.on('before-quit', () => { quitting = true; stopHub(); });
