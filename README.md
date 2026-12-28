# HarkLite — self-hosted, unlimited meeting notes

HarkLite records or accepts audio → transcribes it with **Whisper running locally** → writes a summary, key points, action items, decisions, open questions and topics → keeps everything in a local library you can search and export (Markdown, TXT, SRT, VTT, JSON).

No account, no API key, no per-minute limits, no cloud upload. The only limit is your own CPU/GPU.

```
┌───────────────┐  audio   ┌──────────────────┐  job   ┌───────────────────────────┐
│  Browser      │ ───────► │ Next.js server   │ ─────► │ Python engine (FastAPI)   │
│  record/drop  │ ◄─────── │ /api/*  + SQLite │ ◄───── │ faster-whisper on CPU/GPU │
└───────────────┘ progress └──────────────────┘        └───────────────────────────┘
```

## What you need

- **Node.js 22.5+** (uses the built-in `node:sqlite`; tested on Node 22.24) and **pnpm** (`npm i -g pnpm`)
- **Python 3.10+**
- **ffmpeg** on your PATH (`brew install ffmpeg` / `sudo apt install ffmpeg` / `winget install ffmpeg`)
- ~2 GB free disk for models (first run downloads the chosen Whisper model once, then it is cached offline)

## Quick start

### 1. Start the local transcription engine

```bash
cd engine
python3 -m venv .venv
source .venv/bin/activate          # Windows: .venv\Scripts\activate
pip install -r requirements.txt
uvicorn app:app --host 127.0.0.1 --port 8178
```

First request with a given model downloads it from Hugging Face once (base ≈ 145 MB) and caches it in your home folder.

### 2. Start the web app (second terminal)

```bash
pnpm install
pnpm dev
```

Open <http://localhost:3000>.

### Or one command

```bash
./start.sh          # development (engine + web)
./start.sh prod     # production build + start
./start.bat         # Windows
```

`start.sh` creates `engine/.venv`, installs `engine/requirements.txt` if needed, launches the engine, waits for it to be healthy, then launches Next.js.

## Using it

1. **Studio (`/`)** — click *Start recording* (microphone, or *Tab / screen audio* to capture a call playing on this computer), or drop an audio/video file. Pick a Whisper model and the spoken language (or leave auto-detect).
2. Wait for *Transcribing on your machine…* — progress and elapsed time are shown live.
3. The meeting is saved automatically and summarised. Open it to:
   - read/search the timestamped transcript,
   - tick action items done (state is kept when you regenerate),
   - write your own notes (auto-saved),
   - export Markdown / TXT / SRT / VTT / JSON.
4. **Library (`/library`)** — search, sort and reopen everything.
5. **Settings (`/settings`)** — engine status, model/device info, storage stats, env vars.

## Configuration

Copy `.env.example` to `.env.local` (web app) and/or export in the shell that runs the engine.

| Variable | Used by | Default | Meaning |
| --- | --- | --- | --- |
| `HARKLITE_ENGINE_URL` | web | `http://127.0.0.1:8178` | Where the Python engine listens |
| `HARKLITE_DATA_DIR` | web | `./data` | Folder for `harklite.db` (SQLite) |
| `HARKLITE_STT_MODEL` | engine | `base` | Default Whisper model (`tiny`, `base`, `small`, `medium`, `large-v3`, `large-v3-turbo`, `*.en`) |
| `HARKLITE_STT_DEVICE` | engine | `cpu` | `cpu`, `cuda` or `auto` |
| `HARKLITE_STT_COMPUTE` | engine | `int8` (cpu) / `float16` (cuda) | `int8`, `int8_float16`, `float16`, `float32` |
| `HARKLITE_MAX_UPLOAD_MB` | engine | `500` | Upload size guard |
| `OLLAMA_URL`, `OLLAMA_MODEL` | web | `http://127.0.0.1:11434`, `llama3.2` | Optional local LLM for richer summaries |

### Optional: better summaries with Ollama

Summaries work out of the box with a built-in extractive summariser (no dependencies). If you also run [Ollama](https://ollama.com) locally, HarkLite automatically asks it for an abstractive summary and falls back to the built-in one if it is not reachable:

```bash
ollama pull llama3.2
```

### Performance tips

| Hardware | Suggested model | Notes |
| --- | --- | --- |
| Laptop, CPU only | `base` or `small` | `base` ≈ 0.2–0.4× realtime on a modern CPU |
| NVIDIA GPU | `large-v3-turbo` / `large-v3` | set `HARKLITE_STT_DEVICE=cuda` |
| Low RAM (<4 GB) | `tiny` / `tiny.en` | smallest download (~75 MB) |

## API (used by the UI, handy for automation)

| Method | Route | Purpose |
| --- | --- | --- |
| `GET` | `/api/health` | App + engine status, storage stats |
| `POST` | `/api/transcribe` | Multipart `file` (+ `model`, `language`) → `{ id }` job |
| `GET` | `/api/jobs/:id` | Job status, progress, segments |
| `GET` | `/api/meetings?q=` | List/search meetings |
| `POST` | `/api/meetings` | Save a meeting (`transcript` or `segments`), summarises it |
| `GET/PATCH/DELETE` | `/api/meetings/:id` | Read / edit title+notes+tags / delete |
| `POST` | `/api/meetings/:id/actions` | `{ actionId, done }` toggle |
| `POST` | `/api/meetings/:id/summarize` | Regenerate summary |
| `GET` | `/api/meetings/:id/export?format=md\|txt\|srt\|vtt\|json` | Download export |

Engine routes: `GET /health`, `POST /transcribe`, `GET /jobs/{id}`.

## Project layout

```
harklite/
├── engine/                 Python transcription engine (FastAPI + faster-whisper)
│   ├── app.py              queue, ffmpeg decode, Whisper, job API
│   └── requirements.txt
├── src/
│   ├── app/                Next.js App Router pages + route handlers
│   │   ├── api/            health, transcribe, jobs, meetings (CRUD/actions/export/summarize)
│   │   ├── library/        saved meetings
│   │   ├── meetings/[id]/  transcript + summary + notes + exports
│   │   └── settings/       engine + storage info
│   ├── components/         AppShell, Studio, LibraryView, MeetingView, SettingsView, icons
│   ├── lib/                types, db (node:sqlite), summarize, subtitles, engine client, validate, format
│   └── types/              ambient typing for node:sqlite
├── data/                   created at runtime: harklite.db
├── start.sh / start.bat    one-command launch
└── .env.example
```

## Scripts

```bash
pnpm dev         # dev server
pnpm build       # production build
pnpm start       # run production build
pnpm typecheck   # tsc --noEmit
pnpm test        # Vitest unit + API-route tests (28 tests)
```

## Troubleshooting

- **“Transcription engine is not running”** — start `uvicorn app:app --port 8178` in `engine/` (with its venv activated) and press *Retry connection*.
- **First transcription is slow** — the model is downloading; later runs load from cache.
- **Microphone blocked** — allow mic permission for the site, or upload a file instead.
- **FFmpeg not found** — install ffmpeg and make sure it is on PATH; the engine shells out to it to decode any input format.
- **Model too slow on CPU** — pick a smaller model in the Studio dropdown (`tiny.en`/`base`) or set `HARKLITE_STT_DEVICE=cuda` with an NVIDIA GPU.

## Notes on the name

**HarkLite** is an independent open-source-style alternative for local note-taking. It is not affiliated with hark.com and does not interact with their service in any way.
