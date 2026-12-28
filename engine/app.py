"""HarkLite local transcription engine.

Runs Whisper (via faster-whisper / CTranslate2) fully on the local machine.
No API keys, no per-minute limits, no uploads to third parties.

Run:  uvicorn app:app --host 127.0.0.1 --port 8178
Env:
  HARKLITE_STT_MODEL    default model name (tiny, base, small, medium, large-v3, large-v3-turbo, *.en)
  HARKLITE_STT_DEVICE   cpu | cuda | auto            (default: cpu)
  HARKLITE_STT_COMPUTE  int8 | int8_float16 | float16 | float32 (default: int8 on cpu, float16 on cuda)
  HARKLITE_ALLOWED_ORIGINS  comma separated CORS origins
  HARKLITE_MAX_UPLOAD_MB     upload size guard (default 500)
"""
from __future__ import annotations

import os
import queue
import re
import subprocess
import tempfile
import threading
import time
import uuid
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any

from fastapi import FastAPI, File, Form, HTTPException, UploadFile
from fastapi.middleware.cors import CORSMiddleware


def _env(name: str, default: str) -> str:
    value = os.environ.get(name, "").strip()
    return value or default


SAMPLE_RATE = 16000
DEVICE = _env("HARKLITE_STT_DEVICE", "cpu").lower()
COMPUTE = _env(
    "HARKLITE_STT_COMPUTE", "int8" if DEVICE == "cpu" else "float16"
).lower()
DEFAULT_MODEL = _env("HARKLITE_STT_MODEL", "base")
MAX_UPLOAD_BYTES = int(_env("HARKLITE_MAX_UPLOAD_MB", "500")) * 1024 * 1024
ALLOWED_ORIGINS = [
    o.strip()
    for o in _env(
        "HARKLITE_ALLOWED_ORIGINS",
        "http://localhost:3000,http://127.0.0.1:3000",
    ).split(",")
    if o.strip()
]
MODEL_PATTERN = re.compile(r"^[A-Za-z0-9._-]{2,64}$")
AUDIO_SUFFIXES = {".mp3", ".wav", ".m4a", ".mp4", ".webm", ".ogg", ".flac", ".mkv", ".mov", ".opus", ".aac", ".wma"}

jobs: dict[str, dict[str, Any]] = {}
jobs_lock = threading.Lock()
_models: dict[tuple[str, str, str], Any] = {}
_models_lock = threading.Lock()
pending: "queue.Queue[str]" = queue.Queue()


# --------------------------------------------------------------------------- #
# model + audio helpers
# --------------------------------------------------------------------------- #
def get_model(name: str):
    """Load (and cache) a Whisper model. First call downloads weights once."""
    key = (name, DEVICE, COMPUTE)
    with _models_lock:
        model = _models.get(key)
    if model is not None:
        return model
    from faster_whisper import WhisperModel  # imported lazily so /health is fast

    model = WhisperModel(name, device=DEVICE, compute_type=COMPUTE)
    with _models_lock:
        _models[key] = model
    return model


def decode_audio(path: Path):
    """Convert any input file to 16 kHz mono float32 samples with ffmpeg."""
    import numpy as np

    out = path.with_suffix(".f32")
    cmd = [
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-i", str(path),
        "-vn", "-ar", str(SAMPLE_RATE), "-ac", "1", "-f", "f32le", str(out),
    ]
    try:
        try:
            subprocess.run(cmd, check=True, capture_output=True, timeout=900)
        except FileNotFoundError:
            from faster_whisper import decode_audio as fw_decode

            return fw_decode(str(path), sampling_rate=SAMPLE_RATE)
        except subprocess.CalledProcessError as exc:
            detail = (exc.stderr or b"").decode("utf-8", "ignore").strip().splitlines()
            raise RuntimeError(
                "ffmpeg could not decode this file"
                + (": " + detail[-1] if detail else "")
            ) from exc
        return np.fromfile(out, dtype=np.float32)
    finally:
        try:
            out.unlink()
        except OSError:
            pass


def _set(job_id: str, **fields: Any) -> None:
    with jobs_lock:
        job = jobs.get(job_id)
        if job is None:
            return
        job.update(fields)
        job["updated_at"] = time.time()


def run_job(job_id: str) -> None:
    with jobs_lock:
        job = jobs.get(job_id)
        if job is None:
            return
        path = Path(job["_path"])
        model_name = job["model"]
        language = job["language"]
    started = time.time()
    try:
        _set(job_id, status="processing", stage="decoding_audio")
        audio = decode_audio(path)
        duration = float(len(audio)) / SAMPLE_RATE
        if duration <= 0.05:
            raise RuntimeError("Audio file is empty or silent")
        _set(job_id, stage="loading_model", duration=round(duration, 3))

        model = get_model(model_name)
        _set(job_id, stage="transcribing")

        segments_iter, info = model.transcribe(
            audio,
            language=language or None,
            beam_size=1,
            best_of=1,
            vad_filter=True,
            vad_parameters={"min_silence_duration_ms": 500},
            condition_on_previous_text=False,
        )
        segments: list[dict[str, Any]] = []
        for seg in segments_iter:
            text = (seg.text or "").strip()
            if text:
                segments.append(
                    {"start": round(float(seg.start), 2), "end": round(float(seg.end), 2), "text": text}
                )
            progress = min(0.99, max(0.0, float(seg.end) / duration))
            _set(job_id, progress=round(progress, 3))

        _set(
            job_id,
            status="done",
            stage="done",
            progress=1.0,
            language=getattr(info, "language", None) or language or "",
            language_probability=round(float(getattr(info, "language_probability", 0.0) or 0.0), 3),
            duration=round(float(getattr(info, "duration", duration) or duration), 3),
            segments=segments,
            text=" ".join(s["text"] for s in segments).strip(),
            elapsed=round(time.time() - started, 2),
        )
    except Exception as exc:  # noqa: BLE001 - surfaced to the UI as a job error
        _set(
            job_id,
            status="error",
            stage="error",
            error=f"{type(exc).__name__}: {exc}",
            elapsed=round(time.time() - started, 2),
        )
    finally:
        try:
            path.unlink()
        except OSError:
            pass


def worker_loop() -> None:
    while True:
        job_id = pending.get()
        try:
            run_job(job_id)
        finally:
            pending.task_done()


def public_job(job: dict[str, Any]) -> dict[str, Any]:
    return {k: v for k, v in job.items() if not k.startswith("_")}


# --------------------------------------------------------------------------- #
# app
# --------------------------------------------------------------------------- #
@asynccontextmanager
async def lifespan(_: FastAPI):
    threading.Thread(target=worker_loop, daemon=True, name="harklite-worker").start()
    yield


app = FastAPI(title="HarkLite Engine", version="1.0.0", lifespan=lifespan)
app.add_middleware(
    CORSMiddleware,
    allow_origins=ALLOWED_ORIGINS,
    allow_methods=["*"],
    allow_headers=["*"],
)


@app.get("/health")
def health() -> dict[str, Any]:
    return {
        "ok": True,
        "default_model": DEFAULT_MODEL,
        "device": DEVICE,
        "compute_type": COMPUTE,
        "loaded_models": sorted({k[0] for k in _models}),
        "queue_length": pending.qsize(),
    }


@app.post("/transcribe")
async def transcribe(
    file: UploadFile = File(...),
    model: str = Form(""),
    language: str = Form(""),
) -> dict[str, Any]:
    model_name = (model or DEFAULT_MODEL).strip()
    if not MODEL_PATTERN.match(model_name):
        raise HTTPException(status_code=400, detail="Invalid model name")
    language = (language or "").strip().lower()
    if language and not re.match(r"^[a-z]{2,3}$", language):
        raise HTTPException(status_code=400, detail="Invalid language code")

    suffix = Path(file.filename or "audio").suffix.lower()
    if suffix not in AUDIO_SUFFIXES:
        suffix = ".bin"

    tmp = tempfile.NamedTemporaryFile(prefix="harklite-", suffix=suffix, delete=False)
    size = 0
    try:
        while True:
            chunk = await file.read(1024 * 1024)
            if not chunk:
                break
            size += len(chunk)
            if size > MAX_UPLOAD_BYTES:
                raise HTTPException(status_code=413, detail="File too large")
            tmp.write(chunk)
    finally:
        tmp.close()
        await file.close()

    if size == 0:
        Path(tmp.name).unlink(missing_ok=True)
        raise HTTPException(status_code=400, detail="Empty file")

    job_id = uuid.uuid4().hex[:16]
    now = time.time()
    with jobs_lock:
        jobs[job_id] = {
            "id": job_id,
            "status": "queued",
            "stage": "queued",
            "progress": 0.0,
            "filename": file.filename or "audio",
            "size_bytes": size,
            "model": model_name,
            "language": language,
            "duration": 0.0,
            "segments": [],
            "text": "",
            "error": None,
            "created_at": now,
            "updated_at": now,
            "elapsed": 0.0,
            "_path": tmp.name,
        }
    pending.put(job_id)
    return {"id": job_id, "status": "queued"}


@app.get("/jobs/{job_id}")
def job_status(job_id: str) -> dict[str, Any]:
    with jobs_lock:
        job = jobs.get(job_id)
        if job is None:
            raise HTTPException(status_code=404, detail="Job not found")
        return public_job(job)
