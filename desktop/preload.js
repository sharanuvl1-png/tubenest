// Gives the shared TubeNest screen (index.html) the same "TN" bridge the Android app has.
const { ipcRenderer } = require('electron');
const s = (n) => (...a) => ipcRenderer.sendSync(n, ...a);
window.TN = {
  engine: s('engine'), updateEngine: s('updateEngine'), probe: s('probe'), search: s('search'), notes: s('notes'), copy: s('copy'), enqueue: s('enqueue'),
  cancel: s('cancel'), clearFinished: s('clearFinished'), jobs: s('jobs'), library: s('library'),
  forget: s('forget'), clipboard: s('clipboard'), version: s('version'), platform: s('platform'),
  folders: s('folders'), openFolder: s('openFolder'), open: s('open'), share: s('share'),
  openUrl: s('openUrl'), clouds: s('clouds'), pickFolder: () => ipcRenderer.invoke('pickFolder'), setSaveTo: s('setSaveTo'), exists: s('exists'), toast: () => {},
  // Moving to the Recycle Bin is async on the laptop; the screen refreshes when it finishes.
  deleteItem: (id) => { ipcRenderer.invoke('deleteItem', id).then(() => window.tnLibChanged && window.tnLibChanged()); return true; },
};
ipcRenderer.on('ev', (e, ev) => { if (window.tnEvent) window.tnEvent(ev); });
