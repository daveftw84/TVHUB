const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('desktop', {
  pickFolder: () => ipcRenderer.invoke('pick-folder'),
  pickFile: (filters) => ipcRenderer.invoke('pick-file', filters),
  openExternal: (url) => ipcRenderer.invoke('open-external', url),
  openPath: (p) => ipcRenderer.invoke('open-path', p),
  gpu: () => ipcRenderer.invoke('gpu'),
  service: (action) => ipcRenderer.invoke('service', action),
  ringClose: () => ipcRenderer.invoke('ring-close'),
});
