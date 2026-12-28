// HarkLite desktop shell: Whisper engine (engine.exe) + Next.js server ko
// background mein chalata hai aur app ko apni window mein dikhata hai.
const { app, BrowserWindow, dialog, shell } = require("electron");
const { spawn } = require("child_process");
const path = require("path");
const fs = require("fs");
const http = require("http");

const WEB_PORT = 31780;
const ENGINE_PORT = 31781;
const children = [];
let win;

if (!app.requestSingleInstanceLock()) app.quit();
app.on("second-instance", () => { if (win) { if (win.isMinimized()) win.restore(); win.focus(); } });

const res = (...p) => path.join(process.resourcesPath, ...p);

function log(name) {
  const dir = path.join(app.getPath("userData"), "logs");
  fs.mkdirSync(dir, { recursive: true });
  return fs.openSync(path.join(dir, name), "w"); // har start par naya log
}

function watch(name, child) {
  const fd = log("startup.log");
  fs.writeSync(fd, `[${new Date().toISOString()}] start ${name} pid=${child.pid}\n`);
  child.on("error", (e) => fs.writeSync(fd, `[${new Date().toISOString()}] ${name} error: ${e.message}\n`));
  child.on("exit", (c) => fs.writeSync(fd, `[${new Date().toISOString()}] ${name} exit code=${c}\n`));
  return child;
}

function killLeftovers() {
  // Pichhle (crash hue) run ke process port pakde rehte the
  if (process.platform !== "win32") return;
  for (const im of ["harklite-engine.exe", "harklite-node.exe"]) {
    try { require("child_process").execFileSync("taskkill", ["/F", "/T", "/IM", im], { stdio: "ignore", windowsHide: true }); } catch {}
  }
}

// Installer node_modules folder chhod deta tha, isliye web app zip mein aata hai
// aur pehli baar chalne par %APPDATA%\\HarkLite\\web-<version> mein khulta hai.
function prepareWeb() {
  const zip = res("webpkg", "web.zip");
  if (!fs.existsSync(zip)) return res("web");
  const dir = path.join(app.getPath("userData"), "web-" + app.getVersion());
  const mark = path.join(dir, ".ok");
  if (!fs.existsSync(mark)) {
    fs.rmSync(dir, { recursive: true, force: true });
    fs.mkdirSync(dir, { recursive: true });
    const tarExe = path.join(process.env.SystemRoot || "C:\\Windows", "System32", "tar.exe");
    require("child_process").execFileSync(fs.existsSync(tarExe) ? tarExe : "tar", ["-xf", zip, "-C", dir], { stdio: "ignore", windowsHide: true });
    fs.writeFileSync(mark, new Date().toISOString());
    for (const d of fs.readdirSync(app.getPath("userData"))) {
      if (d.startsWith("web-") && d !== path.basename(dir)) fs.rmSync(path.join(app.getPath("userData"), d), { recursive: true, force: true });
    }
  }
  return dir;
}

function startChildren() {
  killLeftovers();
  const dataDir = path.join(app.getPath("userData"), "data");
  fs.mkdirSync(dataDir, { recursive: true });
  const ffmpegDir = res("ffmpeg");
  const env = { ...process.env, PATH: ffmpegDir + path.delimiter + (process.env.PATH || "") };

  const engineOut = log("engine.log");
  children.push(watch("engine", spawn(res("engine", "harklite-engine", "harklite-engine.exe"), [], {
    cwd: res("engine", "harklite-engine"),
    env: { ...env, HARKLITE_ENGINE_PORT: String(ENGINE_PORT), HARKLITE_ALLOWED_ORIGINS: `http://127.0.0.1:${WEB_PORT},http://localhost:${WEB_PORT}` },
    stdio: ["ignore", engineOut, engineOut], windowsHide: true,
  })));

  const webDir = prepareWeb();
  const webOut = log("web.log");
  // Asli Node.js (node:sqlite ke saath) bundle hai; na mile to Electron ka Node.
  const nodeExe = fs.existsSync(res("node", "harklite-node.exe")) ? res("node", "harklite-node.exe") : process.execPath;
  children.push(watch("web", spawn(nodeExe, [path.join(webDir, "server.js")], {
    cwd: webDir,
    env: { ...env, ELECTRON_RUN_AS_NODE: "1", PORT: String(WEB_PORT), HOSTNAME: "127.0.0.1",
      NODE_ENV: "production", HARKLITE_DATA_DIR: dataDir, HARKLITE_ENGINE_URL: `http://127.0.0.1:${ENGINE_PORT}` },
    stdio: ["ignore", webOut, webOut], windowsHide: true,
  })));
}

function waitFor(url, ms) {
  const end = Date.now() + ms;
  return new Promise((resolve) => {
    const tryOnce = () => {
      http.get(url, (r) => { r.resume(); if (r.statusCode && r.statusCode < 500) resolve(true); else retry(); })
        .on("error", retry);
    };
    const retry = () => (Date.now() > end ? resolve(false) : setTimeout(tryOnce, 500));
    tryOnce();
  });
}

function killAll() {
  for (const c of children) {
    try { if (process.platform === "win32") spawn("taskkill", ["/pid", String(c.pid), "/T", "/F"], { windowsHide: true }); else c.kill(); } catch {}
  }
}

app.whenReady().then(async () => {
  win = new BrowserWindow({ width: 1280, height: 820, title: "HarkLite", icon: path.join(__dirname, "icon.ico"), autoHideMenuBar: true,
    webPreferences: { contextIsolation: true } });
  win.loadFile(path.join(__dirname, "loading.html"));
  win.webContents.setWindowOpenHandler(({ url }) => { shell.openExternal(url); return { action: "deny" }; });
  // Mic permission allow (local app)
  win.webContents.session.setPermissionRequestHandler((_wc, perm, cb) => cb(["media", "display-capture"].includes(perm)));

  startChildren();
  const ok = await waitFor(`http://127.0.0.1:${WEB_PORT}/api/health`, 90000);
  if (!ok) {
    const dir = path.join(app.getPath("userData"), "logs");
    const tail = (f) => { try {
      const lines = fs.readFileSync(path.join(dir, f), "utf8").split(/\r?\n/);
      const i = lines.findIndex((l) => /Error|Cannot find|ERROR/.test(l));
      return (i >= 0 ? lines.slice(i, i + 6) : lines.slice(-6)).join("\n");
    } catch { return "(no log)"; } };
    dialog.showErrorBox("HarkLite", "App start nahi ho saka.\nLogs: " + dir + "\n\n--- web.log ---\n" + tail("web.log") + "\n\n--- engine.log ---\n" + tail("engine.log"));
  }
  win.loadURL(`http://127.0.0.1:${WEB_PORT}/`);
  win.on("closed", () => { win = null; });
});

app.on("window-all-closed", () => { killAll(); app.quit(); });
app.on("before-quit", killAll);
