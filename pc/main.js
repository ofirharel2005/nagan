// Starts the newest copy of the app: the one that came with the installer, or one the update button downloaded.
const { app } = require("electron"), fs = require("fs"), path = require("path");
const builtIn = path.join(__dirname, "core"), root = path.join(app.getPath("userData"), "code"), trying = path.join(root, "trying");
const number = dir => { try { return +fs.readFileSync(path.join(dir, "version"), "utf8") || 0; } catch { return 0; } };

let dir = builtIn;
// A downloaded copy that did not start properly last time is dropped.
try { const bad = fs.readFileSync(trying, "utf8"); if (/^\d+$/.test(bad)) fs.rmSync(path.join(root, bad), { recursive: true, force: true }); fs.rmSync(trying); } catch { /* none */ }
try {
  for (const name of fs.readdirSync(root)) {
    const d = path.join(root, name);
    if (/^\d+$/.test(name) && number(d) > number(dir)) dir = d;
  }
  for (const name of fs.readdirSync(root)) if (path.join(root, name) !== dir) fs.rmSync(path.join(root, name), { recursive: true, force: true });
} catch { /* nothing was downloaded yet */ }
global.hanaganReady = () => fs.rmSync(trying, { force: true });
if (dir !== builtIn) fs.writeFileSync(trying, path.basename(dir));
require(path.join(dir, "core.js"));
