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
app.whenReady().then(() => {
  const crypt = safeStorage.isEncryptionAvailable()
    ? { enc: (s) => safeStorage.encryptString(s).toString('base64'), dec: (s) => safeStorage.decryptString(Buffer.from(s, 'base64')) }
    : null;
  store.init(path.join(app.getPath('userData'), 'hub'), crypt);
  store.raw.version = app.getVersion();
  require('./hub/server').start({
    uiDir: path.join(__dirname, 'ui'), webDir: res('web'), serverDir: res('server'),
    catalog: path.join(__dirname, 'settings_catalog.json'), version: app.getVersion(),
  });
  app.setLoginItemSettings({ openAtLogin: store.get('startWithWindows', true), args: ['--hidden'] });
  tray = new Tray(nativeImage.createFromPath(path.join(__dirname, 'ui', 'icon.png')).resize({ width: 16, height: 16 }));
  tray.setToolTip('TV Hub: serving your TVs');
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
ipcMain.handle('open-external', (_e, url) => shell.openExternal(url));
ipcMain.handle('open-path', (_e, p) => shell.openPath(p));
ipcMain.handle('gpu', async () => { try { const i = await app.getGPUInfo('complete'); return (i.gpuDevice || []).map((g) => g.deviceString || g.description || g.vendorId).filter(Boolean); } catch (_) { return []; } });

app.on('window-all-closed', (e) => { if (!quitting && store.get('keepRunning', true)) e.preventDefault(); else app.quit(); });
app.on('before-quit', () => { quitting = true; require('./hub/server').stop(); });
