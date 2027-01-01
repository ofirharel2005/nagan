const { contextBridge, ipcRenderer } = require("electron");
contextBridge.exposeInMainWorld("Native", {
  source: process.env.HANAGAN_SOURCE, // for tests only
  play: json => ipcRenderer.send("play", String(json)),
  about: () => ipcRenderer.sendSync("about"),
  ready: () => ipcRenderer.send("ready"),
  update: (kind, url, sha256) => ipcRenderer.send("update", String(url), String(sha256), kind === "code-later"),
  quiet: true // it can bring a version without starting again
});

// The window's buttons. They are here and not in the page, so they are there on every page, also when one fails to load.
let box, full = false;
const SHAPES = { close: "M1 1 11 11M11 1 1 11", max: "M1.5 1.5h9v9h-9z", min: "M1 6h10" }, NAMES = { close: "סגירה", max: "הגדלה", min: "מזעור" };
function windowButtons() {
  if (!document.body || box && box.isConnected) return;
  box = document.createElement("div");
  box.style.cssText = "position:fixed;top:0;left:0;right:0;height:0;z-index:2147483000;direction:ltr;display:" + (full ? "none" : "block");
  const drag = document.createElement("div");
  drag.style.cssText = "position:absolute;top:0;left:132px;right:0;height:12px;-webkit-app-region:drag";
  box.append(drag);
  Object.keys(SHAPES).forEach((what, n) => {
    const b = document.createElement("button"), svg = document.createElementNS("http://www.w3.org/2000/svg", "svg"), path = document.createElementNS("http://www.w3.org/2000/svg", "path");
    b.type = "button"; b.tabIndex = -1; b.className = "nudge"; b.title = NAMES[what]; b.setAttribute("aria-label", NAMES[what]);
    b.style.cssText = `all:unset;position:absolute;top:0;left:${n * 42}px;width:42px;height:32px;display:grid;place-items:center;cursor:default;color:#fff;-webkit-app-region:no-drag`;
    svg.setAttribute("viewBox", "0 0 12 12"); svg.style.cssText = "width:12px;height:12px;fill:none;stroke:currentColor;stroke-width:1.1;filter:drop-shadow(0 0 2px rgba(0,0,0,.8))";
    path.setAttribute("d", SHAPES[what]); svg.append(path); b.append(svg);
    b.onpointerenter = () => { b.style.background = what === "close" ? "#e81123" : "rgba(255,255,255,.16)"; };
    b.onpointerleave = () => { b.style.background = "none"; };
    b.onclick = () => ipcRenderer.send("window", what);
    box.append(b);
  });
  document.body.append(box);
}
addEventListener("DOMContentLoaded", windowButtons);
setInterval(windowButtons, 1000);
ipcRenderer.on("full", (e, on) => { full = on; if (box) box.style.display = on ? "none" : "block"; });
