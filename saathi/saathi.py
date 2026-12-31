"""Saathi AI - Windows ke liye Hindi/English voice assistant (Gemini se chalta hai)."""
import asyncio
import ctypes
import io
import json
import math
import os
import queue
import random
import re
import socket
import sys
import tempfile
import threading
import time
import traceback
import urllib.parse
import wave
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler

import tools

APP_NAME = "Saathi AI"
VERSION = "0.3.0"
PORT = 8765
CFG_FILE = os.path.join(tools.APP_DIR, "config.json")
LOG_FILE = os.path.join(tools.APP_DIR, "saathi.log")
VOICES = {
    "Swara — mahila, Hindi (meethi)": "hi-IN-SwaraNeural",
    "Madhur — purush, Hindi": "hi-IN-MadhurNeural",
    "Neerja — mahila, Indian English": "en-IN-NeerjaNeural",
}
DEFAULT_CFG = {"api_key": "", "model": "gemini-3.5-flash-lite", "voice": "hi-IN-SwaraNeural", "rate": 4, "pitch": 3,
               "speak": True, "user_name": ""}
MAX_TURNS = 8      # kitni purani baatein yaad rakhe (chhota = tez)
MAX_STEPS = 15     # ek sawaal mein kitne tool rounds

SYSTEM_PROMPT = """You are Saathi, a warm, friendly voice assistant controlling the user's Windows PC.
Reply in the user's language (Hindi, English or Hinglish, same script they used). Keep replies short: 1-2 sentences, spoken style, no markdown, lists or emojis.
Use tools to actually do things and chain them when needed. Use web tools for current facts; never guess. Save lasting facts about the user with remember(). If a tool returns ok=false, say what failed.
Now: {now}. User: {name}.
Memory:
{memory}"""

VOICE_HINT = ("This is the user's voice command. First line: 'Aapne kaha: <exact words heard>'. "
              "Then do the task and reply briefly.")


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


# ------------------------------------------------------------- sentences
_SENT_END = re.compile(r"(.+?[.!?।॥\n]+)(?=\s|$)", re.S)


def split_sentences(buf, final=False, min_len=18):
    """Buffer se poore vaakya nikaalo. Lautata hai (sentences, bacha hua text)."""
    out, acc, pos = [], "", 0
    for m in _SENT_END.finditer(buf):
        if m.end() == len(buf) and not final:
            break  # aakhri punctuation ke baad space aana baaki ho sakta hai ("3.5")
        acc += m.group(1)
        pos = m.end()
        if len(acc.strip()) >= min_len:
            out.append(acc.strip())
            acc = ""
    rest = acc + buf[pos:]
    if final and rest.strip():
        out.append(rest.strip())
        rest = ""
    return out, rest


def clean_for_speech(t):
    t = re.sub(r"https?://\S+", "", t or "")
    return re.sub(r"[*#_`>\[\]|~]", "", t).strip()


# ------------------------------------------------------------------ audio
class Recorder:
    RATE = 16000

    def __init__(self):
        self.frames, self.stream, self.level = [], None, 0.0

    def _cb(self, d, *_):
        self.frames.append(bytes(d))
        try:
            import numpy as np
            self.level = float(np.abs(d).mean()) / 3000.0
        except Exception:
            pass

    def start(self):
        import sounddevice as sd
        self.frames = []
        self.stream = sd.InputStream(samplerate=self.RATE, channels=1, dtype="int16", callback=self._cb)
        self.stream.start()

    def stop(self):
        if self.stream:
            self.stream.stop()
            self.stream.close()
            self.stream = None
        self.level = 0.0
        raw = b"".join(self.frames)
        buf = io.BytesIO()
        with wave.open(buf, "wb") as w:
            w.setnchannels(1)
            w.setsampwidth(2)
            w.setframerate(self.RATE)
            w.writeframes(raw)
        return buf.getvalue(), len(raw) / 2 / self.RATE


class Speaker:
    """Vaakya aate hi bolna shuru: ek thread awaaz banata hai (edge-tts), doosra bajata hai."""

    def __init__(self, cfg):
        self.cfg = cfg
        self.gen = 0
        self.pending = 0
        self.buf = ""
        self.alias = None
        self.text_q, self.play_q = queue.Queue(), queue.Queue()
        threading.Thread(target=self._synth_loop, daemon=True).start()
        threading.Thread(target=self._play_loop, daemon=True).start()

    @property
    def active(self):
        return self.pending > 0

    # -- streaming
    def begin(self):
        self.stop()

    def feed(self, delta):
        self.buf += delta
        sents, self.buf = split_sentences(self.buf)
        for s in sents:
            self._enqueue(s)

    def flush(self):
        sents, self.buf = split_sentences(self.buf, final=True)
        for s in sents:
            self._enqueue(s)

    def say(self, text):
        for s in split_sentences(text or "", final=True)[0]:
            self._enqueue(s)

    def _enqueue(self, s):
        s = clean_for_speech(s)[:600]
        if s and self.cfg.get("speak", True) and re.search(r"\w", s):
            self.pending += 1
            self.text_q.put((self.gen, s))

    def stop(self):
        self.gen += 1
        self.buf = ""
        for q in (self.text_q, self.play_q):
            while True:
                try:
                    _, item = q.get_nowait()
                    if isinstance(item, str) and item.endswith(".mp3") and os.path.exists(item):
                        try:
                            os.remove(item)
                        except Exception:
                            pass
                except queue.Empty:
                    break
        self.pending = 0
        if self.alias:
            self._mci(f"stop {self.alias}")

    @staticmethod
    def _mci(cmd):
        buf = ctypes.create_unicode_buffer(256)
        ctypes.windll.winmm.mciSendStringW(cmd, buf, 255, 0)
        return buf.value

    def _done(self):
        self.pending = max(0, self.pending - 1)

    def _synth_loop(self):
        loop = asyncio.new_event_loop()
        n = 0
        while True:
            gen, text = self.text_q.get()
            if gen != self.gen:
                continue
            n += 1
            path = os.path.join(tempfile.gettempdir(), f"saathi_{os.getpid()}_{n}.mp3")
            try:
                import edge_tts
                voice = self.cfg.get("voice") or DEFAULT_CFG["voice"]
                rate, pitch = int(self.cfg.get("rate", 4)), int(self.cfg.get("pitch", 3))
                com = edge_tts.Communicate(text, voice, rate=f"{rate:+d}%", pitch=f"{pitch:+d}Hz")
                loop.run_until_complete(com.save(path))
                self.play_q.put((gen, path))
            except Exception as e:
                log(f"edge-tts failed: {e}; offline voice")
                self.play_q.put((gen, ("sapi", text)))

    def _play_loop(self):
        while True:
            gen, item = self.play_q.get()
            try:
                if gen != self.gen:
                    continue
                if isinstance(item, tuple):
                    import pyttsx3
                    eng = pyttsx3.init()
                    eng.say(item[1])
                    eng.runAndWait()
                    continue
                self.alias = f"saathi{random.randint(1, 10**8)}"
                self._mci(f'open "{item}" type mpegvideo alias {self.alias}')
                self._mci(f"play {self.alias} wait")
                self._mci(f"close {self.alias}")
                self.alias = None
            except Exception as e:
                log(f"play failed: {e}")
            finally:
                if isinstance(item, str):
                    try:
                        os.remove(item)
                    except Exception:
                        pass
                if gen == self.gen:
                    self._done()


# ------------------------------------------------------------------ brain
class Brain:
    """Gemini se streaming baat + apna function-calling loop (chhota history, ek hi client)."""

    def __init__(self, cfg):
        self.cfg = cfg
        self.lock = threading.Lock()
        self.turns = []
        self._client = None
        self._key = None
        self._tool = None
        self.think_idx = 0

    def client(self):
        if self._client is None or self._key != self.cfg["api_key"]:
            from google import genai
            self._client = genai.Client(api_key=self.cfg["api_key"])
            self._key = self.cfg["api_key"]
        return self._client

    def tool(self):
        if self._tool is None:
            from google.genai import types
            decls = [types.FunctionDeclaration.from_callable_with_api_option(callable=f) for f in tools.ALL_TOOLS]
            self._tool = types.Tool(function_declarations=decls)
        return self._tool

    def reset(self):
        self.turns = []

    def _thinking_modes(self):
        from google.genai import types
        if "gemini-2" in self.cfg["model"]:
            return [lambda: types.ThinkingConfig(thinking_budget=0), lambda: None]
        return [lambda: types.ThinkingConfig(thinking_level="MINIMAL"),
                lambda: types.ThinkingConfig(thinking_level="LOW"), lambda: None]

    def _config(self, with_tools=True):
        from google.genai import types
        modes = self._thinking_modes()
        think = modes[min(self.think_idx, len(modes) - 1)]()
        kw = dict(temperature=0.5)
        if think is not None:
            kw["thinking_config"] = think
        if with_tools:
            kw.update(tools=[self.tool()],
                      automatic_function_calling=types.AutomaticFunctionCallingConfig(disable=True),
                      system_instruction=SYSTEM_PROMPT.format(
                          now=time.strftime("%Y-%m-%d %A %I:%M %p"), name=self.cfg.get("user_name") or "unknown",
                          memory=tools.memory_text() or "(nothing yet)"))
        return types.GenerateContentConfig(**kw)

    def _recover(self, e):
        """Galti theek ho sakti hai to True (dobara koshish)."""
        s = str(e)
        m = re.search(r"use (?:models/)?(gemini-[\w.-]+)", s)
        if ("NOT_FOUND" in s or "404" in s) and m and m.group(1) != self.cfg["model"]:
            self.cfg["model"] = m.group(1)
            self.think_idx = 0
            save_cfg(self.cfg)
            return True
        if ("400" in s or "INVALID_ARGUMENT" in s) and self.think_idx < len(self._thinking_modes()) - 1:
            # shayad yeh model 'thinking' setting nahi maanta: halki setting ya bina setting ke koshish
            self.think_idx += 1
            return True
        return False

    def vision(self, data, question, mime="image/png"):
        from google.genai import types
        for _ in range(3):
            try:
                r = self.client().models.generate_content(
                    model=self.cfg["model"], contents=[types.Part.from_bytes(data=data, mime_type=mime), question],
                    config=self._config(with_tools=False))
                return r.text or ""
            except Exception as e:
                if not self._recover(e):
                    raise
        return ""

    def ask(self, text=None, audio=None, on_text=None, on_tool=None):
        with self.lock:
            return self._ask(text, audio, on_text or (lambda t: None), on_tool or (lambda n: None))

    def _ask(self, text, audio, on_text, on_tool):
        from google.genai import types
        user = []
        if audio:
            user += [types.Part.from_bytes(data=audio, mime_type="audio/wav"), types.Part.from_text(text=VOICE_HINT)]
        if text:
            user.append(types.Part.from_text(text=text))
        cur = [types.Content(role="user", parts=user)]
        fns = {f.__name__: f for f in tools.ALL_TOOLS}
        full = ""
        for _ in range(MAX_STEPS):
            step_text, tries = "", 0
            while True:
                parts, calls = [], []
                try:
                    cfg = self._config()
                    stream = self.client().models.generate_content_stream(
                        model=self.cfg["model"], contents=[c for t in self.turns for c in t] + cur, config=cfg)
                    for chunk in stream:
                        cand = (chunk.candidates or [None])[0]
                        if not cand or not cand.content or not cand.content.parts:
                            continue
                        for p in cand.content.parts:
                            if p.function_call:
                                calls.append(p.function_call)
                                parts.append(p)
                            elif p.text is not None and not p.thought:
                                if p.text and not step_text and full.strip():
                                    full += " "
                                    on_text(" ")
                                step_text += p.text
                                full += p.text
                                on_text(p.text)
                                last = parts[-1] if parts else None
                                if (last is not None and last.text is not None and not last.function_call
                                        and not getattr(last, "thought_signature", None)
                                        and not getattr(p, "thought_signature", None)):
                                    parts[-1] = types.Part(text=last.text + p.text)
                                else:
                                    parts.append(p)
                            else:
                                parts.append(p)
                    break
                except Exception as e:
                    tries += 1
                    if step_text or calls or tries > 3 or not self._recover(e):
                        raise
            if not parts:
                break
            cur.append(types.Content(role="model", parts=parts))
            if not calls:
                break
            resp = []
            for fc in calls:
                name = fc.name
                on_tool(name)
                f = fns.get(name)
                try:
                    out = f(**dict(fc.args or {})) if f else {"ok": False, "error": f"unknown tool {name}"}
                except TypeError as e:
                    out = {"ok": False, "error": f"bad arguments: {e}"}
                out = json.loads(json.dumps(out, ensure_ascii=False, default=str))
                kw = {"name": name, "response": out}
                if getattr(fc, "id", None):
                    kw["id"] = fc.id
                resp.append(types.Part.from_function_response(**kw))
            cur.append(types.Content(role="user", parts=resp))
        else:
            full += " (Bahut saare steps ho gaye, kaam shayad adhoora hai.)"
        # awaaz ko history mein na rakhein (bhaari) - sirf suna hua text
        if audio:
            m = re.search(r"Aapne kaha\s*:\s*(.+?)(?:\n|$)", full, re.I)
            cur[0] = types.Content(role="user", parts=[types.Part.from_text(
                text=(m.group(1).strip() if m else "(voice message)") + (("\n" + text) if text else ""))])
        self.turns.append(cur)
        self.turns = self.turns[-MAX_TURNS:]
        return full.strip()


# --------------------------------------------------------------------- UI
import tkinter as tk                     # noqa: E402
from tkinter import messagebox           # noqa: E402
import customtkinter as ctk              # noqa: E402

C = {"bg": "#0b0d13", "panel": "#12151f", "ai": "#1c2233", "me": "#6d4cff", "fg": "#eef0f6", "muted": "#8b93a7",
     "acc": "#7c5cff", "acc2": "#b44cfd", "pink": "#ff5c8a", "field": "#1a1f2e", "green": "#34d399"}
GRAD = ["#5b3cff", "#9b4cfd", "#ff5c8a"]


def _mix(a, b, t):
    a, b = [int(a[i:i + 2], 16) for i in (1, 3, 5)], [int(b[i:i + 2], 16) for i in (1, 3, 5)]
    return "#%02x%02x%02x" % tuple(int(x + (y - x) * t) for x, y in zip(a, b))


class App:
    def __init__(self):
        self.cfg = load_cfg()
        ctk.set_appearance_mode("dark")
        self.root = ctk.CTk(fg_color=C["bg"])
        self.root.title(f"{APP_NAME} {VERSION}")
        self.root.geometry("600x800")
        self.root.minsize(460, 560)
        try:
            self.root.iconbitmap(os.path.join(getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__))), "saathi.ico"))
        except Exception:
            pass
        self.F = ctk.CTkFont(family="Nirmala UI", size=15)
        self.FS = ctk.CTkFont(family="Segoe UI", size=12)
        self.FB = ctk.CTkFont(family="Segoe UI Semibold", size=13)
        self.brain = Brain(self.cfg)
        self.speaker = Speaker(self.cfg)
        self.rec = Recorder()
        self.recording = False
        self.busy = False
        self.state = "idle"
        self.status_text = "Taiyaar"
        self.t = 0.0
        self.rows = []
        self.wrap = 400
        tools.HOOKS["confirm"] = self.confirm
        tools.HOOKS["notify"] = self.notify
        tools.HOOKS["vision"] = lambda img, q, mime="image/png": self.brain.vision(img, q, mime)
        if not self.cfg.get("pair_code"):
            self.cfg["pair_code"] = f"{random.randint(0, 999999):06d}"
            save_cfg(self.cfg)
        self._build()
        self.start_server()
        self.root.bind("<F2>", lambda e: self.toggle_mic())
        self.root.bind("<Escape>", lambda e: self.stop_speaking())
        self.root.after(300, self.first_run)
        self.root.after(40, self._animate)

    # ---------- layout
    def _build(self):
        self.header = tk.Canvas(self.root, height=86, highlightthickness=0, bd=0, bg=C["bg"])
        self.header.pack(fill="x")
        self.header.bind("<Configure>", lambda e: self._draw_header())

        bar = ctk.CTkFrame(self.root, fg_color="transparent")
        bar.pack(fill="x", padx=14, pady=(8, 0))
        btn = dict(height=32, corner_radius=16, fg_color=C["field"], hover_color="#2a3146", font=self.FS, text_color=C["fg"])
        ctk.CTkButton(bar, text="✨ Naya chat", width=110, command=self.new_chat, **btn).pack(side="left")
        ctk.CTkButton(bar, text="📱 Phone jodein", width=130, command=self.show_pairing, **btn).pack(side="left", padx=6)
        ctk.CTkButton(bar, text="⚙ Settings", width=100, command=self.settings, **btn).pack(side="right")
        self.speak_sw = ctk.CTkSwitch(bar, text="Awaaz", font=self.FS, progress_color=C["acc"], width=60,
                                      command=self._toggle_speak)
        if self.cfg.get("speak", True):
            self.speak_sw.select()
        self.speak_sw.pack(side="right", padx=8)

        self.chat = ctk.CTkScrollableFrame(self.root, fg_color=C["panel"], corner_radius=20,
                                           scrollbar_button_color="#262c3d", scrollbar_button_hover_color="#343c55")
        self.chat.pack(fill="both", expand=True, padx=14, pady=10)
        self.chat.bind("<Configure>", self._on_resize)

        bottom = ctk.CTkFrame(self.root, fg_color=C["panel"], corner_radius=30)
        bottom.pack(fill="x", padx=14, pady=(0, 14))
        self.mic = ctk.CTkButton(bottom, text="🎤", width=56, height=56, corner_radius=28, font=ctk.CTkFont(size=24),
                                 fg_color=C["acc"], hover_color=C["acc2"], command=self.toggle_mic)
        self.mic.pack(side="left", padx=(8, 6), pady=8)
        self.entry = ctk.CTkEntry(bottom, height=46, corner_radius=23, border_width=0, fg_color=C["field"],
                                  text_color=C["fg"], font=self.F, placeholder_text="Likhiye… ya F2 dabakar boliye")
        self.entry.pack(side="left", fill="x", expand=True, padx=4)
        self.entry.bind("<Return>", lambda e: self.send_text())
        ctk.CTkButton(bottom, text="➤", width=46, height=46, corner_radius=23, font=ctk.CTkFont(size=18),
                      fg_color=C["field"], hover_color="#2a3146", command=self.send_text).pack(side="left", padx=4)
        ctk.CTkButton(bottom, text="⏹", width=46, height=46, corner_radius=23, font=ctk.CTkFont(size=16),
                      fg_color=C["field"], hover_color="#5a2333", command=self.stop_speaking).pack(side="left", padx=(0, 8))

    def _draw_header(self):
        c = self.header
        c.delete("bg")
        w, h = max(c.winfo_width(), 10), 86
        step = 4
        for x in range(0, w, step):
            t = x / max(1, w - 1)
            col = _mix(GRAD[0], GRAD[1], t * 2) if t < 0.5 else _mix(GRAD[1], GRAD[2], (t - 0.5) * 2)
            c.create_rectangle(x, 0, x + step, h, fill=col, outline="", tags="bg")
        c.create_text(22, 30, text="Saathi AI", anchor="w", fill="white", font=("Segoe UI Semibold", 20), tags="bg")
        c.create_text(22, 58, text=self.status_text, anchor="w", fill="#f1e9ff", font=("Segoe UI", 11), tags=("bg", "status"))
        c.create_text(w - 96, 72, text=f"v{VERSION}", anchor="e", fill="#f1e9ff", font=("Segoe UI", 8), tags="bg")
        c.tag_lower("bg")

    def _animate(self):
        """Header ke daaye kone mein zinda orb: sun raha (laal lehrein), soch raha (ghoomte bindu), bol raha (bars)."""
        try:
            self.t += 0.05
            c = self.header
            c.delete("orb")
            w = c.winfo_width()
            cx, cy = w - 48, 43
            st = "speaking" if (self.state == "idle" and self.speaker.active) else self.state
            if st == "listening":
                lvl = min(1.0, self.rec.level)
                for k in range(3):
                    ph = (self.t * 0.9 + k / 3) % 1
                    r = 16 + ph * 22
                    c.create_oval(cx - r, cy - r, cx + r, cy + r, outline=_mix("#ffffff", "#ff5c8a", ph), width=2, tags="orb")
                r = 15 + lvl * 8
                c.create_oval(cx - r, cy - r, cx + r, cy + r, fill="#ff4f7b", outline="white", width=2, tags="orb")
            elif st == "thinking":
                c.create_oval(cx - 18, cy - 18, cx + 18, cy + 18, outline="#ffffff", width=1, tags="orb")
                for k in range(8):
                    a = self.t * 3 + k * math.pi / 4
                    rr = 2 + 3 * ((k + 1) / 8)
                    x, y = cx + 18 * math.cos(a), cy + 18 * math.sin(a)
                    c.create_oval(x - rr, y - rr, x + rr, y + rr, fill="white", outline="", tags="orb")
            elif st == "speaking":
                for k in range(5):
                    hgt = 6 + 16 * abs(math.sin(self.t * 4 + k * 1.1))
                    x = cx - 20 + k * 10
                    c.create_rectangle(x - 3, cy - hgt, x + 3, cy + hgt, fill="white", outline="", tags="orb")
            else:
                r = 15 + 2 * math.sin(self.t * 1.5)
                c.create_oval(cx - r - 6, cy - r - 6, cx + r + 6, cy + r + 6, outline="#e9ddff", width=1, tags="orb")
                c.create_oval(cx - r, cy - r, cx + r, cy + r, fill="#f3edff", outline="", tags="orb")
            c.itemconfigure("status", text=self.status_text)
            if self.recording:
                self.mic.configure(fg_color=_mix("#ff4f7b", "#c2185b", (math.sin(self.t * 5) + 1) / 2))
        except Exception:
            pass
        self.root.after(40, self._animate)

    def _on_resize(self, e):
        self.wrap = max(240, int(e.width * 0.72))

    def _scroll_end(self):
        def go():
            try:
                self.chat._parent_canvas.yview_moveto(1.0)
            except Exception:
                pass
        self.root.after(20, go)

    def add_bubble(self, kind, text, title=None):
        """kind: me / ai / sys. Label lautata hai (streaming ke liye)."""
        row = ctk.CTkFrame(self.chat, fg_color="transparent")
        row.pack(fill="x", pady=5, padx=6)
        if kind == "sys":
            lbl = ctk.CTkLabel(row, text=text, text_color=C["muted"], font=self.FS, wraplength=self.wrap + 60, justify="center")
            lbl.pack(pady=2)
        else:
            me = kind == "me"
            bub = ctk.CTkFrame(row, fg_color=C["me"] if me else C["ai"], corner_radius=18)
            bub.pack(side="right" if me else "left", padx=(50, 0) if me else (0, 50))
            if title:
                ctk.CTkLabel(bub, text=title, font=ctk.CTkFont(family="Segoe UI", size=10, weight="bold"),
                             text_color="#dcd3ff" if me else C["acc2"]).pack(anchor="w", padx=14, pady=(7, 0))
            lbl = ctk.CTkLabel(bub, text=text, font=self.F, text_color="white" if me else C["fg"], wraplength=self.wrap,
                               justify="left", anchor="w")
            lbl.pack(padx=14, pady=(2 if title else 9, 9), anchor="w")
            lbl.bind("<Double-Button-1>", lambda e, l=lbl: self._copy(l.cget("text")))
        self.rows.append(row)
        if len(self.rows) > 160:
            self.rows.pop(0).destroy()
        self._scroll_end()
        return lbl

    def _copy(self, text):
        self.root.clipboard_clear()
        self.root.clipboard_append(text)
        self.set_status("Copy ho gaya")

    def write(self, who, text, kind):
        self.add_bubble("sys" if kind == "sys" else ("me" if kind == "me" else "ai"), text, who)

    def set_status(self, s, state=None):
        self.status_text = s
        if state:
            self.state = state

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

    def _dialog(self, title, w=420, h=360):
        d = ctk.CTkToplevel(self.root, fg_color=C["panel"])
        d.title(title)
        d.geometry(f"{w}x{h}")
        d.transient(self.root)
        d.after(150, lambda: (d.lift(), d.focus_force()))
        d.after(250, lambda: d.grab_set() if d.winfo_exists() else None)
        return d

    def show_pairing(self):
        d = self._dialog("Phone jodein", 420, 330)
        ctk.CTkLabel(d, text="📱 Phone ke Saathi app mein ⚙ Settings kholkar yeh bharein", font=self.FB,
                     wraplength=380).pack(pady=(18, 10))
        for lab, val in (("PC address", f"{self.lan_ip()}:{PORT}"), ("PC code", self.cfg["pair_code"])):
            f = ctk.CTkFrame(d, fg_color=C["field"], corner_radius=14)
            f.pack(fill="x", padx=24, pady=6)
            ctk.CTkLabel(f, text=lab, font=self.FS, text_color=C["muted"]).pack(anchor="w", padx=14, pady=(8, 0))
            ctk.CTkLabel(f, text=val, font=ctk.CTkFont(family="Consolas", size=22, weight="bold")).pack(anchor="w", padx=14, pady=(0, 8))
        ctk.CTkLabel(d, text="Phone aur PC ek hi Wi-Fi par hon. Windows Firewall poochhe to 'Allow' dabayein.",
                     font=self.FS, text_color=C["muted"], wraplength=380).pack(pady=8)
        ctk.CTkButton(d, text="Theek hai", corner_radius=16, fg_color=C["acc"], command=d.destroy).pack(pady=4)

    def start_server(self):
        app = self

        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def _send(self, code, obj, ctype="application/json; charset=utf-8"):
                b = obj if isinstance(obj, bytes) else json.dumps(obj, ensure_ascii=False).encode("utf8")
                self.send_response(code)
                self.send_header("Content-Type", ctype)
                self.send_header("Content-Length", str(len(b)))
                self.end_headers()
                self.wfile.write(b)

            def do_GET(self):
                u = urllib.parse.urlparse(self.path)
                q = urllib.parse.parse_qs(u.query)
                if q.get("token", [""])[0] != app.cfg["pair_code"]:
                    return self._send(403, {"ok": False, "error": "PC code galat hai"})
                if u.path.startswith("/screenshot"):
                    try:
                        img = tools._gui().screenshot()
                        img.thumbnail((1400, 1400))
                        buf = io.BytesIO()
                        img.convert("RGB").save(buf, format="JPEG", quality=70)
                        return self._send(200, buf.getvalue(), "image/jpeg")
                    except Exception as e:
                        return self._send(500, {"ok": False, "error": str(e)})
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
        self.write(None, f"Namaste! Main Saathi hoon 🙂  {len(tools.ALL_TOOLS)} tools taiyaar hain.\n"
                         "🎤 dabayein ya F2 se boliye, ya neeche likhiye. Jaise: 'Notepad kholo aur likho aaj meeting 4 baje', "
                         "'volume 40 kar do', 'Saharsa ka mausam', 'screen par kya hai?'", "sys")
        if not self.cfg.get("api_key"):
            self.settings(first=True)

    def _toggle_speak(self):
        self.cfg["speak"] = bool(self.speak_sw.get())
        save_cfg(self.cfg)
        if not self.cfg["speak"]:
            self.speaker.stop()

    def settings(self, first=False):
        d = self._dialog("Saathi Settings", 460, 600)
        sc = ctk.CTkScrollableFrame(d, fg_color="transparent")
        sc.pack(fill="both", expand=True, padx=10, pady=10)

        def label(t):
            ctk.CTkLabel(sc, text=t, font=self.FS, text_color=C["muted"], anchor="w", wraplength=390,
                         justify="left").pack(fill="x", padx=8, pady=(10, 2))

        def entry(val="", show=None):
            kw = {"show": show} if show else {}
            e = ctk.CTkEntry(sc, height=38, corner_radius=12, border_width=0, fg_color=C["field"], font=self.F, **kw)
            e.insert(0, val)
            e.pack(fill="x", padx=8)
            return e

        label("Gemini API key (free: aistudio.google.com → Get API key)" + ("" if first else " — khaali = purani rahegi"))
        key = entry("", "•")
        label("Aapka naam (Saathi isi naam se bulayega)")
        name = entry(self.cfg.get("user_name", ""))
        label("Gemini model")
        model = entry(self.cfg.get("model", DEFAULT_CFG["model"]))
        label("Awaaz (voice)")
        rev = {v: k for k, v in VOICES.items()}
        voice = ctk.CTkOptionMenu(sc, values=list(VOICES), corner_radius=12, fg_color=C["field"], button_color=C["acc"],
                                  button_hover_color=C["acc2"], font=self.FS)
        voice.set(rev.get(self.cfg.get("voice"), list(VOICES)[0]))
        voice.pack(fill="x", padx=8)
        rate_l = ctk.CTkLabel(sc, font=self.FS, text_color=C["muted"], anchor="w")
        rate_l.pack(fill="x", padx=8, pady=(10, 0))
        rate = ctk.CTkSlider(sc, from_=-25, to=35, number_of_steps=60, progress_color=C["acc"], button_color=C["acc2"],
                             command=lambda v: rate_l.configure(text=f"Bolne ki raftaar: {int(v):+d}%"))
        rate.set(int(self.cfg.get("rate", 4)))
        rate.pack(fill="x", padx=8)
        rate_l.configure(text=f"Bolne ki raftaar: {int(self.cfg.get('rate', 4)):+d}%")
        pitch_l = ctk.CTkLabel(sc, font=self.FS, text_color=C["muted"], anchor="w")
        pitch_l.pack(fill="x", padx=8, pady=(10, 0))
        pitch = ctk.CTkSlider(sc, from_=-15, to=15, number_of_steps=30, progress_color=C["acc"], button_color=C["acc2"],
                              command=lambda v: pitch_l.configure(text=f"Awaaz ki pitch: {int(v):+d} Hz"))
        pitch.set(int(self.cfg.get("pitch", 3)))
        pitch.pack(fill="x", padx=8)
        pitch_l.configure(text=f"Awaaz ki pitch: {int(self.cfg.get('pitch', 3)):+d} Hz")

        def apply():
            if key.get().strip():
                self.cfg["api_key"] = key.get().strip()
            self.cfg["user_name"] = name.get().strip()
            self.cfg["model"] = model.get().strip() or DEFAULT_CFG["model"]
            self.cfg["voice"] = VOICES[voice.get()]
            self.cfg["rate"], self.cfg["pitch"] = int(rate.get()), int(pitch.get())
            self.brain.think_idx = 0
            save_cfg(self.cfg)

        def test():
            apply()
            self.speaker.stop()
            self.speaker.say("Namaste! Main Saathi hoon. Aaj main aapki kya madad karun?")

        def save():
            apply()
            self.brain.reset()
            d.destroy()
            self.write(None, "Settings save ho gayi ✓", "sys")
        row = ctk.CTkFrame(d, fg_color="transparent")
        row.pack(fill="x", padx=18, pady=(0, 14))
        ctk.CTkButton(row, text="🔊 Awaaz suniye", corner_radius=16, fg_color=C["field"], hover_color="#2a3146",
                      command=test).pack(side="left")
        ctk.CTkButton(row, text="Save", corner_radius=16, fg_color=C["acc"], hover_color=C["acc2"],
                      command=save).pack(side="right")

    def new_chat(self):
        self.brain.reset()
        for r in self.rows:
            r.destroy()
        self.rows = []
        self.write(None, "— naya chat —", "sys")

    def stop_speaking(self):
        self.speaker.stop()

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
            self.mic.configure(text="⏺")
            self.set_status("Sun raha hoon… (rokne ke liye 🎤 / F2)", "listening")
        else:
            self.recording = False
            self.mic.configure(text="🎤", fg_color=C["acc"])
            audio, secs = self.rec.stop()
            if secs < 0.6:
                self.set_status("Kuch suna nahi", "idle")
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
        self.set_status("Soch raha hoon…", "thinking")
        self.speaker.begin()
        st = {"buf": "", "heard": audio is None, "shown": "", "lbl": None}

        def ui_append(delta, final=False):
            # pehli line 'Aapne kaha: ...' ho to use user bubble mein dikhao
            st["buf"] += delta
            if not st["heard"]:
                head = st["buf"].lstrip()
                m = re.match(r"\s*Aapne kaha\s*:\s*(.+?)(\n+|$)", st["buf"], re.I)
                if m and (m.group(2) or final):
                    heard = m.group(1).strip()
                    st["heard"] = True
                    st["buf"] = st["buf"][m.end():]
                    self.root.after(0, lambda: self.write("Aap 🎤", heard, "me"))
                elif final or (len(head) >= 11 and not head.lower().startswith("aapne kaha")):
                    st["heard"] = True
                else:
                    return
            new = st["buf"]
            st["buf"] = ""
            if not new:
                return
            st["shown"] += new
            self.speaker.feed(new)
            shown = st["shown"]

            def upd():
                if st["lbl"] is None:
                    st["lbl"] = self.add_bubble("ai", shown.lstrip(), "Saathi")
                else:
                    st["lbl"].configure(text=shown.lstrip())
                    self._scroll_end()
                if self.state == "thinking":
                    self.set_status("Bol raha hoon…", "idle")
            self.root.after(0, upd)

        def on_tool(name):
            self.set_status(f"Kaam: {name.replace('_', ' ')}…", "thinking")

        def work():
            err = None
            try:
                self.brain.ask(text=text, audio=audio, on_text=ui_append, on_tool=on_tool)
            except Exception as e:
                log(traceback.format_exc())
                err = f"Gadbad ho gayi: {e}"
            if not st["heard"] and st["buf"]:
                ui_append("", final=True)
            self.speaker.flush()

            def done():
                if err:
                    self.write("Saathi", err, "ai")
                    self.speaker.say("Maaf kijiye, kuch gadbad ho gayi.")
                elif st["lbl"] is None:
                    self.write("Saathi", "Ho gaya ✓", "ai")
                self.busy = False
                self.set_status("Taiyaar", "idle")
            self.root.after(0, done)
        threading.Thread(target=work, daemon=True).start()

    def run(self):
        self.root.mainloop()


def selftest():
    """CI check: imports, tool schemas, UI library aur vaakya todna theek hai ya nahi."""
    from google.genai import types
    import sounddevice, edge_tts, pyautogui, pyperclip, psutil, pygetwindow, send2trash, docx, pypdf, openpyxl  # noqa
    import customtkinter  # noqa
    from zoneinfo import ZoneInfo
    ZoneInfo("Asia/Kolkata")
    decls = [types.FunctionDeclaration.from_callable_with_api_option(callable=f) for f in tools.ALL_TOOLS]
    s, rest = split_sentences("Namaste! Aaj mausam saaf hai. Taapmaan 3.5 degree hai aur", min_len=5)
    assert s == ["Namaste!", "Aaj mausam saaf hai."] and rest.strip() == "Taapmaan 3.5 degree hai aur", (s, rest)
    s, rest = split_sentences("Ho gaya. Volume 40% kar diya.", final=True)
    assert s == ["Ho gaya. Volume 40% kar diya."] and not rest, (s, rest)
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
        App().run()
    except Exception:
        log(traceback.format_exc())
        raise
