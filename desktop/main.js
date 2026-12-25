const { app, BrowserWindow, ipcMain, clipboard, shell, Notification, nativeImage, dialog } = require('electron');
const path = require('path');
const fs = require('fs');
const engine = require('./engine');

let win;
if (!app.requestSingleInstanceLock()) app.quit();
app.on('second-instance', () => { if (win) { if (win.isMinimized()) win.restore(); win.focus(); } });

function createWindow() {
  win = new BrowserWindow({
    width: 1100, height: 820, minWidth: 380, minHeight: 600,
    backgroundColor: '#140B22', title: 'TubeNest', autoHideMenuBar: true,
    icon: path.join(__dirname, 'build', 'icon.png'),
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: false, nodeIntegration: false, sandbox: false },
  });
  win.setMenuBarVisibility(false);
  win.loadFile(path.join(__dirname, 'web', 'index.html'));
  // Links open in the normal browser, never inside the app.
  win.webContents.setWindowOpenHandler(({ url }) => { shell.openExternal(url); return { action: 'deny' }; });
  win.webContents.on('will-navigate', (e, url) => { if (!url.startsWith('file:')) { e.preventDefault(); shell.openExternal(url); } });
}

engine.E.listener = ev => {
  if (ev.type === 'done-note') {
    if (Notification.isSupported()) new Notification({ title: ev.kind === 'audio' ? 'Audio saved' : 'Video saved', body: ev.title.slice(0, 90) }).show();
    return;
  }
  if (win && !win.isDestroyed()) win.webContents.send('ev', ev);
  if (win && ev.type === 'job') {
    const n = engine.activeCount();
    const running = engine.E.jobs.filter(j => j.status === 'running');
    win.setProgressBar(n ? (running.length ? running.reduce((a, j) => a + j.progress, 0) / running.length / 100 : 2) : -1);
  }
};

const sync = (name, fn) => ipcMain.on(name, (e, ...a) => { try { e.returnValue = fn(...a); } catch (err) { e.returnValue = null; } });
sync('engine', () => JSON.stringify(engine.engineState()));
sync('updateEngine', () => { engine.updateEngine(); return true; });
sync('probe', (id, url, pl) => { engine.probe(id, url, pl); return true; });
sync('search', (id, url, a, b) => { engine.search(id, url, a, b); return true; });
sync('notes', (id, url) => { engine.notes(id, url); return true; });
sync('copy', (t) => { clipboard.writeText(String(t || '')); return true; });
sync('enqueue', spec => engine.enqueue(JSON.parse(spec)));
sync('cancel', id => { engine.cancel(id); return true; });
sync('clearFinished', () => { engine.clearFinished(); return true; });
sync('jobs', () => JSON.stringify(engine.E.jobs.map(engine.toJson)));
sync('library', () => JSON.stringify(engine.library()));
sync('forget', id => { engine.forget(id); return true; });
sync('clipboard', () => clipboard.readText());
sync('version', () => app.getVersion());
sync('platform', () => 'desktop');
sync('folders', () => JSON.stringify({ video: engine.outDir('video'), audio: engine.outDir('audio') }));
sync('openFolder', kind => { const d = engine.outDir(kind || 'video'); fs.mkdirSync(d, { recursive: true }); shell.openPath(d); return true; });
sync('clouds', () => JSON.stringify({ found: engine.cloudFolders(), saveTo: engine.saveTo().kind }));
sync('setSaveTo', kind => {
  const found = engine.cloudFolders();
  if (kind === 'gdrive' || kind === 'onedrive') {
    if (!found[kind]) return 'missing';
  }
  if (kind === 'custom' && !engine.state().saveFolder) return 'cancel';
  engine.setState('saveTo', kind);
  return 'ok';
});
sync('open', uri => { shell.openPath(uri); return true; });
sync('share', uri => { shell.showItemInFolder(uri); return true; });
sync('openUrl', url => { if (/^https?:/.test(url)) shell.openExternal(url); return true; });
sync('exists', uri => fs.existsSync(uri));
// The folder window must not be opened from a "sync" call (it can freeze on Windows), so this one is async.
ipcMain.handle('pickFolder', async () => {
  const found = engine.cloudFolders();
  const start = found.gdrive || engine.outDir('video');
  const r = await dialog.showOpenDialog(win, { title: 'Choose where TubeNest saves videos', defaultPath: start, properties: ['openDirectory', 'createDirectory', 'promptToCreate'] });
  if (r.canceled || !r.filePaths || !r.filePaths[0]) return 'cancel';
  engine.setState('saveFolder', r.filePaths[0]);
  engine.setState('saveTo', 'custom');
  return 'ok';
});
ipcMain.handle('deleteItem', async (e, id) => {
  const item = engine.library().find(x => x.id === id);
  let ok = true;
  for (const f of (item && item.files) || []) { try { if (fs.existsSync(f.uri)) await shell.trashItem(f.uri); } catch (err) { ok = false; } }
  engine.forget(id);
  return ok;
});

app.whenReady().then(() => { createWindow(); engine.start(); });
app.on('window-all-closed', () => app.quit());
app.on('activate', () => { if (BrowserWindow.getAllWindows().length === 0) createWindow(); });
