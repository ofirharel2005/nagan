const { contextBridge, ipcRenderer } = require("electron");
contextBridge.exposeInMainWorld("Native", {
  source: process.env.HANAGAN_SOURCE, // for tests only
  play: json => ipcRenderer.send("play", String(json)),
  about: () => ipcRenderer.sendSync("about"),
  ready: () => ipcRenderer.send("ready"),
  update: (kind, url, sha256) => ipcRenderer.send("update", String(url), String(sha256))
});
