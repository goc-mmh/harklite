"""Saathi AI - Windows ke liye Hindi/English voice assistant (Gemini se chalta hai)."""
import asyncio
import random
import socket
import urllib.parse
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
import ctypes
import io
import json
import os
import queue
import re
import sys
import tempfile
import threading
import time
import traceback
import wave
import tkinter as tk
from tkinter import messagebox, scrolledtext, simpledialog

import tools

APP_NAME = "Saathi AI"
VERSION = "0.2.1"
PORT = 8765
CFG_FILE = os.path.join(tools.APP_DIR, "config.json")
LOG_FILE = os.path.join(tools.APP_DIR, "saathi.log")
DEFAULT_CFG = {"api_key": "", "model": "gemini-3.5-flash-lite", "voice": "hi-IN-SwaraNeural", "speak": True, "user_name": ""}

SYSTEM_PROMPT = """You are Saathi, a friendly voice assistant that controls the user's Windows PC.
- Reply in the user's language: Hindi, English or Hinglish (Hindi in Devanagari or Roman as they used).
- Keep spoken replies short (1-3 sentences). No markdown, no bullet symbols, no emojis.
- Use the tools to actually do things. Chain several tools when needed (e.g. open_app then type_text).
- For current facts (news, prices, results, dates of exams) use web_search_results / read_webpage, do not guess.
- Before typing into an app, make sure it is open and focused (open_app or focus_window, then wait is automatic).
- When the user tells you something lasting about themselves, save it with remember().
- Never invent that a task succeeded; if a tool returns ok=false, say what failed.
Current date/time: {now}
User's name: {name}
What you remember about the user:
{memory}
"""


def log(msg):
    try:
        with open(LOG_FILE, "a", encoding="utf8") as f:
            f.write(time.strftime("%Y-%m-%d %H:%M:%S ") + msg + "\n")
    except Exception:
        pass


def load_cfg():
    cfg = dict(DEFAULT_CFG)
    try:
        with open(CFG_FILE, encoding="utf8") as f:
            cfg.update(json.load(f))
    except Exception:
        pass
    return cfg


def save_cfg(cfg):
    with open(CFG_FILE, "w", encoding="utf8") as f:
        json.dump(cfg, f, indent=1)


# ------------------------------------------------------------------ audio
class Recorder:
    RATE = 16000

    def __init__(self):
        self.frames, self.stream = [], None

    def start(self):
        import sounddevice as sd
        self.frames = []
        self.stream = sd.InputStream(samplerate=self.RATE, channels=1, dtype="int16",
                                     callback=lambda d, *_: self.frames.append(bytes(d)))
        self.stream.start()

    def stop(self):
        if self.stream:
            self.stream.stop()
            self.stream.close()
            self.stream = None
        buf = io.BytesIO()
        with wave.open(buf, "wb") as w:
            w.setnchannels(1)
            w.setsampwidth(2)
            w.setframerate(self.RATE)
            w.writeframes(b"".join(self.frames))
        secs = len(b"".join(self.frames)) / 2 / self.RATE
        return buf.getvalue(), secs


class Speaker:
    def __init__(self, cfg):
        self.cfg = cfg
        self.q = queue.Queue()
        self.alias = None
        threading.Thread(target=self._loop, daemon=True).start()

    def say(self, text):
        text = re.sub(r"[*#_`>\[\]]", "", text or "").strip()
        if text and self.cfg.get("speak", True):
            self.q.put(text[:1500])

    def stop(self):
        while not self.q.empty():
            try:
                self.q.get_nowait()
            except Exception:
                break
        if self.alias:
            self._mci(f"stop {self.alias}")

    @staticmethod
    def _mci(cmd):
        buf = ctypes.create_unicode_buffer(256)
        ctypes.windll.winmm.mciSendStringW(cmd, buf, 255, 0)
        return buf.value

    def _loop(self):
        while True:
            text = self.q.get()
            try:
                self._edge(text)
            except Exception as e:
                log(f"edge-tts failed: {e}; using offline voice")
                try:
                    import pyttsx3
                    eng = pyttsx3.init()
                    eng.say(text)
                    eng.runAndWait()
                except Exception as e2:
                    log(f"pyttsx3 failed: {e2}")

    def _edge(self, text):
        import edge_tts
        path = os.path.join(tempfile.gettempdir(), f"saathi_{int(time.time() * 1000)}.mp3")
        asyncio.run(edge_tts.Communicate(text, self.cfg.get("voice") or DEFAULT_CFG["voice"]).save(path))
        self.alias = "saathi" + str(int(time.time() * 1000) % 100000)
        self._mci(f'open "{path}" type mpegvideo alias {self.alias}')
        self._mci(f"play {self.alias} wait")
        self._mci(f"close {self.alias}")
        self.alias = None
        try:
            os.remove(path)
        except Exception:
            pass


# ------------------------------------------------------------------ brain
class Brain:
    def __init__(self, cfg):
        self.cfg = cfg
        self.chat = None
        self.client = None
        self.lock = threading.Lock()

    def reset(self):
        from google import genai
        from google.genai import types
        self.client = genai.Client(api_key=self.cfg["api_key"])
        prompt = SYSTEM_PROMPT.format(now=time.strftime("%Y-%m-%d %A %I:%M %p"), name=self.cfg.get("user_name") or "unknown",
                                      memory=tools.memory_text() or "(nothing yet)")
        self.chat = self.client.chats.create(
            model=self.cfg["model"],
            config=types.GenerateContentConfig(
                system_instruction=prompt,
                tools=tools.ALL_TOOLS,
                automatic_function_calling=types.AutomaticFunctionCallingConfig(maximum_remote_calls=25),
                temperature=0.4,
            ),
        )

    def vision(self, image_bytes, question):
        from google.genai import types
        r = self.client.models.generate_content(
            model=self.cfg["model"],
            contents=[types.Part.from_bytes(data=image_bytes, mime_type="image/png"), question])
        return r.text or ""

    def ask(self, text=None, audio=None):
        with self.lock:
            try:
                return self._ask(text, audio)
            except Exception as e:
                # Purana model band ho gaya ho to Google jo naya model bataye, wahi le lo
                m = re.search(r"use (?:models/)?(gemini-[\w.-]+)", str(e))
                if "NOT_FOUND" in str(e) and m and m.group(1) != self.cfg["model"]:
                    self.cfg["model"] = m.group(1)
                    save_cfg(self.cfg)
                    self.chat = None
                    return self._ask(text, audio)
                raise

    def _ask(self, text=None, audio=None):
        from google.genai import types
        if self.chat is None:
            self.reset()
        parts = []
        if audio:
            parts.append(types.Part.from_bytes(data=audio, mime_type="audio/wav"))
            parts.append("Yeh user ki awaz (voice command) hai. Pehli line mein likho 'Aapne kaha: <jo suna>' "
                         "phir kaam karo aur chhota jawab do.")
        if text:
            parts.append(text)
        r = self.chat.send_message(parts)
        return (r.text or "").strip()


# --------------------------------------------------------------------- UI
BG, PANEL, FG, ACC, MUTED = "#0f1115", "#181b22", "#e8e8e8", "#7c5cff", "#8a8f98"


class App:
    def __init__(self):
        self.cfg = load_cfg()
        self.root = tk.Tk()
        self.root.title(f"{APP_NAME} {VERSION}")
        self.root.geometry("560x720")
        self.root.configure(bg=BG)
        try:
            self.root.iconbitmap(os.path.join(getattr(sys, "_MEIPASS", os.path.dirname(__file__)), "saathi.ico"))
        except Exception:
            pass
        self.brain = Brain(self.cfg)
        self.speaker = Speaker(self.cfg)
        self.rec = Recorder()
        self.recording = False
        self.busy = False
        tools.HOOKS["confirm"] = self.confirm
        tools.HOOKS["notify"] = self.notify
        tools.HOOKS["vision"] = lambda img, q: self.brain.vision(img, q)
        if not self.cfg.get("pair_code"):
            self.cfg["pair_code"] = f"{random.randint(0, 999999):06d}"
            save_cfg(self.cfg)
        self._build()
        self.start_server()
        self.root.bind("<F2>", lambda e: self.toggle_mic())
        self.root.after(300, self.first_run)

    # ---------- layout
    def _build(self):
        top = tk.Frame(self.root, bg=BG)
        top.pack(fill="x", padx=14, pady=(12, 4))
        tk.Label(top, text="Saathi AI", bg=BG, fg=FG, font=("Segoe UI Semibold", 18)).pack(side="left")
        self.status = tk.Label(top, text="Taiyaar", bg=BG, fg=MUTED, font=("Segoe UI", 10))
        self.status.pack(side="left", padx=12)
        tk.Button(top, text="Settings", command=self.settings, bg=PANEL, fg=FG, relief="flat",
                  activebackground=ACC, padx=10).pack(side="right")
        tk.Button(top, text="📱 Phone jodein", command=self.show_pairing, bg=PANEL, fg=FG, relief="flat",
                  activebackground=ACC, padx=10).pack(side="right")
        tk.Button(top, text="Naya chat", command=self.new_chat, bg=PANEL, fg=FG, relief="flat",
                  activebackground=ACC, padx=10).pack(side="right", padx=6)

        self.log = scrolledtext.ScrolledText(self.root, bg=PANEL, fg=FG, insertbackground=FG, relief="flat",
                                             wrap="word", font=("Nirmala UI", 11), padx=10, pady=10)
        self.log.pack(fill="both", expand=True, padx=14, pady=6)
        self.log.tag_config("me", foreground="#9ad1ff")
        self.log.tag_config("ai", foreground=FG)
        self.log.tag_config("sys", foreground=MUTED, font=("Segoe UI", 9))
        self.log.configure(state="disabled")

        bottom = tk.Frame(self.root, bg=BG)
        bottom.pack(fill="x", padx=14, pady=(4, 14))
        self.mic = tk.Button(bottom, text="🎤  Bolein (F2)", command=self.toggle_mic, bg=ACC, fg="white",
                             relief="flat", font=("Segoe UI Semibold", 11), padx=14, pady=8)
        self.mic.pack(side="left")
        tk.Button(bottom, text="⏹", command=self.speaker.stop, bg=PANEL, fg=FG, relief="flat",
                  padx=10, pady=8).pack(side="left", padx=6)
        self.entry = tk.Entry(bottom, bg=PANEL, fg=FG, insertbackground=FG, relief="flat", font=("Nirmala UI", 11))
        self.entry.pack(side="left", fill="x", expand=True, ipady=8, padx=(0, 6))
        self.entry.bind("<Return>", lambda e: self.send_text())
        tk.Button(bottom, text="Bhejein", command=self.send_text, bg=PANEL, fg=FG, relief="flat",
                  padx=10, pady=8).pack(side="left")

    def write(self, who, text, tag):
        self.log.configure(state="normal")
        self.log.insert("end", (f"{who}: " if who else "") + text + "\n\n", tag)
        self.log.see("end")
        self.log.configure(state="disabled")

    def set_status(self, s):
        self.root.after(0, lambda: self.status.configure(text=s))

    # ---------- phone se command (Wi-Fi)
    @staticmethod
    def lan_ip():
        try:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            s.connect(("8.8.8.8", 80))
            ip = s.getsockname()[0]
            s.close()
            return ip
        except Exception:
            return "127.0.0.1"

    def show_pairing(self):
        messagebox.showinfo(APP_NAME, "Phone ke Saathi app mein Settings kholkar yeh bharein:\n\n"
                            f"PC address:  {self.lan_ip()}:{PORT}\nPC code:  {self.cfg['pair_code']}\n\n"
                            "Phone aur PC ek hi Wi-Fi par hone chahiye. Windows Firewall poochhe to 'Allow' dabayein.",
                            parent=self.root)

    def start_server(self):
        app = self

        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def _send(self, code, obj):
                b = json.dumps(obj, ensure_ascii=False).encode("utf8")
                self.send_response(code)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(b)))
                self.end_headers()
                self.wfile.write(b)

            def do_GET(self):
                q = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
                if q.get("token", [""])[0] != app.cfg["pair_code"]:
                    return self._send(403, {"ok": False, "error": "PC code galat hai"})
                self._send(200, {"ok": True, "pc": socket.gethostname(), "version": VERSION})

            def do_POST(self):
                try:
                    n = int(self.headers.get("Content-Length", 0))
                    d = json.loads(self.rfile.read(n).decode("utf8") or "{}")
                except Exception:
                    return self._send(400, {"ok": False, "error": "bad request"})
                if str(d.get("token", "")) != app.cfg["pair_code"]:
                    return self._send(403, {"ok": False, "error": "PC code galat hai"})
                text = str(d.get("text", "")).strip()
                if not text:
                    return self._send(400, {"ok": False, "error": "khaali command"})
                if not app.cfg.get("api_key"):
                    return self._send(200, {"ok": False, "reply": "PC par Gemini API key set nahi hai."})
                app.root.after(0, lambda: app.write("📱 Phone", text, "me"))
                try:
                    reply = app.brain.ask(text=text)
                except Exception as e:
                    log(traceback.format_exc())
                    reply = f"PC par gadbad: {e}"
                app.root.after(0, lambda: app.write("Saathi (PC)", reply, "ai"))
                self._send(200, {"ok": True, "reply": reply})

        try:
            srv = ThreadingHTTPServer(("0.0.0.0", PORT), H)
            threading.Thread(target=srv.serve_forever, daemon=True).start()
        except Exception as e:
            log(f"server start failed: {e}")

    # ---------- hooks from tools (worker thread)
    def confirm(self, msg):
        ev, res = threading.Event(), {"ok": False}

        def ask():
            res["ok"] = messagebox.askyesno(APP_NAME, msg, parent=self.root)
            ev.set()
        self.root.after(0, ask)
        ev.wait(120)
        return res["ok"]

    def notify(self, title, msg):
        self.speaker.say(msg)

        def show():
            self.write("⏰ " + title, msg, "ai")
            self.root.deiconify()
            self.root.lift()
            self.root.attributes("-topmost", True)
            self.root.after(800, lambda: self.root.attributes("-topmost", False))
            messagebox.showinfo(title, msg, parent=self.root)
        self.root.after(0, show)

    # ---------- actions
    def first_run(self):
        self.write("", f"Namaste! Main Saathi hoon. {len(tools.ALL_TOOLS)} tools taiyaar hain. Mic dabakar "
                       "ya F2 dabakar bolein, ya neeche likhein. Udaharan: 'Notepad kholo aur likho aaj ki meeting 4 baje', "
                       "'volume 40 kar do', 'Saharsa ka mausam', 'Downloads folder saaf karo'.", "sys")
        if not self.cfg.get("api_key"):
            self.settings(first=True)

    def settings(self, first=False):
        msg = ("Gemini API key daalein (free milti hai: aistudio.google.com > Get API key)."
               if first else "Gemini API key (khaali chhodein to purani rahegi):")
        key = simpledialog.askstring(APP_NAME, msg, parent=self.root, show="•")
        if key:
            self.cfg["api_key"] = key.strip()
        name = simpledialog.askstring(APP_NAME, "Aapka naam (Saathi aapko isi naam se bulayega):",
                                      initialvalue=self.cfg.get("user_name", ""), parent=self.root)
        if name is not None:
            self.cfg["user_name"] = name.strip()
        model = simpledialog.askstring(APP_NAME, "Gemini model:", initialvalue=self.cfg.get("model"), parent=self.root)
        if model:
            self.cfg["model"] = model.strip()
        self.cfg["speak"] = messagebox.askyesno(APP_NAME, "Saathi jawab bolkar sunaye?", parent=self.root)
        save_cfg(self.cfg)
        self.brain.chat = None
        self.write("", "Settings save ho gayi.", "sys")

    def new_chat(self):
        self.brain.chat = None
        self.write("", "— naya chat —", "sys")

    def toggle_mic(self):
        if self.busy:
            return
        if not self.recording:
            try:
                self.speaker.stop()
                self.rec.start()
            except Exception as e:
                messagebox.showerror(APP_NAME, f"Mic nahi chala: {e}")
                return
            self.recording = True
            self.mic.configure(text="⏺  Sun raha hoon… (rokne ke liye dabayein)", bg="#d64545")
            self.set_status("Sun raha hoon…")
        else:
            self.recording = False
            self.mic.configure(text="🎤  Bolein (F2)", bg=ACC)
            audio, secs = self.rec.stop()
            if secs < 0.6:
                self.set_status("Kuch suna nahi")
                return
            self.run_turn(audio=audio)

    def send_text(self):
        t = self.entry.get().strip()
        if not t or self.busy:
            return
        self.entry.delete(0, "end")
        self.write("Aap", t, "me")
        self.run_turn(text=t)

    def run_turn(self, text=None, audio=None):
        if not self.cfg.get("api_key"):
            self.settings(first=True)
            return
        self.busy = True
        self.set_status("Soch raha hoon…")

        def work():
            try:
                reply = self.brain.ask(text=text, audio=audio)
            except Exception as e:
                log(traceback.format_exc())
                reply = f"Gadbad ho gayi: {e}"
            heard = None
            m = re.match(r"\s*Aapne kaha:\s*(.+?)\n+(.*)", reply, re.S)
            if m:
                heard, reply = m.group(1).strip(), m.group(2).strip()

            def show():
                if heard:
                    self.write("Aap 🎤", heard, "me")
                self.write("Saathi", reply or "(koi jawab nahi)", "ai")
                self.busy = False
                self.status.configure(text="Taiyaar")
            self.root.after(0, show)
            self.speaker.say(reply)
        threading.Thread(target=work, daemon=True).start()

    def run(self):
        self.root.mainloop()


def selftest():
    """CI check: saare imports aur tool schemas theek hain ya nahi."""
    from google.genai import types
    import sounddevice, edge_tts, pyautogui, pyperclip, psutil, pygetwindow, send2trash, docx, pypdf  # noqa
    decls = [types.FunctionDeclaration.from_callable_with_api_option(callable=f) for f in tools.ALL_TOOLS]
    out = os.path.join(tempfile.gettempdir(), "saathi_selftest.txt")
    with open(out, "w") as f:
        f.write(f"OK {len(decls)} tools\n")
    print(f"OK {len(decls)} tools")


if __name__ == "__main__":
    if "--selftest" in sys.argv:
        selftest()
        sys.exit(0)
    # ek hi copy chale
    mutex = ctypes.windll.kernel32.CreateMutexW(None, False, "SaathiAI_single")
    if ctypes.windll.kernel32.GetLastError() == 183:
        ctypes.windll.user32.MessageBoxW(0, "Saathi AI pehle se khula hai.", APP_NAME, 0)
        sys.exit(0)
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(1)
    except Exception:
        pass
    App().run()
