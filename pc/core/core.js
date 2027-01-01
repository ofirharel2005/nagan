// Shows the interface (ui/index.html), fetches the lists from the user's server for it, and plays with mpv.
// Everything in this folder can be replaced by the update button; ../main.js starts the newest copy.
const { app, BrowserWindow, ipcMain, net, protocol, shell, dialog, nativeImage } = require("electron");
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

// The sites do not always agree, and one of them can be a minute off. A time that more sites give wins (by: the edge that counts,
// near: how many seconds still count as the same). Then the one for a copy of exactly this length (r = 0). Then, for the credits,
// the latest, so that nothing of the story is cut, and for the opening the surest site. late: seconds to add when no other site agrees.
function chooseTime(all, by, near) {
  const votes = t => new Set(all.filter(o => Math.abs(o[by] - t[by]) <= near).map(o => o.site)).size;
  const best = all.map(t => ({ ...t, votes: votes(t) })).sort((a, b) => b.votes - a.votes || (b.r === 0) - (a.r === 0)
    || (by === "start" ? b.start + (b.late || 0) - a.start - (a.late || 0) : a.r - b.r))[0];
  if (best && best.votes < 2) best.start += best.late || 0;
  return best;
}

// Where the opening and the closing credits of an episode are, in seconds: {intro: {start, end}, credits: {start, end, scene}, from}.
// Five free sites, filled in by viewers, are asked at once; tell() is called again after every answer (see choose). dur: the length
// of this copy of the episode. scene: something more is shown after the credits, or the times are for a copy of another length.
function findTimes(i, dur, tell) {
  if (!i || !(i.season > 0) || !(i.episode > 0)) return;
  const at = `&season=${+i.season}&episode=${+i.episode}`, got = { intro: [], credits: [] };
  const offer = (kind, r, site, value) => {
    if (!value) return;
    got[kind].push({ ...value, r, site });
    const a = chooseTime(got.intro, "end", 5), c = chooseTime(got.credits, "start", 8);
    const name = t => t && (t.votes > 1 ? t.votes + " מאגרים" : t.site);
    tell({ intro: a, credits: c, from: { intro: name(a), credits: name(c) } });
  };
  const ask = async (u, use) => {
    try {
      const r = await net.fetch(u, { headers: { "User-Agent": UA }, signal: AbortSignal.timeout(10000) });
      if (r.ok) use(await r.json());
    } catch { /* this site has no answer */ }
  };
  const list = v => [].concat(v || []), sure = s => s && (s.confidence ?? 1) >= 0.7;
  const read = (r, site) => d => {
    const p = d.segments || d, a = list(p.intro).find(s => sure(s) && s.end_ms > (s.start_ms || 0));
    const c = list(p.credits || p.outro).filter(s => sure(s) && s.start_ms > 0).pop();
    offer("intro", r, site, a && { start: (a.start_ms || 0) / 1000, end: a.end_ms / 1000 });
    offer("credits", r, site, c && { start: c.start_ms / 1000, end: list(p.preview).length ? 0 : (c.end_ms || 0) / 1000, scene: list(p.post_credits).length > 0 });
  };
  if (/^tt\d+$/.test(i.imdb || "")) {
    ask(`https://api.theintrodb.org/v4/media?imdb_id=${i.imdb}${at}&duration_ms=${Math.round(dur * 1000)}`, read(1, "TheIntroDB"));
    ask(`https://api.introdb.app/segments?imdb_id=${i.imdb}${at}`, read(2, "IntroDB"));
    ask(`https://api.skipdb.tv/api/segments?imdb_id=${i.imdb}${at}&duration=${Math.round(dur)}`, read(3, "SkipDB"));
  }
  if (+i.tmdb > 0) ask(`https://api.theintrodb.org/v4/media?tmdb_id=${+i.tmdb}${at}&duration_ms=${Math.round(dur * 1000)}`, read(4, "TheIntroDB"));
  const anime = site => d => { for (const type of ["op", "ed"]) {
    const s = list(d.results).filter(s => s.skipType === type && s.interval?.endTime > s.interval.startTime)
      .sort((a, b) => Math.abs(a.episodeLength - dur) - Math.abs(b.episodeLength - dur))[0];
    if (!s) continue;
    // The same length is the same copy. In a longer copy the credits are taken later, so that nothing of the story is cut.
    const more = dur - s.episodeLength, r = Math.abs(more) <= 2 ? 0 : 5, { startTime: start, endTime: end } = s.interval;
    if (type === "op") offer("intro", r, site, { start, end });
    else offer("credits", r, site, { start, late: Math.max(0, r && more), end: 0, scene: Math.abs(more) > 30 || !!s.more });
  } };
  if (!Array.isArray(i.mal)) return;
  for (const type of ["op", "ed"]) ask(`https://api.aniskip.com/v2/skip-times/${+i.mal[0]}/${+i.mal[1]}?types=${type}&episodeLength=0`, anime("AniSkip"));
  if (+i.mal[2] > 0 && i.askip) animeSkip(String(i.askip), +i.mal[2], +i.mal[1]).then(results => anime("Anime Skip")({ results })).catch(() => {});
}

// Anime Skip gives marks and not parts: a part goes on to the next mark. The answer is made like AniSkip's.
async function animeSkip(id, show, number) {
  const ask = async query => {
    const r = await net.fetch("https://api.anime-skip.com/graphql", { method: "POST", body: JSON.stringify({ query }),
      headers: { "User-Agent": UA, "Content-Type": "application/json", "X-Client-ID": id }, signal: AbortSignal.timeout(10000) });
    return (r.ok && (await r.json()).data) || {};
  };
  const shows = (await ask(`{findShowsByExternalId(service:ANILIST,serviceId:"${show}"){id externalLinks{serviceId}}}`)).findShowsByExternalId || [];
  // the search also returns longer numbers that begin the same
  for (const s of shows.filter(s => (s.externalLinks || []).some(l => l.serviceId === String(show))).slice(0, 3)) {
    const all = (await ask(`{findEpisodesByShowId(showId:"${s.id}"){number absoluteNumber baseDuration timestamps{at type{name}}}}`)).findEpisodesByShowId || [], out = [];
    for (const e of all) {
      if (String(e.number ?? e.absoluteNumber ?? "").trim() !== String(number) || !(e.baseDuration > 0)) continue;
      const marks = [...(e.timestamps || [])].sort((a, b) => a.at - b.at);
      marks.forEach((m, k) => {
        const op = /^(New )?Intro$/.test(m.type?.name), ed = /^(New )?Credits$/.test(m.type?.name), next = marks[k + 1];
        if (op ? !next : !ed) return;
        out.push({ skipType: op ? "op" : "ed", episodeLength: e.baseDuration, more: ed && /^(Canon|Must Watch)$/.test(next?.type?.name),
          interval: { startTime: m.at, endTime: next ? next.at : e.baseDuration } });
      });
    }
    if (out.length) return out;
  }
  return [];
}

// The drawn name of the title, for the player's bar: made into raw pixels for mpv (logo.bgra, its size in logo.json).
async function makeLogo(urls, dir) {
  for (const u of urls || []) try {
    let bytes;
    if (u.startsWith("data:")) bytes = Buffer.from(u.slice(u.indexOf(",") + 1), "base64"); // the page already has it
    else {
      const r = await net.fetch(u, { headers: { "User-Agent": UA }, signal: AbortSignal.timeout(10000) });
      if (!r.ok) continue;
      bytes = Buffer.from(await r.arrayBuffer());
    }
    let im = nativeImage.createFromBuffer(bytes);
    if (im.isEmpty()) continue;
    if (im.getSize().width > 700) im = im.resize({ width: 700, quality: "best" });
    const { width, height } = im.getSize(), logo = drawLogo(im.toBitmap(), width, height);
    if (!logo) continue;
    fs.writeFileSync(path.join(dir, "logo.bgra"), logo.data);
    fs.writeFileSync(path.join(dir, "logo.json"), JSON.stringify({ w: logo.w, h: logo.h }));
    return;
  } catch { /* the next address, or the name in letters */ }
}

// Cuts the empty edges away and, when a part of the letters is dark, puts a soft light behind them so that they show on the film.
// The pixels are blue, green, red, alpha, with the colours already multiplied by the alpha.
function drawLogo(px, W, H) {
  let x0 = W, x1 = -1, y0 = H, y1 = -1, solid = 0, dark = 0;
  for (let y = 0, p = 0; y < H; y++) for (let x = 0; x < W; x++, p += 4) {
    if (px[p + 3] < 24) continue;
    x0 = Math.min(x0, x); x1 = Math.max(x1, x); y0 = Math.min(y0, y); y1 = y;
    if (px[p + 3] < 128) continue;
    solid++;
    if (px[p] * 0.07 + px[p + 1] * 0.72 + px[p + 2] * 0.21 < 60) dark++;
  }
  if (x1 - x0 < 20 || y1 - y0 < 8) return null;
  const pad = Math.max(6, Math.round((y1 - y0) * 0.09)), w = x1 - x0 + 1 + 2 * pad, h = y1 - y0 + 1 + 2 * pad, out = Buffer.alloc(w * h * 4);
  let glow = null;
  if (dark > solid * 0.45) {
    glow = new Float32Array(w * h);
    for (let y = y0; y <= y1; y++) for (let x = x0; x <= x1; x++) glow[(y - y0 + pad) * w + x - x0 + pad] = px[(y * W + x) * 4 + 3] / 255;
    const r = Math.max(2, Math.round(pad / 2.5)), blur = (step, line, n, lines) => { // a sliding mean, along rows or columns
      const t = new Float32Array(n);
      for (let l = 0; l < lines; l++) {
        let sum = 0;
        for (let i = 0; i < n; i++) t[i] = glow[l * line + i * step];
        for (let i = -r; i < n; i++) {
          if (i + r < n) sum += t[i + r];
          if (i - r - 1 >= 0) sum -= t[i - r - 1];
          if (i >= 0) glow[l * line + i * step] = sum / (2 * r + 1);
        }
      }
    };
    for (let k = 0; k < 2; k++) { blur(1, w, w, h); blur(w, 1, h, w); }
  }
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const o = (y * w + x) * 4, sx = x - pad + x0, sy = y - pad + y0, inside = sx >= x0 && sx <= x1 && sy >= y0 && sy <= y1, p = (sy * W + sx) * 4;
    const a = inside ? px[p + 3] / 255 : 0, g = glow ? Math.min(1, glow[y * w + x] * 2.2) * 0.9 * (1 - a) : 0;
    for (let c = 0; c < 4; c++) out[o + c] = Math.min(255, Math.round((inside ? px[p + c] : 0) + g * 255));
  }
  return { data: out, w, h };
}

// The night mode: until when it is on (seconds) and after how many minutes to ask whether someone is still watching.
const nightFile = () => path.join(app.getPath("userData"), "night");
function nightKept() {
  try { const [till, check] = fs.readFileSync(nightFile(), "utf8").split(" ").map(Number); return { till: till || 0, check: check >= 0 ? check : 60 }; } catch { return { till: 0, check: 60 }; }
}

function play(json) {
  const req = JSON.parse(json);
  if (mpv) { mpv.replaced = true; mpv.kill(); } // many subscriptions allow one stream at a time
  // mpv runs inside this folder with relative names, so a Hebrew Windows user name cannot break a path.
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "hanagan-"));
  const line = s => String(s).replace(/[\r\n]+/g, " ");
  fs.writeFileSync(path.join(dir, "items.json"), JSON.stringify({ ...req, logos: undefined, logo: !!req.logos?.length, exe: engine(), enhance: enhanced(), night: nightKept() }));
  fs.writeFileSync(path.join(dir, "list.m3u"), "#EXTM3U\n" + req.items.map(i => `#EXTINF:-1,${line(i.title)}\n${line(i.urls[0])}\n`).join(""));
  for (const f of ["hanagan.lua", "controls.lua", "input.conf", "black.png", "ai.glsl", "ai-big.glsl", "anime.glsl", "anime-big.glsl", "clear.glsl"]) fs.copyFileSync(path.join(scripts, f), path.join(dir, f));
  const p = mpv = spawn(engine(), ["--no-config", "--ytdl=no", "--script=hanagan.lua", "--script=controls.lua", "--osc=no", "--osd-bar=no", "--input-conf=input.conf",
    "--playlist=list.m3u", `--playlist-start=${req.index}`, "--fullscreen", "--force-window=immediate", "--hwdec=auto-safe", "--vo=gpu-next,gpu,",
    `--user-agent=${UA}`, "--network-timeout=20", "--cache=yes", "--demuxer-max-bytes=150MiB", "--sub-auto=no", "--sub-font-size=38", "--sub-border-size=3",
    "--title=${media-title}", "--idle=yes", "--image-display-duration=inf", `--keep-open=${req.live ? "always" : "no"}`,
    ...(process.env.HANAGAN_MPV_ARGS || "").split(" ").filter(Boolean)], { cwd: dir, stdio: "ignore" });
  // The player writes the number of the episode it opened and its length into "want"; the answer goes to intro-<number>.json.
  const asked = new Set(), ask = setInterval(() => {
    let n, dur;
    try { [n, dur] = fs.readFileSync(path.join(dir, "want"), "utf8").split(" ").map(Number); } catch { return; }
    if (!req.items[n] || !(dur > 0) || asked.has(n)) return;
    asked.add(n);
    findTimes(req.items[n], dur, t => { try { fs.writeFileSync(path.join(dir, `intro-${n}.json`), JSON.stringify(t)); } catch { /* the player was closed */ } });
  }, 500);
  if (!req.live) makeLogo(req.logos, dir);
  let over = false;
  const end = err => {
    if (over) return;
    over = true;
    clearInterval(ask);
    try { fs.writeFileSync(enhanceFile(), String(parseInt(fs.readFileSync(path.join(dir, "enhance"), "utf8"), 10) || 0)); } catch { /* not touched this time */ }
    try { fs.copyFileSync(path.join(dir, "night"), nightFile()); } catch { /* not touched this time */ }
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
// later: the new copy waits on the disk, and main.js starts it the next time the app is opened.
async function update(url, sha256, later) {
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
    if (later) { if (win) win.webContents.executeJavaScript("onUpdate('saved')").catch(() => {}); return; }
    if (mpv) mpv.kill();
    app.relaunch();
    app.exit();
  } catch {
    if (win) win.webContents.executeJavaScript(later ? "onUpdate('later')" : "onUpdate('error')").catch(() => {});
  }
}

app.whenReady().then(() => {
  protocol.handle("app", serve);
  win = new BrowserWindow({
    width: 1240, height: 800, minWidth: 900, minHeight: 540, backgroundColor: "#06040e", titleBarStyle: "hidden", title: "הנגן שלי", autoHideMenuBar: true,
    webPreferences: { preload: path.join(__dirname, "preload.js"), contextIsolation: true, sandbox: true }
  });
  win.webContents.setUserAgent(UA);
  win.removeMenu();
  win.webContents.setWindowOpenHandler(({ url }) => { if (/^https?:/.test(url)) shell.openExternal(url); return { action: "deny" }; });
  // Only the app itself: it loads again when a profile is chosen. Any other address stays closed.
  win.webContents.on("will-navigate", (e, url) => { if (!/^app:\/\/ui\/?(?:[?#]|$)/.test(url || e.url || "")) e.preventDefault(); });
  // Back with nowhere left to go (the home screen) leaves the full screen a link opened.
  const back = () => win.webContents.executeJavaScript("goBack()").then(went => { if (went === false && win && win.isFullScreen()) win.setFullScreen(false); }).catch(() => {});
  win.webContents.on("before-input-event", (e, i) => {
    if (i.type !== "keyDown") return;
    if (i.key === "Escape") { e.preventDefault(); back(); }
    if (i.key === "F11") win.setFullScreen(!win.isFullScreen());
  });
  win.on("app-command", (e, c) => { if (c === "browser-backward") back(); });
  // The window has no title bar of its own: its three buttons are drawn by preload.js, over whatever page is open.
  const full = () => { if (win) win.webContents.send("full", win.isFullScreen()); };
  win.on("enter-full-screen", full); win.on("leave-full-screen", full); win.webContents.on("did-finish-load", full);
  ipcMain.on("window", (e, what) => {
    if (!win || e.sender !== win.webContents) return;
    if (what === "min") win.minimize();
    else if (what === "max") win.isMaximized() ? win.unmaximize() : win.maximize();
    else if (what === "close") win.close();
  });
  win.on("closed", () => { win = null; if (mpv) mpv.kill(); app.quit(); });
  ipcMain.on("play", (e, json) => { if (e.sender === win.webContents) play(json); });
  ipcMain.on("about", e => { e.returnValue = JSON.stringify({ platform: "windows", app: +app.getVersion().split(".")[0] }); });
  ipcMain.on("ready", () => { global.hanaganReady(); openLink(firstLink); firstLink = null; });
  ipcMain.on("update", (e, url, sha256, later) => { if (e.sender === win.webContents) update(url, sha256, later === true); });
  win.loadURL(HOME);
});
