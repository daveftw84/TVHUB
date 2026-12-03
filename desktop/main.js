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
