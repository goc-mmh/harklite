"""Saathi AI ke tools. Har function Gemini ko ek tool ki tarah diya jaata hai.
Docstring hi tool ka description hai, isliye saaf English mein likha hai."""
import datetime
import functools
import glob
import html
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request
import webbrowser

IS_WIN = sys.platform == "win32"
HOME = os.path.expanduser("~")
APP_DIR = os.path.join(os.environ.get("APPDATA", HOME), "SaathiAI")
os.makedirs(APP_DIR, exist_ok=True)
MEMORY_FILE = os.path.join(APP_DIR, "memory.json")
NOTES_FILE = os.path.join(APP_DIR, "notes.json")

# UI in hooks ko set karta hai
HOOKS = {
    "confirm": lambda msg: False,      # khatarnak kaam se pehle user se haan/na
    "notify": lambda title, msg: None,  # reminder/timer popup + bolna
    "vision": None,                     # (image_bytes, question) -> text
}

_UA = {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) SaathiAI/1.0"}


def _get(url, timeout=15):
    req = urllib.request.Request(url, headers=_UA)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def _ps(cmd, timeout=30):
    """PowerShell command chalao aur output lautao."""
    r = subprocess.run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", cmd],
                       capture_output=True, text=True, timeout=timeout,
                       creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    return (r.stdout or "") + (r.stderr or "")


def safe(fn):
    @functools.wraps(fn)
    def wrapper(*a, **k):
        try:
            out = fn(*a, **k)
            return out if isinstance(out, dict) else {"ok": True, "result": out}
        except Exception as e:  # noqa
            return {"ok": False, "error": f"{type(e).__name__}: {e}"}
    return wrapper


def needs_ok(what):
    def deco(fn):
        @functools.wraps(fn)
        def wrapper(*a, **k):
            if not HOOKS["confirm"](what(*a, **k) if callable(what) else what):
                return {"ok": False, "error": "User ne mana kar diya (cancelled by user)."}
            return fn(*a, **k)
        return wrapper
    return deco


def _gui():
    import pyautogui
    pyautogui.FAILSAFE = True
    return pyautogui


def _paste_text(text):
    import pyperclip
    old = None
    try:
        old = pyperclip.paste()
    except Exception:
        pass
    pyperclip.copy(text)
    time.sleep(0.05)
    _gui().hotkey("ctrl", "v")
    time.sleep(0.2)
    if old is not None:
        try:
            pyperclip.copy(old)
        except Exception:
            pass


def _path(p):
    p = os.path.expandvars(os.path.expanduser(p.strip().strip('"')))
    short = {"desktop": "Desktop", "documents": "Documents", "downloads": "Downloads",
             "pictures": "Pictures", "music": "Music", "videos": "Videos"}
    first = p.replace("\\", "/").split("/")[0].lower()
    if first in short and not os.path.isabs(p):
        p = os.path.join(HOME, short[first], *p.replace("\\", "/").split("/")[1:])
    elif not os.path.isabs(p):
        p = os.path.join(HOME, p)
    return os.path.normpath(p)


# ---------------------------------------------------------------- apps & web
APP_ALIASES = {
    "notepad": "notepad", "calculator": "calc", "calc": "calc", "paint": "mspaint",
    "chrome": "chrome", "google chrome": "chrome", "edge": "msedge", "microsoft edge": "msedge",
    "firefox": "firefox", "word": "winword", "excel": "excel", "powerpoint": "powerpnt",
    "file explorer": "explorer", "explorer": "explorer", "cmd": "cmd", "command prompt": "cmd",
    "powershell": "powershell", "task manager": "taskmgr", "control panel": "control",
    "settings": "ms-settings:", "whatsapp": "whatsapp:", "camera": "microsoft.windows.camera:",
    "store": "ms-windows-store:", "microsoft store": "ms-windows-store:", "mail": "outlookmail:",
    "photos": "ms-photos:", "clock": "ms-clock:", "snipping tool": "ms-screenclip:",
    "vlc": "vlc", "spotify": "spotify:", "telegram": "tg:", "wordpad": "write",
}


def _start_menu_find(name):
    roots = [os.path.join(os.environ.get("ProgramData", r"C:\ProgramData"), r"Microsoft\Windows\Start Menu\Programs"),
             os.path.join(os.environ.get("APPDATA", ""), r"Microsoft\Windows\Start Menu\Programs"),
             os.path.join(HOME, "Desktop"), r"C:\Users\Public\Desktop"]
    name = name.lower()
    best = None
    for r in roots:
        for f in glob.glob(os.path.join(r, "**", "*.lnk"), recursive=True):
            base = os.path.splitext(os.path.basename(f))[0].lower()
            if base == name:
                return f
            if name in base and (best is None or len(base) < len(os.path.basename(best))):
                best = f
    return best


@safe
def open_app(name: str) -> dict:
    """Open (launch) an application on the Windows PC by its name, e.g. 'notepad', 'chrome', 'whatsapp', 'excel', 'vlc'."""
    key = name.strip().lower()
    target = APP_ALIASES.get(key)
    if target is None:
        lnk = _start_menu_find(key)
        if lnk:
            os.startfile(lnk)
            return {"ok": True, "opened": os.path.basename(lnk)}
        target = key
    if target.endswith(":"):
        os.startfile(target)
    else:
        subprocess.Popen(["cmd", "/c", "start", "", target], creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    return {"ok": True, "opened": name}


@safe
def close_app(name: str) -> dict:
    """Close a running application gracefully by its process name, e.g. 'chrome', 'notepad', 'winword' (the app may ask to save)."""
    exe = APP_ALIASES.get(name.lower(), name.lower())
    exe = exe if exe.endswith(".exe") else exe + ".exe"
    out = subprocess.run(["taskkill", "/IM", exe], capture_output=True, text=True,
                         creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    return {"ok": out.returncode == 0, "detail": (out.stdout or out.stderr).strip()}


@safe
def list_running_apps() -> dict:
    """List the visible running apps and window titles on the PC."""
    import pygetwindow as gw
    return {"ok": True, "windows": [t for t in gw.getAllTitles() if t.strip()][:60]}


@safe
def open_website(url: str) -> dict:
    """Open a website or URL in the default browser, e.g. 'youtube.com' or 'https://bsebexam.com'."""
    if not re.match(r"^[a-z]+://", url):
        url = "https://" + url
    webbrowser.open(url)
    return {"ok": True, "url": url}


@safe
def google_search(query: str) -> dict:
    """Open a Google search for the query in the browser (for the user to see)."""
    webbrowser.open("https://www.google.com/search?q=" + urllib.parse.quote(query))
    return {"ok": True}


@safe
def youtube_search(query: str) -> dict:
    """Search YouTube for a song, video or topic and open the results in the browser."""
    webbrowser.open("https://www.youtube.com/results?search_query=" + urllib.parse.quote(query))
    return {"ok": True}


@safe
def youtube_play(query: str) -> dict:
    """Play the top YouTube video for the query directly (song, video, news)."""
    page = _get("https://www.youtube.com/results?search_query=" + urllib.parse.quote(query)).decode("utf8", "ignore")
    m = re.search(r'"videoId":"([\w-]{11})"', page)
    url = f"https://www.youtube.com/watch?v={m.group(1)}" if m else \
        "https://www.youtube.com/results?search_query=" + urllib.parse.quote(query)
    webbrowser.open(url)
    return {"ok": True, "url": url}


@safe
def open_maps(destination: str, origin: str = "") -> dict:
    """Open Google Maps directions to a destination (optionally from an origin)."""
    url = "https://www.google.com/maps/dir/?api=1&destination=" + urllib.parse.quote(destination)
    if origin:
        url += "&origin=" + urllib.parse.quote(origin)
    webbrowser.open(url)
    return {"ok": True}


@safe
def read_webpage(url: str) -> dict:
    """Download a web page and return its readable text (first ~6000 characters), so you can answer from it."""
    if not re.match(r"^[a-z]+://", url):
        url = "https://" + url
    raw = _get(url).decode("utf8", "ignore")
    raw = re.sub(r"(?is)<(script|style|noscript).*?</\1>", " ", raw)
    text = html.unescape(re.sub(r"<[^>]+>", " ", raw))
    text = re.sub(r"\s+", " ", text).strip()
    return {"ok": True, "text": text[:6000]}


@safe
def web_search_results(query: str) -> dict:
    """Search the web and return the top result titles, links and snippets as text (use this to answer questions about current facts)."""
    page = _get("https://html.duckduckgo.com/html/?q=" + urllib.parse.quote(query)).decode("utf8", "ignore")
    items = re.findall(r'class="result__a" href="([^"]+)"[^>]*>(.*?)</a>.*?class="result__snippet"[^>]*>(.*?)</a>', page, re.S)
    out = []
    for href, title, snip in items[:6]:
        q = urllib.parse.parse_qs(urllib.parse.urlparse(html.unescape(href)).query).get("uddg", [href])[0]
        clean = lambda s: html.unescape(re.sub(r"<[^>]+>", "", s)).strip()
        out.append({"title": clean(title), "url": q, "snippet": clean(snip)})
    return {"ok": True, "results": out}


@safe
def wikipedia_summary(topic: str, language: str = "en") -> dict:
    """Get a short Wikipedia summary of a topic. language: 'en' or 'hi'."""
    lang = "hi" if language.lower().startswith("hi") else "en"
    data = json.loads(_get(f"https://{lang}.wikipedia.org/api/rest_v1/page/summary/" + urllib.parse.quote(topic.replace(" ", "_"))))
    return {"ok": True, "title": data.get("title"), "summary": data.get("extract")}


@safe
def news_headlines(topic: str = "", language: str = "hi") -> dict:
    """Get the latest news headlines (India), optionally about a topic. language 'hi' or 'en'."""
    hl = "hi" if language.lower().startswith("hi") else "en-IN"
    base = "https://news.google.com/rss"
    url = (f"{base}/search?q={urllib.parse.quote(topic)}&" if topic else f"{base}?") + f"hl={hl}&gl=IN&ceid=IN:{hl.split('-')[0]}"
    xml = _get(url).decode("utf8", "ignore")
    titles = [html.unescape(t) for t in re.findall(r"<item>.*?<title>(.*?)</title>", xml, re.S)][:8]
    return {"ok": True, "headlines": titles}


@safe
def weather(city: str) -> dict:
    """Get current weather and today's forecast for a city (e.g. 'Saharsa', 'Patna')."""
    g = json.loads(_get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + urllib.parse.quote(city)))
    if not g.get("results"):
        return {"ok": False, "error": "City nahi mila"}
    r = g["results"][0]
    w = json.loads(_get(f"https://api.open-meteo.com/v1/forecast?latitude={r['latitude']}&longitude={r['longitude']}"
                        "&current=temperature_2m,relative_humidity_2m,wind_speed_10m,weather_code"
                        "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto&forecast_days=2"))
    return {"ok": True, "place": f"{r['name']}, {r.get('admin1', '')}", "current": w.get("current"), "daily": w.get("daily")}


@safe
def send_email(to: str, subject: str, body: str) -> dict:
    """Open a new email draft in the default mail app/Gmail with recipient, subject and body filled in (user presses send)."""
    url = "https://mail.google.com/mail/?view=cm&fs=1&to=" + urllib.parse.quote(to) + \
          "&su=" + urllib.parse.quote(subject) + "&body=" + urllib.parse.quote(body)
    webbrowser.open(url)
    return {"ok": True, "note": "Gmail draft khul gaya, Send user dabayega."}


@safe
def whatsapp_message(phone: str, message: str, send_now: bool = False) -> dict:
    """Open WhatsApp Desktop chat with a phone number (with country code, e.g. 919876543210) and type the message. If send_now is true, press Enter to send."""
    num = re.sub(r"\D", "", phone)
    if len(num) == 10:
        num = "91" + num
    os.startfile(f"whatsapp://send?phone={num}&text={urllib.parse.quote(message)}")
    if send_now:
        time.sleep(6)
        _gui().press("enter")
    return {"ok": True, "sent": send_now}


# ------------------------------------------------------------ keyboard/mouse
@safe
def type_text(text: str) -> dict:
    """Type text (Hindi or English) into the currently focused window/text box."""
    _paste_text(text)
    return {"ok": True}


@safe
def press_keys(keys: str) -> dict:
    """Press a key or shortcut, e.g. 'enter', 'ctrl+s', 'alt+tab', 'win+d', 'ctrl+shift+esc'."""
    parts = [p.strip().lower().replace("windows", "win") for p in keys.split("+") if p.strip()]
    if len(parts) == 1:
        _gui().press(parts[0])
    else:
        _gui().hotkey(*parts)
    return {"ok": True}


@safe
def mouse_click(x: int, y: int, button: str = "left", double: bool = False) -> dict:
    """Click the mouse at screen coordinates x,y. button: left/right. Use describe_screen first to find positions."""
    g = _gui()
    g.click(x=x, y=y, button=button, clicks=2 if double else 1)
    return {"ok": True}


@safe
def scroll(amount: int) -> dict:
    """Scroll the mouse wheel. Positive = up, negative = down (e.g. -5)."""
    _gui().scroll(amount * 100)
    return {"ok": True}


@safe
def click_on_text(text: str) -> dict:
    """Find a button/link/label with this visible text on screen and click it (uses screen vision)."""
    if not HOOKS["vision"]:
        return {"ok": False, "error": "vision not ready"}
    g = _gui()
    w, h = g.size()
    shot = _screenshot_bytes()
    ans = HOOKS["vision"](shot, f"The screen is {w}x{h} pixels. Give ONLY the pixel coordinates of the centre of the "
                                f"clickable element showing the text '{text}' as 'x,y'. If not visible reply 'none'.")
    m = re.search(r"(\d+)\s*,\s*(\d+)", ans or "")
    if not m:
        return {"ok": False, "error": f"'{text}' screen par nahi mila"}
    g.click(int(m.group(1)), int(m.group(2)))
    return {"ok": True, "clicked_at": [int(m.group(1)), int(m.group(2))]}


# ------------------------------------------------------------------ windows
def _win(title):
    import pygetwindow as gw
    wins = [w for w in gw.getAllWindows() if title.lower() in w.title.lower() and w.title.strip()]
    if not wins:
        raise ValueError(f"'{title}' naam ki window nahi mili")
    return wins[0]


@safe
def focus_window(title: str) -> dict:
    """Bring a window to the front by (part of) its title, e.g. 'Chrome', 'Excel'."""
    w = _win(title)
    if w.isMinimized:
        w.restore()
    try:
        w.activate()
    except Exception:
        _gui().press("alt")
        w.activate()
    return {"ok": True, "window": w.title}


@safe
def minimize_window(title: str = "") -> dict:
    """Minimize a window by title, or all windows (show desktop) if title is empty."""
    if not title:
        _gui().hotkey("win", "d")
    else:
        _win(title).minimize()
    return {"ok": True}


@safe
def maximize_window(title: str) -> dict:
    """Maximize a window by (part of) its title."""
    _win(title).maximize()
    return {"ok": True}


@safe
def close_window(title: str) -> dict:
    """Close a window by (part of) its title."""
    _win(title).close()
    return {"ok": True}


# ----------------------------------------------------------------- screen
def _screenshot_bytes():
    import io
    img = _gui().screenshot()
    img.thumbnail((1600, 1600))
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


@safe
def describe_screen(question: str = "What is on the screen?") -> dict:
    """Look at the user's screen (screenshot) and answer a question about it, e.g. read an error, summarise a page."""
    if not HOOKS["vision"]:
        return {"ok": False, "error": "vision not ready"}
    return {"ok": True, "answer": HOOKS["vision"](_screenshot_bytes(), question)}


@safe
def take_screenshot() -> dict:
    """Save a screenshot of the screen to the Pictures\\Saathi folder."""
    folder = os.path.join(HOME, "Pictures", "Saathi")
    os.makedirs(folder, exist_ok=True)
    p = os.path.join(folder, datetime.datetime.now().strftime("screen_%Y-%m-%d_%H-%M-%S.png"))
    _gui().screenshot(p)
    return {"ok": True, "path": p}


@safe
def screen_size() -> dict:
    """Get the screen resolution and current mouse position."""
    g = _gui()
    w, h = g.size()
    x, y = g.position()
    return {"ok": True, "width": w, "height": h, "mouse": [x, y]}


# ---------------------------------------------------------------- system
@safe
def system_info() -> dict:
    """Get PC status: battery %, charging, CPU %, RAM use, disk free space, uptime."""
    import psutil
    b = psutil.sensors_battery()
    disks = {}
    for p in psutil.disk_partitions():
        try:
            u = psutil.disk_usage(p.mountpoint)
            disks[p.device] = f"{u.free // 2**30} GB free of {u.total // 2**30} GB"
        except Exception:
            pass
    vm = psutil.virtual_memory()
    return {"ok": True, "battery": (f"{b.percent}%" + (" charging" if b.power_plugged else "")) if b else "no battery",
            "cpu_percent": psutil.cpu_percent(interval=0.5), "ram": f"{vm.percent}% used of {vm.total // 2**30} GB",
            "disks": disks, "uptime_hours": round((time.time() - psutil.boot_time()) / 3600, 1)}


@safe
def top_processes() -> dict:
    """List the apps using the most memory/CPU right now."""
    import psutil
    procs = []
    for p in psutil.process_iter(["name", "memory_info"]):
        try:
            procs.append((p.info["memory_info"].rss, p.info["name"]))
        except Exception:
            pass
    procs.sort(reverse=True)
    return {"ok": True, "top": [f"{n}: {m // 2**20} MB" for m, n in procs[:10]]}


@safe
def network_info() -> dict:
    """Get Wi-Fi name, signal and internet connection status."""
    out = subprocess.run(["netsh", "wlan", "show", "interfaces"], capture_output=True, text=True,
                         creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)).stdout
    info = dict(re.findall(r"^\s*(SSID|Signal|State|Receive rate \(Mbps\))\s*:\s*(.+)$", out, re.M))
    try:
        _get("https://www.google.com", timeout=5)
        info["internet"] = "connected"
    except Exception:
        info["internet"] = "not connected"
    return {"ok": True, **info}


@safe
def wifi_networks() -> dict:
    """List nearby Wi-Fi networks."""
    out = subprocess.run(["netsh", "wlan", "show", "networks"], capture_output=True, text=True,
                         creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)).stdout
    return {"ok": True, "networks": re.findall(r"SSID \d+ : (.+)", out)}


@safe
def current_datetime() -> dict:
    """Get today's date, day of week and current time."""
    n = datetime.datetime.now()
    return {"ok": True, "date": n.strftime("%Y-%m-%d"), "day": n.strftime("%A"), "time": n.strftime("%I:%M %p")}


SETTINGS_PAGES = {"wifi": "network-wifi", "bluetooth": "bluetooth", "display": "display", "sound": "sound",
                  "battery": "batterysaver", "update": "windowsupdate", "apps": "appsfeatures", "printers": "printers",
                  "date": "dateandtime", "language": "regionlanguage", "storage": "storagesense", "mouse": "mousetouchpad",
                  "notifications": "notifications", "personalization": "personalization", "privacy": "privacy",
                  "accounts": "yourinfo", "vpn": "network-vpn", "hotspot": "network-mobilehotspot", "about": "about"}


@safe
def open_settings(page: str) -> dict:
    """Open a Windows Settings page: wifi, bluetooth, display, sound, battery, update, apps, printers, date, language, storage, mouse, notifications, personalization, privacy, accounts, vpn, hotspot, about."""
    os.startfile("ms-settings:" + SETTINGS_PAGES.get(page.lower().strip(), page.lower().strip()))
    return {"ok": True}


@safe
def lock_pc() -> dict:
    """Lock the computer screen."""
    import ctypes
    ctypes.windll.user32.LockWorkStation()
    return {"ok": True}


@safe
@needs_ok(lambda: "PC ko Sleep karna hai?")
def sleep_pc() -> dict:
    """Put the computer to sleep (asks the user first)."""
    subprocess.Popen(["rundll32.exe", "powrprof.dll,SetSuspendState", "0,1,0"])
    return {"ok": True}


@safe
@needs_ok(lambda minutes=0: f"PC ko {minutes} minute mein SHUTDOWN karna hai?")
def shutdown_pc(minutes: int = 0) -> dict:
    """Shut down the computer, optionally after some minutes (asks the user first)."""
    subprocess.run(["shutdown", "/s", "/t", str(max(0, minutes) * 60)])
    return {"ok": True}


@safe
@needs_ok(lambda: "PC RESTART karna hai?")
def restart_pc() -> dict:
    """Restart the computer (asks the user first)."""
    subprocess.run(["shutdown", "/r", "/t", "5"])
    return {"ok": True}


@safe
def cancel_shutdown() -> dict:
    """Cancel a scheduled shutdown or restart."""
    subprocess.run(["shutdown", "/a"])
    return {"ok": True}


@safe
def empty_recycle_bin() -> dict:
    """Empty the Recycle Bin (asks the user first)."""
    if not HOOKS["confirm"]("Recycle Bin khaali karna hai?"):
        return {"ok": False, "error": "cancelled"}
    _ps("Clear-RecycleBin -Force -ErrorAction SilentlyContinue")
    return {"ok": True}


@safe
def clean_temp_files() -> dict:
    """Delete temporary files from the user's Temp folder to free space."""
    tmp = os.environ.get("TEMP", "")
    freed = 0
    for f in glob.glob(os.path.join(tmp, "*")):
        try:
            size = os.path.getsize(f) if os.path.isfile(f) else 0
            (os.remove if os.path.isfile(f) else shutil.rmtree)(f)
            freed += size
        except Exception:
            pass
    return {"ok": True, "freed_mb": freed // 2**20}


# ---------------------------------------------------------- media & sound
def _vk(name, n=1):
    g = _gui()
    for _ in range(max(1, n)):
        g.press(name)


@safe
def media_control(action: str) -> dict:
    """Control music/video playback: 'play' / 'pause' / 'next' / 'previous' / 'stop'."""
    m = {"play": "playpause", "pause": "playpause", "next": "nexttrack", "previous": "prevtrack", "stop": "stop"}
    _vk(m.get(action.lower(), "playpause"))
    return {"ok": True}


@safe
def set_volume(percent: int) -> dict:
    """Set the system volume to a percent (0-100)."""
    try:
        from pycaw.pycaw import AudioUtilities
        vol = AudioUtilities.GetSpeakers().EndpointVolume
        vol.SetMute(0, None)
        vol.SetMasterVolumeLevelScalar(max(0, min(100, percent)) / 100.0, None)
    except Exception:
        _vk("volumedown", 50)
        _vk("volumeup", max(0, min(100, percent)) // 2)
    return {"ok": True, "volume": percent}


@safe
def change_volume(steps: int) -> dict:
    """Raise (positive) or lower (negative) the volume by steps of 2%."""
    _vk("volumeup" if steps > 0 else "volumedown", abs(steps))
    return {"ok": True}


@safe
def mute_volume() -> dict:
    """Mute or unmute the system sound (toggle)."""
    _vk("volumemute")
    return {"ok": True}


@safe
def set_brightness(percent: int) -> dict:
    """Set the screen brightness percent (0-100). Works on laptops."""
    import screen_brightness_control as sbc
    sbc.set_brightness(max(0, min(100, percent)))
    return {"ok": True}


# ------------------------------------------------------------------ files
@safe
def list_folder(folder: str = "Desktop") -> dict:
    """List files and folders in a folder. Shortcuts allowed: Desktop, Documents, Downloads, Pictures, Music, Videos."""
    p = _path(folder)
    items = []
    for n in sorted(os.listdir(p))[:200]:
        fp = os.path.join(p, n)
        items.append(n + ("/" if os.path.isdir(fp) else f"  ({os.path.getsize(fp) // 1024} KB)"))
    return {"ok": True, "folder": p, "items": items}


@safe
def search_files(name: str, folder: str = "") -> dict:
    """Search files by (part of) name in the user's folders (Desktop, Documents, Downloads etc.) or a given folder."""
    roots = [_path(folder)] if folder else [_path(x) for x in ("Desktop", "Documents", "Downloads", "Pictures", "Music", "Videos")]
    found, n = [], name.lower()
    for r in roots:
        for dp, dns, fns in os.walk(r):
            dns[:] = [d for d in dns if not d.startswith(".") and d not in ("node_modules", "AppData")]
            for f in fns + dns:
                if n in f.lower():
                    found.append(os.path.join(dp, f))
                    if len(found) >= 40:
                        return {"ok": True, "found": found}
    return {"ok": True, "found": found}


@safe
def open_path(path: str) -> dict:
    """Open a file or folder with its default app (e.g. open a PDF, a photo, or the Downloads folder)."""
    os.startfile(_path(path))
    return {"ok": True}


@safe
def read_text_file(path: str) -> dict:
    """Read a text file (.txt, .csv, .md, .py, .json etc.) and return its content (first 8000 chars). For .docx and .pdf, text is extracted."""
    p = _path(path)
    ext = os.path.splitext(p)[1].lower()
    if ext == ".docx":
        import docx
        text = "\n".join(par.text for par in docx.Document(p).paragraphs)
    elif ext == ".pdf":
        from pypdf import PdfReader
        text = "\n".join((pg.extract_text() or "") for pg in PdfReader(p).pages[:30])
    else:
        with open(p, encoding="utf8", errors="ignore") as f:
            text = f.read()
    return {"ok": True, "content": text[:8000], "truncated": len(text) > 8000}


@safe
def write_text_file(path: str, content: str, append: bool = False) -> dict:
    """Create or overwrite (or append to) a text file with content. Use .txt/.md/.csv etc. .docx is also supported."""
    p = _path(path)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    if p.lower().endswith(".docx"):
        import docx
        d = docx.Document(p) if (append and os.path.exists(p)) else docx.Document()
        for line in content.split("\n"):
            d.add_paragraph(line)
        d.save(p)
    else:
        with open(p, "a" if append else "w", encoding="utf8") as f:
            f.write(content)
    return {"ok": True, "path": p}


@safe
def create_folder(path: str) -> dict:
    """Create a new folder (e.g. 'Desktop/Marks 2027')."""
    p = _path(path)
    os.makedirs(p, exist_ok=True)
    return {"ok": True, "path": p}


@safe
def move_or_rename(source: str, destination: str) -> dict:
    """Move or rename a file/folder (asks the user first)."""
    if not HOOKS["confirm"](f"Yeh file/folder move ya rename karna hai?\n{_path(source)}\n→ {_path(destination)}"):
        return {"ok": False, "error": "cancelled"}
    d = shutil.move(_path(source), _path(destination))
    return {"ok": True, "path": d}


@safe
def copy_file(source: str, destination: str) -> dict:
    """Copy a file or folder to a destination."""
    s, d = _path(source), _path(destination)
    out = shutil.copytree(s, d) if os.path.isdir(s) else shutil.copy2(s, d)
    return {"ok": True, "path": out}


@safe
def delete_path(path: str) -> dict:
    """Delete a file or folder by moving it to the Recycle Bin (asks the user first)."""
    p = _path(path)
    if not HOOKS["confirm"](f"Yeh delete karna hai (Recycle Bin mein jayega)?\n{p}"):
        return {"ok": False, "error": "cancelled"}
    from send2trash import send2trash
    send2trash(p)
    return {"ok": True}


@safe
def organize_folder(folder: str = "Downloads") -> dict:
    """Tidy a folder by moving files into sub-folders by type (Images, Documents, Videos, Music, Archives, Programs, Others)."""
    kinds = {"Images": ".jpg .jpeg .png .gif .webp .bmp .heic", "Documents": ".pdf .doc .docx .xls .xlsx .ppt .pptx .txt .csv .odt",
             "Videos": ".mp4 .mkv .avi .mov .wmv", "Music": ".mp3 .wav .m4a .aac .flac", "Archives": ".zip .rar .7z .tar .gz",
             "Programs": ".exe .msi .apk"}
    p = _path(folder)
    moved = 0
    for f in os.listdir(p):
        fp = os.path.join(p, f)
        if not os.path.isfile(fp):
            continue
        ext = os.path.splitext(f)[1].lower()
        dest = next((k for k, v in kinds.items() if ext in v.split()), "Others")
        os.makedirs(os.path.join(p, dest), exist_ok=True)
        shutil.move(fp, os.path.join(p, dest, f))
        moved += 1
    return {"ok": True, "moved": moved}


@safe
def zip_folder(folder: str) -> dict:
    """Make a .zip file of a folder (saved next to it)."""
    p = _path(folder)
    out = shutil.make_archive(p, "zip", p)
    return {"ok": True, "zip": out}


@safe
def unzip_file(zip_path: str, destination: str = "") -> dict:
    """Extract a .zip file (into a folder with the same name, or a given destination)."""
    z = _path(zip_path)
    d = _path(destination) if destination else os.path.splitext(z)[0]
    shutil.unpack_archive(z, d)
    return {"ok": True, "folder": d}


# -------------------------------------------------------------- clipboard
@safe
def get_clipboard() -> dict:
    """Read the text currently copied on the clipboard."""
    import pyperclip
    return {"ok": True, "text": pyperclip.paste()[:5000]}


@safe
def set_clipboard(text: str) -> dict:
    """Copy text to the clipboard."""
    import pyperclip
    pyperclip.copy(text)
    return {"ok": True}


# ------------------------------------------------------- memory & notes
def _load(fp, default):
    try:
        with open(fp, encoding="utf8") as f:
            return json.load(f)
    except Exception:
        return default


def _save(fp, data):
    with open(fp, "w", encoding="utf8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)


def memory_text():
    m = _load(MEMORY_FILE, [])
    return "\n".join(f"- {x['fact']}" for x in m[-80:])


@safe
def remember(fact: str) -> dict:
    """Save a lasting fact about the user (name, preferences, people, school details) to long-term memory."""
    m = _load(MEMORY_FILE, [])
    m.append({"fact": fact, "at": datetime.datetime.now().isoformat(timespec="minutes")})
    _save(MEMORY_FILE, m)
    return {"ok": True}


@safe
def recall(query: str = "") -> dict:
    """Search long-term memory for facts about the user (empty query = everything)."""
    m = _load(MEMORY_FILE, [])
    q = query.lower()
    return {"ok": True, "facts": [x["fact"] for x in m if not q or any(w in x["fact"].lower() for w in q.split())]}


@safe
def forget(text: str) -> dict:
    """Delete memories containing this text."""
    m = _load(MEMORY_FILE, [])
    keep = [x for x in m if text.lower() not in x["fact"].lower()]
    _save(MEMORY_FILE, keep)
    return {"ok": True, "deleted": len(m) - len(keep)}


@safe
def add_note(note: str) -> dict:
    """Save a quick note / to-do item."""
    n = _load(NOTES_FILE, [])
    n.append({"note": note, "at": datetime.datetime.now().strftime("%Y-%m-%d %H:%M"), "done": False})
    _save(NOTES_FILE, n)
    return {"ok": True, "count": len(n)}


@safe
def list_notes() -> dict:
    """Show saved notes / to-do items with their numbers."""
    n = _load(NOTES_FILE, [])
    return {"ok": True, "notes": [f"{i + 1}. {'[done] ' if x['done'] else ''}{x['note']} ({x['at']})" for i, x in enumerate(n)]}


@safe
def complete_note(number: int) -> dict:
    """Mark a note / to-do item as done by its number."""
    n = _load(NOTES_FILE, [])
    n[number - 1]["done"] = True
    _save(NOTES_FILE, n)
    return {"ok": True}


@safe
def delete_note(number: int) -> dict:
    """Delete a note by its number."""
    n = _load(NOTES_FILE, [])
    n.pop(number - 1)
    _save(NOTES_FILE, n)
    return {"ok": True}


# ------------------------------------------------------ reminders & timers
_TIMERS = []


@safe
def set_reminder(message: str, minutes_from_now: float = 0, at_time: str = "") -> dict:
    """Set a reminder: after some minutes, OR at a clock time today/tomorrow like '17:30' (24h). Saathi will pop up and speak it."""
    if at_time:
        hh, mm = [int(x) for x in re.findall(r"\d+", at_time)[:2]]
        now = datetime.datetime.now()
        t = now.replace(hour=hh, minute=mm, second=0, microsecond=0)
        if t <= now:
            t += datetime.timedelta(days=1)
        secs = (t - now).total_seconds()
    else:
        secs = float(minutes_from_now) * 60
    tm = threading.Timer(max(1, secs), lambda: HOOKS["notify"]("Reminder", message))
    tm.daemon = True
    tm.start()
    when = (datetime.datetime.now() + datetime.timedelta(seconds=secs)).strftime("%I:%M %p")
    _TIMERS.append((tm, message, time.time() + secs))
    return {"ok": True, "will_ring_at": when, "note": "Saathi app khula rehna chahiye."}


@safe
def set_timer(minutes: float, label: str = "Timer") -> dict:
    """Start a countdown timer for some minutes."""
    tm = threading.Timer(max(1, minutes * 60), lambda: HOOKS["notify"](label, f"{label} poora hua ({minutes} min)"))
    tm.daemon = True
    tm.start()
    _TIMERS.append((tm, label, time.time() + minutes * 60))
    return {"ok": True}


@safe
def cancel_all_timers() -> dict:
    """Cancel all reminders and timers."""
    for t, _, _ in _TIMERS:
        t.cancel()
    n = len(_TIMERS)
    _TIMERS.clear()
    return {"ok": True, "cancelled": n}


# ----------------------------------------------------------- utilities
@safe
def calculate(expression: str) -> dict:
    """Calculate a math expression exactly, e.g. '1250*12*0.18' or 'sqrt(144)+2**10'."""
    import math
    allowed = {k: getattr(math, k) for k in dir(math) if not k.startswith("_")}
    allowed.update(abs=abs, round=round, min=min, max=max, sum=sum)
    if re.search(r"[a-zA-Z_]{2,}", expression) and not all(w in allowed for w in re.findall(r"[a-zA-Z_]+", expression)):
        return {"ok": False, "error": "unsupported expression"}
    return {"ok": True, "result": eval(expression, {"__builtins__": {}}, allowed)}  # noqa: S307


@safe
def currency_convert(amount: float, from_currency: str, to_currency: str) -> dict:
    """Convert money between currencies using today's rate, e.g. 100 USD to INR."""
    f, t = from_currency.upper(), to_currency.upper()
    data = json.loads(_get(f"https://open.er-api.com/v6/latest/{f}"))
    rate = data["rates"][t]
    return {"ok": True, "result": round(amount * rate, 2), "rate": rate, "updated": data.get("time_last_update_utc")}


@safe
def run_powershell(command: str) -> dict:
    """Run a PowerShell command on the PC and return its output. Only for things no other tool can do; the user is asked first."""
    if not HOOKS["confirm"](f"Yeh command chalana hai?\n\n{command}"):
        return {"ok": False, "error": "cancelled"}
    return {"ok": True, "output": _ps(command, timeout=120)[:6000]}


@safe
def installed_apps(filter_text: str = "") -> dict:
    """List installed programs (optionally filtered by name)."""
    out = _ps("Get-ItemProperty HKLM:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\*,"
              "HKLM:\\Software\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\*,"
              "HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\* -ErrorAction SilentlyContinue"
              " | Where-Object DisplayName | Select-Object -ExpandProperty DisplayName | Sort-Object -Unique")
    apps = [a.strip() for a in out.splitlines() if a.strip() and filter_text.lower() in a.lower()]
    return {"ok": True, "apps": apps[:150]}


@safe
def print_file(path: str) -> dict:
    """Send a file (PDF, DOCX, TXT) to the default printer (asks the user first)."""
    p = _path(path)
    if not HOOKS["confirm"](f"Yeh file print karni hai?\n{p}"):
        return {"ok": False, "error": "cancelled"}
    os.startfile(p, "print")
    return {"ok": True}


# ======================================================= v0.3.0: naye tools
# ---------------------------------------------------------------- windows+
@safe
def restore_window(title: str) -> dict:
    """Restore a minimized or maximized window to its normal size."""
    _win(title).restore()
    return {"ok": True}


@safe
def snap_window(title: str, side: str = "left") -> dict:
    """Snap a window to the 'left' or 'right' half of the screen ('up' = maximize, 'down' = restore)."""
    w = _win(title)
    if w.isMinimized:
        w.restore()
    try:
        w.activate()
    except Exception:
        pass
    time.sleep(0.3)
    side = side.lower().strip()
    _gui().hotkey("win", side if side in ("left", "right", "up", "down") else "left")
    return {"ok": True}


@safe
def switch_window() -> dict:
    """Switch to the previously used window (like Alt+Tab)."""
    _gui().hotkey("alt", "tab")
    return {"ok": True}


@safe
def always_on_top(title: str, on: bool = True) -> dict:
    """Keep a window always on top of other windows (on=true) or release it (on=false)."""
    import ctypes
    w = _win(title)
    f = ctypes.windll.user32.SetWindowPos
    f.argtypes = [ctypes.c_void_p, ctypes.c_ssize_t, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_uint]
    f(w._hWnd, -1 if on else -2, 0, 0, 0, 0, 0x0001 | 0x0002)
    return {"ok": True, "window": w.title}


@safe
def move_mouse(x: int, y: int) -> dict:
    """Move the mouse pointer to screen coordinates x,y (without clicking)."""
    _gui().moveTo(x, y, duration=0.2)
    return {"ok": True}


@safe
def get_selected_text() -> dict:
    """Copy and return the text the user has selected (highlighted) in the active window."""
    import pyperclip
    old = ""
    try:
        old = pyperclip.paste()
    except Exception:
        pass
    pyperclip.copy("")
    _gui().hotkey("ctrl", "c")
    time.sleep(0.35)
    t = pyperclip.paste()
    try:
        pyperclip.copy(old)
    except Exception:
        pass
    return {"ok": bool(t), "text": t[:6000]} if t else {"ok": False, "error": "Kuch select nahi tha"}


# ------------------------------------------------------------ files & docs+
_MIME = {".png": "image/png", ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".webp": "image/webp",
         ".gif": "image/gif", ".bmp": "image/bmp", ".heic": "image/heic", ".pdf": "application/pdf"}


@safe
def describe_image(path: str, question: str = "Describe this image in detail.") -> dict:
    """Look at an image or scanned PDF file on the PC and answer a question about it (read text, describe a photo, check a document)."""
    if not HOOKS["vision"]:
        return {"ok": False, "error": "vision not ready"}
    p = _path(path)
    with open(p, "rb") as f:
        data = f.read()
    return {"ok": True, "answer": HOOKS["vision"](data, question, _MIME.get(os.path.splitext(p)[1].lower(), "image/png"))}


@safe
def read_pdf(path: str, from_page: int = 1, to_page: int = 10) -> dict:
    """Read the text of selected pages of a PDF (pages start at 1). Use for long PDFs."""
    from pypdf import PdfReader
    r = PdfReader(_path(path))
    a, b = max(1, from_page), min(len(r.pages), max(from_page, to_page))
    text = "\n".join(f"[page {i}]\n" + (r.pages[i - 1].extract_text() or "") for i in range(a, b + 1))
    return {"ok": True, "total_pages": len(r.pages), "text": text[:12000]}


@safe
def download_file(url: str, folder: str = "Downloads") -> dict:
    """Download a file from a web link into a folder (default Downloads)."""
    if not re.match(r"^[a-z]+://", url):
        url = "https://" + url
    d = _path(folder)
    os.makedirs(d, exist_ok=True)
    name = os.path.basename(urllib.parse.urlparse(url).path) or "download"
    name = re.sub(r'[<>:"/\\|?*]', "_", urllib.parse.unquote(name))[:120]
    dest = os.path.join(d, name)
    req = urllib.request.Request(url, headers=_UA)
    with urllib.request.urlopen(req, timeout=60) as r, open(dest, "wb") as f:
        shutil.copyfileobj(r, f)
    return {"ok": True, "path": dest, "size_kb": os.path.getsize(dest) // 1024}


@safe
def recent_files(folder: str = "Downloads", count: int = 10) -> dict:
    """List the most recently changed files in a folder, newest first."""
    p = _path(folder)
    files = [os.path.join(p, f) for f in os.listdir(p) if os.path.isfile(os.path.join(p, f))]
    files.sort(key=os.path.getmtime, reverse=True)
    return {"ok": True, "files": [f"{os.path.basename(f)} ({time.strftime('%d %b %H:%M', time.localtime(os.path.getmtime(f)))})"
                                  for f in files[:max(1, count)]]}


def _walk_files(root):
    for dp, dns, fns in os.walk(root):
        dns[:] = [d for d in dns if not d.startswith(".") and d not in ("node_modules", "AppData")]
        for f in fns:
            yield os.path.join(dp, f)


@safe
def folder_size(path: str) -> dict:
    """Get the total size of a folder and how many files it has."""
    total = n = 0
    for f in _walk_files(_path(path)):
        try:
            total += os.path.getsize(f)
            n += 1
        except Exception:
            pass
    return {"ok": True, "size_mb": round(total / 2**20, 1), "files": n}


@safe
def find_large_files(folder: str = "Downloads", count: int = 10) -> dict:
    """Find the biggest files inside a folder (to free up space)."""
    sizes = []
    for f in _walk_files(_path(folder)):
        try:
            sizes.append((os.path.getsize(f), f))
        except Exception:
            pass
    sizes.sort(reverse=True)
    return {"ok": True, "files": [f"{s // 2**20} MB  {f}" for s, f in sizes[:max(1, count)]]}


@safe
def create_excel(path: str, csv_text: str) -> dict:
    """Create an Excel .xlsx file from CSV text (first line = column headings), e.g. a marks list, fee list or expense sheet."""
    import csv
    import io
    import openpyxl
    from openpyxl.styles import Font
    p = _path(path if path.lower().endswith(".xlsx") else path + ".xlsx")
    os.makedirs(os.path.dirname(p), exist_ok=True)
    wb = openpyxl.Workbook()
    ws = wb.active
    for row in csv.reader(io.StringIO(csv_text.strip())):
        vals = []
        for v in row:
            v = v.strip()
            try:
                vals.append(int(v) if re.fullmatch(r"-?\d+", v) else float(v) if re.fullmatch(r"-?\d*\.\d+", v) else v)
            except ValueError:
                vals.append(v)
        ws.append(vals)
    for c in ws[1]:
        c.font = Font(bold=True)
    for col in ws.columns:
        ws.column_dimensions[col[0].column_letter].width = min(50, max(len(str(c.value or "")) for c in col) + 2)
    wb.save(p)
    return {"ok": True, "path": p, "rows": ws.max_row}


# ------------------------------------------------------------- processes
@safe
@needs_ok(lambda name: f"'{name}' ko zabardasti band (kill) karna hai? Bina save kiya kaam kho sakta hai.")
def kill_process(name: str) -> dict:
    """Force-stop a running program by its process name or PID (asks the user first)."""
    import psutil
    if name.strip().isdigit():
        psutil.Process(int(name)).kill()
        return {"ok": True}
    exe = name.strip() if name.lower().endswith(".exe") else name.strip() + ".exe"
    out = subprocess.run(["taskkill", "/IM", exe, "/F"], capture_output=True, text=True,
                         creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    return {"ok": out.returncode == 0, "detail": (out.stdout or out.stderr).strip()}


@safe
@needs_ok("Windows se Sign out karna hai? Saare khule kaam band ho jayenge.")
def sign_out() -> dict:
    """Sign out (log off) of Windows (asks the user first)."""
    subprocess.run(["shutdown", "/l"])
    return {"ok": True}


# ------------------------------------------------------- network & device
@safe
def wifi_connect(name: str) -> dict:
    """Connect to a saved Wi-Fi network by its name (SSID)."""
    out = subprocess.run(["netsh", "wlan", "connect", f"name={name}"], capture_output=True, text=True,
                         creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    return {"ok": out.returncode == 0, "detail": (out.stdout or out.stderr).strip()}


@safe
def wifi_disconnect() -> dict:
    """Disconnect the PC from the current Wi-Fi network."""
    out = subprocess.run(["netsh", "wlan", "disconnect"], capture_output=True, text=True,
                         creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    return {"ok": out.returncode == 0, "detail": (out.stdout or out.stderr).strip()}


@safe
def bluetooth_devices() -> dict:
    """List Bluetooth devices known to the PC and their status. (To switch Bluetooth on/off use quick_settings or open_settings('bluetooth').)"""
    out = _ps("Get-PnpDevice -Class Bluetooth -ErrorAction SilentlyContinue | Where-Object FriendlyName | "
              "ForEach-Object { $_.Status + ' | ' + $_.FriendlyName }")
    return {"ok": True, "devices": [l.strip() for l in out.splitlines() if "|" in l][:40]}


@safe
def quick_settings() -> dict:
    """Open the Windows quick settings panel (Wi-Fi, Bluetooth, airplane mode, night light, battery saver toggles)."""
    _gui().hotkey("win", "a")
    return {"ok": True}


@safe
def battery_status() -> dict:
    """Get battery percent, charging state and time left."""
    import psutil
    b = psutil.sensors_battery()
    if not b:
        return {"ok": True, "battery": "Is PC mein battery nahi hai (desktop)"}
    left = None if b.power_plugged or b.secsleft < 0 else f"{b.secsleft // 3600}h {b.secsleft % 3600 // 60}m"
    return {"ok": True, "percent": b.percent, "charging": bool(b.power_plugged), "time_left": left}


@safe
def ip_info() -> dict:
    """Get the PC's local IP, public IP and approximate internet location/provider."""
    import socket
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("8.8.8.8", 80))
        local = s.getsockname()[0]
    finally:
        s.close()
    pub = json.loads(_get("https://ipinfo.io/json", timeout=8))
    return {"ok": True, "local_ip": local, "public_ip": pub.get("ip"), "city": pub.get("city"),
            "region": pub.get("region"), "provider": pub.get("org")}


@safe
def ping_host(host: str = "google.com") -> dict:
    """Ping a website or IP to check the internet connection and delay."""
    out = subprocess.run(["ping", "-n", "4", host], capture_output=True, text=True, timeout=30,
                         creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)).stdout
    return {"ok": "TTL=" in out.upper(), "summary": "\n".join(out.strip().splitlines()[-3:])}


@safe
def get_volume() -> dict:
    """Get the current system volume percent and mute state."""
    from pycaw.pycaw import AudioUtilities
    vol = AudioUtilities.GetSpeakers().EndpointVolume
    return {"ok": True, "volume": round(vol.GetMasterVolumeLevelScalar() * 100), "muted": bool(vol.GetMute())}


@safe
def set_dark_mode(on: bool = True) -> dict:
    """Switch Windows apps and taskbar to dark mode (on=true) or light mode (on=false)."""
    import winreg
    k = winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize", 0,
                       winreg.KEY_SET_VALUE)
    for n in ("AppsUseLightTheme", "SystemUsesLightTheme"):
        winreg.SetValueEx(k, n, 0, winreg.REG_DWORD, 0 if on else 1)
    winreg.CloseKey(k)
    return {"ok": True, "dark": on}


@safe
def screen_off() -> dict:
    """Turn off the monitor/display to save power (moving the mouse turns it back on)."""
    import ctypes
    ctypes.windll.user32.PostMessageW(0xFFFF, 0x0112, 0xF170, 2)
    return {"ok": True}


@safe
def set_wallpaper(path: str) -> dict:
    """Set a picture file as the desktop wallpaper."""
    import ctypes
    p = _path(path)
    if not os.path.isfile(p):
        return {"ok": False, "error": "File nahi mili"}
    ctypes.windll.user32.SystemParametersInfoW(20, 0, p, 3)
    return {"ok": True}


# ------------------------------------------------------- knowledge & fun
_LANGS = {"hindi": "hi", "english": "en", "urdu": "ur", "bengali": "bn", "bangla": "bn", "tamil": "ta", "telugu": "te",
          "marathi": "mr", "gujarati": "gu", "punjabi": "pa", "kannada": "kn", "malayalam": "ml", "odia": "or",
          "nepali": "ne", "maithili": "mai", "bhojpuri": "bho", "sanskrit": "sa", "arabic": "ar", "french": "fr",
          "spanish": "es", "german": "de", "japanese": "ja", "chinese": "zh-CN", "russian": "ru"}


@safe
def translate_text(text: str, to_language: str = "hi") -> dict:
    """Translate text into another language (name or code: hindi/hi, english/en, urdu, bengali, maithili, bhojpuri, ...)."""
    tl = _LANGS.get(to_language.lower().strip(), to_language.strip())
    try:
        data = json.loads(_get("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&dt=t&tl="
                           + urllib.parse.quote(tl) + "&q=" + urllib.parse.quote(text[:4500])))
    except Exception as e:  # noqa
        return {"ok": False, "error": str(e), "hint": "Translate it yourself instead."}
    out = "".join(s[0] for s in data[0] if s and s[0])
    return {"ok": True, "translation": out, "from": data[2] if len(data) > 2 else "?"}


@safe
def define_word(word: str) -> dict:
    """Dictionary: meaning, part of speech and example of an English word."""
    data = json.loads(_get("https://api.dictionaryapi.dev/api/v2/entries/en/" + urllib.parse.quote(word.strip())))
    out = []
    for m in data[0].get("meanings", [])[:3]:
        d = m["definitions"][0]
        out.append({"type": m.get("partOfSpeech"), "meaning": d.get("definition"), "example": d.get("example")})
    return {"ok": True, "word": data[0].get("word"), "phonetic": data[0].get("phonetic"), "meanings": out}


@safe
def tell_joke() -> dict:
    """Get a random clean joke (you may retell it in Hindi)."""
    j = json.loads(_get("https://v2.jokeapi.dev/joke/Any?safe-mode&type=single"))
    return {"ok": True, "joke": j.get("joke")}


@safe
def random_quote() -> dict:
    """Get a random motivational quote with its author."""
    j = json.loads(_get("https://zenquotes.io/api/random"))[0]
    return {"ok": True, "quote": j.get("q"), "author": j.get("a")}


@safe
def world_time(city: str) -> dict:
    """Current local time and date in any city of the world (e.g. 'Dubai', 'New York', 'London')."""
    from zoneinfo import ZoneInfo
    g = json.loads(_get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + urllib.parse.quote(city)))
    if not g.get("results"):
        return {"ok": False, "error": "City nahi mila"}
    r = g["results"][0]
    n = datetime.datetime.now(ZoneInfo(r["timezone"]))
    return {"ok": True, "place": f"{r['name']}, {r.get('country', '')}", "time": n.strftime("%I:%M %p"),
            "date": n.strftime("%A %d %B %Y"), "timezone": r["timezone"]}


@safe
def stock_price(symbol: str) -> dict:
    """Live share/index price. NSE stocks end with .NS (RELIANCE.NS, TCS.NS, SBIN.NS); Nifty 50 = ^NSEI, Sensex = ^BSESN; also USD/INR = INR=X, gold = GC=F."""
    data = json.loads(_get("https://query1.finance.yahoo.com/v8/finance/chart/" + urllib.parse.quote(symbol.strip().upper())))
    m = data["chart"]["result"][0]["meta"]
    p, prev = m.get("regularMarketPrice"), m.get("chartPreviousClose") or m.get("previousClose")
    ch = round((p - prev) / prev * 100, 2) if p and prev else None
    return {"ok": True, "symbol": m.get("symbol"), "price": p, "currency": m.get("currency"), "change_percent": ch,
            "exchange": m.get("exchangeName")}


_UNITS = {
    "length": {"m": 1, "km": 1000, "cm": 0.01, "mm": 0.001, "mile": 1609.344, "yard": 0.9144, "ft": 0.3048,
               "inch": 0.0254, "nmi": 1852},
    "mass": {"kg": 1, "g": 0.001, "mg": 1e-6, "tonne": 1000, "quintal": 100, "lb": 0.45359237, "oz": 0.0283495},
    "volume": {"l": 1, "ml": 0.001, "gallon": 3.785411784, "cup": 0.24, "m3": 1000},
    "area": {"m2": 1, "km2": 1e6, "hectare": 1e4, "acre": 4046.8564224, "sqft": 0.09290304, "katha": 126.45, "bigha": 2529.0},
    "speed": {"m/s": 1, "km/h": 1 / 3.6, "mph": 0.44704, "knot": 0.514444},
    "data": {"b": 1, "kb": 1024, "mb": 1024 ** 2, "gb": 1024 ** 3, "tb": 1024 ** 4},
    "time": {"s": 1, "min": 60, "h": 3600, "day": 86400, "week": 604800, "year": 31557600},
}
_UALIAS = {"meter": "m", "metre": "m", "meters": "m", "kilometer": "km", "kilometre": "km", "kms": "km",
           "centimeter": "cm", "millimeter": "mm", "miles": "mile", "yards": "yard", "foot": "ft", "feet": "ft",
           "inches": "inch", "in": "inch", "kilogram": "kg", "kilo": "kg", "kgs": "kg", "gram": "g", "grams": "g",
           "ton": "tonne", "tons": "tonne", "pound": "lb", "pounds": "lb", "lbs": "lb", "ounce": "oz", "litre": "l",
           "liter": "l", "litres": "l", "liters": "l", "millilitre": "ml", "milliliter": "ml", "gallons": "gallon",
           "sq m": "m2", "square meter": "m2", "sq km": "km2", "acres": "acre", "square feet": "sqft", "sq ft": "sqft",
           "kmph": "km/h", "kph": "km/h", "byte": "b", "bytes": "b", "second": "s", "seconds": "s", "sec": "s",
           "minute": "min", "minutes": "min", "hour": "h", "hours": "h", "hr": "h", "days": "day", "weeks": "week",
           "years": "year", "celsius": "c", "°c": "c", "fahrenheit": "f", "°f": "f", "kelvin": "k"}


@safe
def unit_convert(value: float, from_unit: str, to_unit: str) -> dict:
    """Convert units: length (km, mile, ft, inch), weight (kg, g, lb, quintal), volume (l, ml, gallon), area (acre, hectare, sqft, bigha, katha), speed, data (MB, GB), time, temperature (c, f, k)."""
    f = _UALIAS.get(from_unit.lower().strip(), from_unit.lower().strip())
    t = _UALIAS.get(to_unit.lower().strip(), to_unit.lower().strip())
    if f in "cfk" and t in "cfk" and len(f) == len(t) == 1:
        c = value if f == "c" else (value - 32) * 5 / 9 if f == "f" else value - 273.15
        out = c if t == "c" else c * 9 / 5 + 32 if t == "f" else c + 273.15
        return {"ok": True, "result": round(out, 2)}
    for kind, tab in _UNITS.items():
        if f in tab and t in tab:
            note = "bigha/katha size varies by region (Bihar values used)" if {"bigha", "katha"} & {f, t} else None
            return {"ok": True, "result": round(value * tab[f] / tab[t], 6), "kind": kind, "note": note}
    return {"ok": False, "error": f"'{from_unit}' se '{to_unit}' convert nahi kar sakta"}


@safe
def date_math(start_date: str = "", add_days: int = 0, end_date: str = "") -> dict:
    """Date calculator. With end_date: days between start_date and end_date. With add_days: the date that many days after (or before, if negative) start_date. Dates as YYYY-MM-DD; empty start_date = today."""
    p = lambda s: datetime.datetime.strptime(s.strip(), "%Y-%m-%d").date()
    a = p(start_date) if start_date.strip() else datetime.date.today()
    if end_date.strip():
        return {"ok": True, "days": (p(end_date) - a).days}
    d = a + datetime.timedelta(days=add_days)
    return {"ok": True, "date": d.isoformat(), "day": d.strftime("%A")}


@safe
def random_pick(kind: str = "coin", maximum: int = 6) -> dict:
    """Toss a coin ('coin'), roll a dice ('dice') or pick a random number from 1 to maximum ('number')."""
    import random
    k = kind.lower()
    if k.startswith("coin"):
        return {"ok": True, "result": random.choice(["Heads (Chit)", "Tails (Pat)"])}
    return {"ok": True, "result": random.randint(1, 6 if k.startswith("dice") else max(1, maximum))}


@safe
def generate_password(length: int = 14) -> dict:
    """Generate a strong random password (also copied to the clipboard)."""
    import secrets
    import string
    import pyperclip
    chars = string.ascii_letters + string.digits + "@#$%&*!?"
    while True:
        pw = "".join(secrets.choice(chars) for _ in range(max(8, min(64, length))))
        if any(c.isdigit() for c in pw) and any(c.isupper() for c in pw) and any(c in "@#$%&*!?" for c in pw):
            break
    pyperclip.copy(pw)
    return {"ok": True, "password": pw, "copied": True}


_SW = {"start": None, "laps": []}


@safe
def stopwatch(action: str = "start") -> dict:
    """Stopwatch: 'start', 'lap', 'stop' or 'status'."""
    a = action.lower()
    now = time.time()
    if a == "start" or _SW["start"] is None:
        _SW.update(start=now, laps=[])
        return {"ok": True, "started": True}
    el = round(now - _SW["start"], 1)
    if a == "lap":
        _SW["laps"].append(el)
    if a == "stop":
        _SW["start"] = None
    return {"ok": True, "elapsed_seconds": el, "laps": _SW["laps"]}


@safe
def list_reminders() -> dict:
    """List the reminders and timers that are still waiting to ring."""
    now = time.time()
    left = [(lbl, at) for t, lbl, at in _TIMERS if t.is_alive() and at > now]
    return {"ok": True, "pending": [f"{lbl} — {time.strftime('%I:%M %p', time.localtime(at))}" for lbl, at in left]}


# ------------------------------------------------------- music & messages
@safe
def spotify_play(query: str) -> dict:
    """Search and open a song/artist/playlist in Spotify (app if installed, else web)."""
    try:
        os.startfile("spotify:search:" + urllib.parse.quote(query))
    except Exception:
        webbrowser.open("https://open.spotify.com/search/" + urllib.parse.quote(query))
    return {"ok": True}


@safe
def play_local_music(query: str = "") -> dict:
    """Play a song saved on the PC (Music/Downloads folders) whose file name matches the query; empty = a random song."""
    import random
    exts = (".mp3", ".m4a", ".wav", ".aac", ".flac", ".ogg", ".wma")
    songs = [f for r in ("Music", "Downloads", "Desktop") if os.path.isdir(_path(r))
             for f in _walk_files(_path(r)) if f.lower().endswith(exts)]
    q = query.lower().strip()
    hits = [f for f in songs if q in os.path.basename(f).lower()] if q else songs
    if not hits:
        return {"ok": False, "error": "Aisa koi gaana PC par nahi mila"}
    pick = random.choice(hits) if not q else hits[0]
    os.startfile(pick)
    return {"ok": True, "playing": os.path.basename(pick)}


@safe
def whatsapp_web_message(phone: str, message: str) -> dict:
    """Open WhatsApp Web in the browser with a chat to this number and the message typed in (user presses send)."""
    num = re.sub(r"\D", "", phone)
    if len(num) == 10:
        num = "91" + num
    webbrowser.open(f"https://web.whatsapp.com/send?phone={num}&text={urllib.parse.quote(message)}")
    return {"ok": True}


@safe
def compose_email(to: str, subject: str = "", body: str = "") -> dict:
    """Open a new email in the PC's default mail app (Outlook/Mail) via mailto, with fields filled (user presses send)."""
    os.startfile("mailto:" + urllib.parse.quote(to) + "?subject=" + urllib.parse.quote(subject) +
                 "&body=" + urllib.parse.quote(body))
    return {"ok": True}


ALL_TOOLS = [
    open_app, close_app, list_running_apps, installed_apps, kill_process,
    open_website, google_search, web_search_results, read_webpage, youtube_search, youtube_play, open_maps,
    wikipedia_summary, news_headlines, weather, send_email, compose_email, whatsapp_message, whatsapp_web_message,
    type_text, press_keys, mouse_click, move_mouse, scroll, click_on_text, get_selected_text,
    focus_window, minimize_window, maximize_window, restore_window, snap_window, switch_window, always_on_top, close_window,
    describe_screen, describe_image, take_screenshot, screen_size,
    system_info, battery_status, top_processes, network_info, wifi_networks, wifi_connect, wifi_disconnect,
    bluetooth_devices, quick_settings, ip_info, ping_host, current_datetime, world_time, open_settings,
    lock_pc, screen_off, sleep_pc, shutdown_pc, restart_pc, sign_out, cancel_shutdown, empty_recycle_bin, clean_temp_files,
    media_control, set_volume, get_volume, change_volume, mute_volume, set_brightness, set_dark_mode, set_wallpaper,
    spotify_play, play_local_music,
    list_folder, search_files, recent_files, folder_size, find_large_files, open_path, read_text_file, read_pdf,
    write_text_file, create_excel, create_folder, move_or_rename, copy_file, delete_path, organize_folder,
    zip_folder, unzip_file, download_file, print_file,
    get_clipboard, set_clipboard,
    remember, recall, forget, add_note, list_notes, complete_note, delete_note,
    set_reminder, set_timer, list_reminders, cancel_all_timers, stopwatch,
    calculate, currency_convert, unit_convert, date_math, translate_text, define_word, stock_price,
    tell_joke, random_quote, random_pick, generate_password, run_powershell,
]
