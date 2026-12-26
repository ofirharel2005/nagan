// Shows the interface (ui/index.html), fetches the lists from the user's server for it, and plays with mpv.
// Everything in this folder can be replaced by the update button; ../main.js starts the newest copy.
const { app, BrowserWindow, ipcMain, net, protocol, shell, dialog } = require("electron");
const { spawn } = require("child_process");
const crypto = require("crypto"), fs = require("fs"), os = require("os"), path = require("path");

const UA = "HanaganSheli/1.0 (Windows)", HOME = "app://ui/";
let win, mpv;

// A second start (a link, or the icon clicked twice) only wakes the open window. main.js has already marked the downloaded
// copy as "being tried"; unless that is cleared here, the next start takes it for a failed update and deletes it.
if (!app.requestSingleInstanceLock()) { global.hanaganReady(); app.exit(); }
// Links from Watchlist: serieshub://open?... Windows starts the app with the link as an argument.
const linkIn = argv => { const a = argv.find(x => /^serieshub:/i.test(x)); try { return a ? new URL(a).search.slice(1, 2000) : null; } catch { return null; } };
const openLink = q => { if (win && q) win.setFullScreen(true); if (win && q) win.webContents.executeJavaScript(`window.openLink&&openLink(${JSON.stringify(q)})`).catch(() => {}); };
let firstLink = linkIn(process.argv);
if (app.isPackaged) app.setAsDefaultProtocolClient("serieshub");
app.on("second-instance", (e, argv) => { if (win) { if (win.isMinimized()) win.restore(); win.focus(); openLink(linkIn(argv)); } });
// Not marked "secure": logos and posters are often served over plain http.
protocol.registerSchemesAsPrivileged([{ scheme: "app", privileges: { standard: true, supportFetchAPI: true } }]);

async function serve(req) {
  const u = new URL(req.url);
  if (u.pathname === "/")
    return new Response(fs.readFileSync(path.join(__dirname, "ui/index.html")), { headers: { "content-type": "text/html; charset=utf-8" } });
  if (u.pathname !== "/api") return new Response("", { status: 404 });
  const target = u.searchParams.get("u") || "";
  if (!/^https?:\/\//i.test(target)) return new Response("{}", { status: 400 });
  try {
    const r = await net.fetch(target, { headers: { "User-Agent": UA }, signal: AbortSignal.timeout(60000), bypassCustomProtocolHandlers: true });
    return new Response(r.body, { status: r.ok ? 200 : r.status, headers: { "content-type": "application/json; charset=utf-8" } });
  } catch {
    return new Response("{}", { status: 504 });
  }
}

const engine = () => process.platform !== "win32" ? "mpv"
  : app.isPackaged ? path.join(process.resourcesPath, "mpv", "mpv.exe") : path.join(app.getAppPath(), "mpv-win", "mpv.exe");
const scripts = path.join(__dirname, "player").replace("app.asar" + path.sep, "app.asar.unpacked" + path.sep);

// The strength the better-picture button was left at (0: off, 1: the biggest model, 3: the lightest); the player writes the choice into "enhance".
const enhanceFile = () => path.join(app.getPath("userData"), "enhance");
const enhanced = () => { try { return parseInt(fs.readFileSync(enhanceFile(), "utf8"), 10) || 0; } catch { return 0; } };

// Where the opening and the closing credits of an episode are, in seconds: {intro: {start, end}, credits: {start, end, scene}},
// each only when known. The two sites are filled in by viewers. scene: something more is shown after the credits.
async function findIntro(i) {
  if (!i || !(i.season > 0) || !(i.episode > 0)) return null;
  const at = `&season=${+i.season}&episode=${+i.episode}`, places = [], out = {};
  if (/^tt\d+$/.test(i.imdb || "")) places.push(`https://api.theintrodb.org/v4/media?imdb_id=${i.imdb}${at}`, `https://api.introdb.app/segments?imdb_id=${i.imdb}${at}`);
  if (+i.tmdb > 0) places.push(`https://api.theintrodb.org/v4/media?tmdb_id=${+i.tmdb}${at}`);
  for (const u of places) try {
    if (out.intro && out.credits) break;
    const r = await net.fetch(u, { headers: { "User-Agent": UA }, signal: AbortSignal.timeout(8000) });
    if (!r.ok) continue;
    const d = await r.json(), sure = s => s && (s.confidence ?? 1) >= 0.7;
    const a = [].concat(d.intro || []).find(s => sure(s) && s.end_ms > (s.start_ms || 0));
    if (a && !out.intro) out.intro = { start: (a.start_ms || 0) / 1000, end: a.end_ms / 1000 };
    const c = [].concat(d.credits || d.outro || []).filter(s => sure(s) && s.start_ms > 0).pop();
    if (c && !out.credits) out.credits = { start: c.start_ms / 1000, end: [].concat(d.preview || []).length ? 0 : (c.end_ms || 0) / 1000, scene: [].concat(d.post_credits || []).length > 0 };
  } catch { /* the next site */ }
  return out.intro || out.credits ? out : null;
}

function play(json) {
  const req = JSON.parse(json);
  if (mpv) { mpv.replaced = true; mpv.kill(); } // many subscriptions allow one stream at a time
  // mpv runs inside this folder with relative names, so a Hebrew Windows user name cannot break a path.
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "hanagan-"));
  const line = s => String(s).replace(/[\r\n]+/g, " ");
  fs.writeFileSync(path.join(dir, "items.json"), JSON.stringify({ ...req, exe: engine(), enhance: enhanced() }));
  fs.writeFileSync(path.join(dir, "list.m3u"), "#EXTM3U\n" + req.items.map(i => `#EXTINF:-1,${line(i.title)}\n${line(i.urls[0])}\n`).join(""));
  for (const f of ["hanagan.lua", "controls.lua", "input.conf", "black.png", "ai.glsl", "ai-big.glsl", "anime.glsl", "anime-big.glsl", "clear.glsl"]) fs.copyFileSync(path.join(scripts, f), path.join(dir, f));
  const p = mpv = spawn(engine(), ["--no-config", "--ytdl=no", "--script=hanagan.lua", "--script=controls.lua", "--osc=no", "--osd-bar=no", "--input-conf=input.conf",
    "--playlist=list.m3u", `--playlist-start=${req.index}`, "--fullscreen", "--force-window=immediate", "--hwdec=auto-safe", "--vo=gpu-next,gpu,",
    `--user-agent=${UA}`, "--network-timeout=20", "--cache=yes", "--demuxer-max-bytes=150MiB", "--sub-auto=no", "--sub-font-size=38", "--sub-border-size=3",
    "--title=${media-title}", "--idle=yes", "--image-display-duration=inf", `--keep-open=${req.live ? "always" : "no"}`,
    ...(process.env.HANAGAN_MPV_ARGS || "").split(" ").filter(Boolean)], { cwd: dir, stdio: "ignore" });
  // The player writes the number of the episode it opened into "want"; the answer goes to intro-<number>.json.
  const asked = new Set(), ask = setInterval(() => {
    let n;
    try { n = parseInt(fs.readFileSync(path.join(dir, "want"), "utf8"), 10); } catch { return; }
    if (!req.items[n] || asked.has(n)) return;
    asked.add(n);
    findIntro(req.items[n]).then(s => { if (s) fs.writeFileSync(path.join(dir, `intro-${n}.json`), JSON.stringify(s)); }).catch(() => {});
  }, 500);
  let over = false;
  const end = err => {
    if (over) return;
    over = true;
    clearInterval(ask);
    try { fs.writeFileSync(enhanceFile(), String(parseInt(fs.readFileSync(path.join(dir, "enhance"), "utf8"), 10) || 0)); } catch { /* not touched this time */ }
    if (mpv === p) mpv = null;
    try {
      const r = fs.readFileSync(path.join(dir, "result.json"), "utf8");
      if (win) win.webContents.executeJavaScript(`onPlayed(${JSON.stringify(r)})`).catch(() => {});
    } catch { /* closed before anything played */ }
    fs.rm(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 }, () => {});
    if (err && win) dialog.showErrorBox("הנגן שלי", "חלון הניגון לא נפתח. ייתכן שהאנטי-וירוס חסם אותו. נסה להתקין מחדש.");
    if (win && !p.replaced) win.focus();
  };
  p.on("error", end);
  p.on("exit", () => end());
}

const SOURCE = process.env.HANAGAN_SOURCE || "https://raw.githubusercontent.com/ofirharel2005/nagan/";
async function update(url, sha256) {
  try {
    if (!url.startsWith(SOURCE)) throw new Error("address");
    const r = await net.fetch(url, { signal: AbortSignal.timeout(120000) });
    if (!r.ok) throw new Error("status");
    const data = Buffer.from(await r.arrayBuffer());
    if (crypto.createHash("sha256").update(data).digest("hex") !== sha256) throw new Error("checksum");
    const bundle = JSON.parse(data), root = path.join(app.getPath("userData"), "code");
    const dir = path.join(root, String(+bundle.version)), temp = dir + ".new";
    fs.rmSync(temp, { recursive: true, force: true });
    for (const [name, text] of Object.entries(bundle.files)) {
      const f = path.join(temp, name);
      if (!f.startsWith(temp + path.sep)) throw new Error("name");
      fs.mkdirSync(path.dirname(f), { recursive: true });
      fs.writeFileSync(f, Buffer.from(text, "base64"));
    }
    fs.rmSync(dir, { recursive: true, force: true });
    fs.renameSync(temp, dir);
    if (mpv) mpv.kill();
    app.relaunch();
    app.exit();
  } catch {
    if (win) win.webContents.executeJavaScript("onUpdate('error')").catch(() => {});
  }
}

app.whenReady().then(() => {
  protocol.handle("app", serve);
  win = new BrowserWindow({
    width: 1240, height: 800, minWidth: 380, minHeight: 500, backgroundColor: "#0e1719", title: "הנגן שלי", autoHideMenuBar: true,
    webPreferences: { preload: path.join(__dirname, "preload.js"), contextIsolation: true, sandbox: true }
  });
  win.webContents.setUserAgent(UA);
  win.removeMenu();
  win.webContents.setWindowOpenHandler(({ url }) => { if (/^https?:/.test(url)) shell.openExternal(url); return { action: "deny" }; });
  win.webContents.on("will-navigate", e => e.preventDefault());
  // Back with nowhere left to go (the home screen) leaves the full screen a link opened.
  const back = () => win.webContents.executeJavaScript("goBack()").then(went => { if (went === false && win && win.isFullScreen()) win.setFullScreen(false); }).catch(() => {});
  win.webContents.on("before-input-event", (e, i) => {
    if (i.type !== "keyDown") return;
    if (i.key === "Escape") { e.preventDefault(); back(); }
    if (i.key === "F11") win.setFullScreen(!win.isFullScreen());
  });
  win.on("app-command", (e, c) => { if (c === "browser-backward") back(); });
  win.on("closed", () => { win = null; if (mpv) mpv.kill(); app.quit(); });
  ipcMain.on("play", (e, json) => { if (e.sender === win.webContents) play(json); });
  ipcMain.on("about", e => { e.returnValue = JSON.stringify({ platform: "windows", app: +app.getVersion().split(".")[0] }); });
  ipcMain.on("ready", () => { global.hanaganReady(); openLink(firstLink); firstLink = null; });
  ipcMain.on("update", (e, url, sha256) => { if (e.sender === win.webContents) update(url, sha256); });
  win.loadURL(HOME);
});
