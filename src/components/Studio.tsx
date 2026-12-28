"use client";

import Link from "next/link";
import { useCallback, useEffect, useRef, useState } from "react";
import type { EngineHealth, EngineJob, Meeting } from "@/lib/types";
import { fmtClock } from "@/lib/format";
import { ClockIcon, MicIcon, SparkIcon, StopIcon, UploadIcon } from "./icons";

const MODELS = [
  { value: "tiny", label: "tiny · fastest" },
  { value: "tiny.en", label: "tiny.en · English, fastest" },
  { value: "base", label: "base · balanced (recommended)" },
  { value: "base.en", label: "base.en · English, balanced" },
  { value: "small", label: "small · better accuracy" },
  { value: "small.en", label: "small.en · English, better" },
  { value: "medium", label: "medium · high accuracy, slower" },
  { value: "large-v3-turbo", label: "large-v3-turbo · near-best, needs RAM" },
  { value: "large-v3", label: "large-v3 · best, slow on CPU" },
];

const LANGUAGES = [
  { value: "", label: "Auto-detect" },
  { value: "en", label: "English" },
  { value: "hi", label: "Hindi" },
  { value: "ur", label: "Urdu" },
  { value: "es", label: "Spanish" },
  { value: "fr", label: "French" },
  { value: "de", label: "German" },
  { value: "ar", label: "Arabic" },
  { value: "bn", label: "Bengali" },
  { value: "ta", label: "Tamil" },
  { value: "mr", label: "Marathi" },
];

type Phase = "idle" | "recording" | "uploading" | "processing" | "saving" | "done" | "error";

const STAGE_LABEL: Record<string, string> = {
  queued: "Waiting in queue…",
  decoding_audio: "Decoding audio…",
  loading_model: "Loading model (first run downloads weights)…",
  transcribing: "Transcribing on your machine…",
  done: "Finished",
  error: "Failed",
};

function pickMimeType(): string {
  if (typeof MediaRecorder === "undefined") return "";
  const candidates = ["audio/webm;codecs=opus", "audio/webm", "audio/mp4", "audio/ogg;codecs=opus"];
  return candidates.find((t) => MediaRecorder.isTypeSupported(t)) ?? "";
}

export function Studio() {
  const [health, setHealth] = useState<EngineHealth | null>(null);
  const [model, setModel] = useState("base");
  const [language, setLanguage] = useState("");
  const [phase, setPhase] = useState<Phase>("idle");
  const [error, setError] = useState<string | null>(null);
  const [job, setJob] = useState<EngineJob | null>(null);
  const [result, setResult] = useState<Meeting | null>(null);
  const [elapsed, setElapsed] = useState(0);
  const [recSeconds, setRecSeconds] = useState(0);
  const [source, setSource] = useState<"mic" | "system">("mic");

  const fileRef = useRef<HTMLInputElement>(null);
  const pollTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const recTimer = useRef<ReturnType<typeof setInterval> | null>(null);
  const recorderRef = useRef<MediaRecorder | null>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const chunksRef = useRef<Blob[]>([]);
  const startedAtRef = useRef(0);

  const loadHealth = useCallback(async () => {
    try {
      const res = await fetch("/api/health", { cache: "no-store" });
      const data = (await res.json()) as { engine: EngineHealth };
      setHealth(data.engine);
      if (data.engine.ok && data.engine.defaultModel) setModel((m) => m || data.engine.defaultModel);
    } catch {
      setHealth({
        ok: false,
        defaultModel: "base",
        device: "unknown",
        computeType: "unknown",
        loadedModels: [],
        queueLength: 0,
        error: "Could not reach the HarkLite server",
      });
    }
  }, []);

  useEffect(() => {
    void loadHealth();
    return () => {
      if (pollTimer.current) clearTimeout(pollTimer.current);
      if (recTimer.current) clearInterval(recTimer.current);
      streamRef.current?.getTracks().forEach((t) => t.stop());
    };
  }, [loadHealth]);

  const stopTracks = () => {
    streamRef.current?.getTracks().forEach((t) => t.stop());
    streamRef.current = null;
    if (recTimer.current) {
      clearInterval(recTimer.current);
      recTimer.current = null;
    }
  };

  const pollJob = useCallback((jobId: string, fileName: string, durationHint: number, src: "upload" | "recording") => {
    const tick = async () => {
      setElapsed(Math.round((Date.now() - startedAtRef.current) / 1000));
      try {
        const res = await fetch(`/api/jobs/${jobId}`, { cache: "no-store" });
        const data = (await res.json()) as EngineJob & { error?: string | null };
        if (!res.ok) throw new Error(data.error || "Job lookup failed");
        setJob(data);
        if (data.status === "done") {
          await saveMeeting(data, fileName, durationHint, src);
          return;
        }
        if (data.status === "error") {
          setError(data.error || "Transcription failed");
          setPhase("error");
          return;
        }
        pollTimer.current = setTimeout(tick, 1200);
      } catch (err) {
        setError(err instanceof Error ? err.message : "Lost connection to the engine");
        setPhase("error");
      }
    };
    void tick();
  }, []);

  const saveMeeting = useCallback(
    async (done: EngineJob, fileName: string, durationHint: number, src: "upload" | "recording") => {
      setPhase("saving");
      try {
        const title = fileName.replace(/\.[a-z0-9]{2,5}$/i, "").replace(/[_-]+/g, " ").trim();
        const res = await fetch("/api/meetings", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            title: title || undefined,
            transcript: done.text,
            segments: done.segments,
            durationSec: done.duration || durationHint,
            language: done.language,
            model: done.model,
            source: src,
            fileName,
            engine: "auto",
          }),
        });
        const data = (await res.json()) as { meeting?: Meeting; error?: string };
        if (!res.ok || !data.meeting) throw new Error(data.error || "Could not save the meeting");
        setResult(data.meeting);
        setPhase("done");
      } catch (err) {
        setError(err instanceof Error ? err.message : "Could not save the meeting");
        setPhase("error");
      }
    },
    [],
  );

  const startJob = useCallback(
    async (blob: Blob, fileName: string, durationHint: number, src: "upload" | "recording") => {
      setError(null);
      setResult(null);
      setJob(null);
      setPhase("uploading");
      startedAtRef.current = Date.now();
      setElapsed(0);
      try {
        const form = new FormData();
        form.set("file", blob, fileName);
        form.set("model", model);
        form.set("language", language);
        const res = await fetch("/api/transcribe", { method: "POST", body: form });
        const data = (await res.json()) as { id?: string; status?: string; error?: string };
        if (!res.ok || !data.id) throw new Error(data.error || "Upload failed");
        setPhase("processing");
        pollJob(data.id, fileName, durationHint, src);
      } catch (err) {
        setError(err instanceof Error ? err.message : "Upload failed");
        setPhase("error");
        void loadHealth();
      }
    },
    [language, loadHealth, model, pollJob],
  );

  const onFile = (file: File | undefined | null) => {
    if (!file) return;
    if (file.size === 0) {
      setError("That file is empty.");
      setPhase("error");
      return;
    }
    void startJob(file, file.name, 0, "upload");
  };

  const startRecording = async () => {
    setError(null);
    setResult(null);
    setJob(null);
    try {
      let stream: MediaStream;
      if (source === "system") {
        stream = await navigator.mediaDevices.getDisplayMedia({ video: true, audio: true });
        const audioTracks = stream.getAudioTracks();
        if (audioTracks.length === 0) {
          stream.getTracks().forEach((t) => t.stop());
          throw new Error("No audio was shared. Pick a tab/window and tick “Share audio”.");
        }
      } else {
        stream = await navigator.mediaDevices.getUserMedia({
          audio: { echoCancellation: true, noiseSuppression: true },
        });
      }
      streamRef.current = stream;
      const mimeType = pickMimeType();
      const recorder = new MediaRecorder(stream, mimeType ? { mimeType } : undefined);
      chunksRef.current = [];
      recorder.ondataavailable = (e) => {
        if (e.data.size > 0) chunksRef.current.push(e.data);
      };
      recorder.onstop = () => {
        const secs = Math.max(1, Math.round((Date.now() - startedAtRef.current) / 1000));
        const blob = new Blob(chunksRef.current, { type: recorder.mimeType || "audio/webm" });
        stopTracks();
        const stamp = new Date().toISOString().slice(0, 16).replace(/[:T]/g, "-");
        void startJob(blob, `recording-${stamp}.webm`, secs, "recording");
      };
      recorderRef.current = recorder;
      recorder.start(1000);
      startedAtRef.current = Date.now();
      setRecSeconds(0);
      recTimer.current = setInterval(() => {
        setRecSeconds(Math.round((Date.now() - startedAtRef.current) / 1000));
      }, 500);
      setPhase("recording");
    } catch (err) {
      stopTracks();
      const msg = err instanceof Error ? err.message : "Microphone access failed";
      setError(
        /denied|NotAllowed/i.test(msg)
          ? "Microphone permission was blocked. Allow mic access in the browser, or upload an audio file instead."
          : msg,
      );
      setPhase("error");
    }
  };

  const stopRecording = () => {
    recorderRef.current?.stop();
    recorderRef.current = null;
  };

  const reset = () => {
    if (pollTimer.current) clearTimeout(pollTimer.current);
    setPhase("idle");
    setError(null);
    setJob(null);
    setResult(null);
    setElapsed(0);
    if (fileRef.current) fileRef.current.value = "";
  };

  const busy = phase === "uploading" || phase === "processing" || phase === "saving";
  const engineDown = health !== null && !health.ok;

  return (
    <div className="space-y-6">
      <header className="hl-rise">
        <p className="mb-1.5 text-xs font-semibold uppercase tracking-[0.16em] text-violet-400">Studio</p>
        <h1 className="text-2xl font-semibold tracking-tight text-white sm:text-3xl">
          Record or drop a file. Get transcript, summary and action items.
        </h1>
        <p className="mt-2 max-w-2xl text-sm leading-relaxed text-mist-300">
          Everything runs on this computer with Whisper — no accounts, no uploads to a cloud, no minutes limit.
        </p>
      </header>

      {engineDown && (
        <div className="card border-rose-400/30 bg-rose-400/[0.07] p-4 text-sm text-mist-200">
          <p className="font-semibold text-rose-400">Transcription engine is not running</p>
          <p className="mt-1 text-mist-300">
            Start it in another terminal, then press retry:
          </p>
          <pre className="mt-2 overflow-x-auto rounded-lg bg-ink-950/70 p-3 text-xs text-mist-200">
{`cd engine
python -m venv .venv && .venv\\Scripts\\activate     # Windows
python3 -m venv .venv && source .venv/bin/activate  # macOS / Linux
pip install -r requirements.txt
uvicorn app:app --host 127.0.0.1 --port 8178`}
          </pre>
          {health?.error && <p className="mt-2 text-xs text-mist-400">Details: {health.error}</p>}
          <button type="button" className="btn btn-ghost mt-3" onClick={() => void loadHealth()}>
            Retry connection
          </button>
        </div>
      )}

      <section className="grid gap-4 lg:grid-cols-[1.15fr_1fr]">
        <div className="card p-5 sm:p-6">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <h2 className="flex items-center gap-2 text-base font-semibold text-white">
              <MicIcon className="text-violet-400" /> Record audio
            </h2>
            <div className="flex rounded-xl border border-white/10 bg-white/[0.03] p-1 text-xs">
              {(["mic", "system"] as const).map((s) => (
                <button
                  key={s}
                  type="button"
                  disabled={phase === "recording" || busy}
                  onClick={() => setSource(s)}
                  className={`rounded-lg px-3 py-1.5 font-medium transition disabled:opacity-50 ${
                    source === s ? "bg-violet-500/25 text-white" : "text-mist-300 hover:text-white"
                  }`}
                >
                  {s === "mic" ? "Microphone" : "Tab / screen audio"}
                </button>
              ))}
            </div>
          </div>

          <div className="mt-5 flex flex-col items-center justify-center gap-4 rounded-2xl border border-dashed border-white/10 bg-ink-900/40 px-4 py-8 text-center">
            {phase === "recording" ? (
              <>
                <div className="flex items-end gap-1" aria-hidden>
                  {[0, 1, 2, 3, 4, 5, 6].map((i) => (
                    <span
                      key={i}
                      className="hl-bar w-1.5 rounded-full bg-rose-400"
                      style={{ height: `${18 + (i % 3) * 8}px`, animationDelay: `${i * 0.09}s` }}
                    />
                  ))}
                </div>
                <p className="font-mono text-3xl font-semibold tabular-nums text-white">{fmtClock(recSeconds)}</p>
                <p className="text-xs text-mist-400">
                  {source === "mic" ? "Microphone" : "Tab / system"} recording in progress — speak normally
                </p>
                <button type="button" className="btn btn-danger hl-rec" onClick={stopRecording}>
                  <StopIcon /> Stop &amp; transcribe
                </button>
              </>
            ) : (
              <>
                <span className="grid size-14 place-items-center rounded-2xl bg-violet-500/15 text-violet-400 ring-1 ring-violet-400/25">
                  <MicIcon width={26} height={26} />
                </span>
                <p className="max-w-sm text-sm text-mist-300">
                  {source === "mic"
                    ? "Record a meeting, voice note or lecture straight from your microphone."
                    : "Share a browser tab or window with “Share audio” ticked to capture a call playing on this computer."}
                </p>
                <button type="button" className="btn btn-primary" disabled={busy || engineDown} onClick={() => void startRecording()}>
                  <MicIcon /> Start recording
                </button>
              </>
            )}
          </div>
        </div>

        <div className="card p-5 sm:p-6">
          <h2 className="flex items-center gap-2 text-base font-semibold text-white">
            <UploadIcon className="text-teal-400" /> Upload a file
          </h2>
          <label
            htmlFor="audio-file"
            onDragOver={(e) => e.preventDefault()}
            onDrop={(e) => {
              e.preventDefault();
              if (busy || phase === "recording") return;
              onFile(e.dataTransfer.files?.[0]);
            }}
            className={`mt-4 flex cursor-pointer flex-col items-center justify-center gap-3 rounded-2xl border border-dashed px-4 py-8 text-center transition ${
              busy ? "pointer-events-none opacity-50" : "border-white/12 bg-ink-900/40 hover:border-teal-400/40 hover:bg-teal-400/[0.04]"
            }`}
          >
            <span className="grid size-12 place-items-center rounded-2xl bg-teal-400/10 text-teal-400 ring-1 ring-teal-400/20">
              <UploadIcon width={22} height={22} />
            </span>
            <span className="text-sm text-mist-200">
              <span className="font-medium text-white">Choose a file</span> or drag it here
            </span>
            <span className="text-xs text-mist-400">mp3, wav, m4a, mp4, webm, mov, ogg, flac · up to 500 MB</span>
            <input
              ref={fileRef}
              id="audio-file"
              type="file"
              className="sr-only"
              accept="audio/*,video/*,.mkv,.m4a,.opus"
              onChange={(e) => onFile(e.target.files?.[0])}
            />
          </label>

          <div className="mt-5 grid gap-3 sm:grid-cols-2">
            <div>
              <label className="label" htmlFor="model">
                Whisper model
              </label>
              <select id="model" className="input" value={model} onChange={(e) => setModel(e.target.value)} disabled={busy}>
                {MODELS.map((m) => (
                  <option key={m.value} value={m.value}>
                    {m.label}
                  </option>
                ))}
              </select>
            </div>
            <div>
              <label className="label" htmlFor="language">
                Spoken language
              </label>
              <select id="language" className="input" value={language} onChange={(e) => setLanguage(e.target.value)} disabled={busy}>
                {LANGUAGES.map((l) => (
                  <option key={l.value} value={l.value}>
                    {l.label}
                  </option>
                ))}
              </select>
            </div>
          </div>
          <p className="mt-3 text-xs leading-relaxed text-mist-400">
            First time a model is used it downloads once (tiny ≈ 75 MB, base ≈ 145 MB, small ≈ 480 MB) and is cached
            on this machine for offline use. Bigger models are more accurate but slower on CPU.
          </p>
        </div>
      </section>

      {(busy || phase === "done" || phase === "error") && (
        <section className="card p-5 sm:p-6" aria-live="polite">
          {phase === "error" && (
            <div className="flex flex-wrap items-start justify-between gap-3">
              <div>
                <h2 className="text-base font-semibold text-rose-400">Could not finish</h2>
                <p className="mt-1 max-w-2xl text-sm text-mist-300">{error}</p>
              </div>
              <div className="flex gap-2">
                <button type="button" className="btn btn-ghost" onClick={() => void loadHealth()}>
                  Check engine
                </button>
                <button type="button" className="btn btn-primary" onClick={reset}>
                  Try again
                </button>
              </div>
            </div>
          )}

          {busy && (
            <div>
              <div className="flex items-center justify-between gap-3">
                <h2 className="flex items-center gap-2 text-base font-semibold text-white">
                  <SparkIcon className="text-violet-400" />
                  {phase === "saving"
                    ? "Writing summary & saving…"
                    : phase === "uploading"
                      ? "Sending audio to the local engine…"
                      : STAGE_LABEL[job?.stage ?? "queued"] ?? "Working…"}
                </h2>
                <span className="flex items-center gap-1.5 font-mono text-xs text-mist-400 tabular-nums">
                  <ClockIcon width={14} height={14} /> {elapsed}s
                </span>
              </div>
              <div className="mt-4 h-2 overflow-hidden rounded-full bg-white/[0.07]">
                <div
                  className="h-full rounded-full bg-linear-to-r from-violet-500 to-teal-400 transition-[width] duration-500"
                  style={{ width: `${Math.max(6, Math.round((job?.progress ?? 0) * 100))}%` }}
                />
              </div>
              <p className="mt-2 text-xs text-mist-400">
                {job?.filename ? `${job.filename} · ` : ""}
                {job?.status === "processing" ? `stage: ${job.stage}` : "queued"} — transcription time grows with audio
                length; a 10-minute file is usually a few minutes on CPU.
              </p>
            </div>
          )}

          {phase === "done" && result && (
            <div className="hl-rise">
              <div className="flex flex-wrap items-start justify-between gap-4">
                <div className="min-w-0">
                  <p className="text-xs font-semibold uppercase tracking-[0.14em] text-teal-400">Saved to library</p>
                  <h2 className="mt-1 text-lg font-semibold text-white">{result.title}</h2>
                  <p className="mt-1 text-xs text-mist-400">
                    {fmtClock(result.durationSec)} · {result.segments.length} segments ·{" "}
                    {result.analysis?.wordCount ?? 0} words · language {result.language || "auto"} · model {result.model}
                  </p>
                </div>
                <div className="flex gap-2">
                  <Link href={`/meetings/${result.id}`} className="btn btn-primary">
                    Open meeting
                  </Link>
                  <button type="button" className="btn btn-ghost" onClick={reset}>
                    New transcription
                  </button>
                </div>
              </div>

              {result.analysis && (
                <div className="mt-4 grid gap-4 md:grid-cols-2">
                  <div className="rounded-xl border border-white/8 bg-ink-900/50 p-4">
                    <h3 className="text-xs font-semibold uppercase tracking-[0.12em] text-mist-400">Overview</h3>
                    <p className="mt-2 text-sm leading-relaxed text-mist-200">{result.analysis.overview}</p>
                  </div>
                  <div className="rounded-xl border border-white/8 bg-ink-900/50 p-4">
                    <h3 className="text-xs font-semibold uppercase tracking-[0.12em] text-mist-400">
                      Action items ({result.analysis.actionItems.length})
                    </h3>
                    {result.analysis.actionItems.length ? (
                      <ul className="mt-2 space-y-1.5 text-sm text-mist-200">
                        {result.analysis.actionItems.slice(0, 4).map((a) => (
                          <li key={a.id} className="flex gap-2">
                            <span className="mt-2 size-1.5 shrink-0 rounded-full bg-amber-400" />
                            <span>{a.text}</span>
                          </li>
                        ))}
                      </ul>
                    ) : (
                      <p className="mt-2 text-sm text-mist-400">No clear action items were detected.</p>
                    )}
                  </div>
                </div>
              )}
            </div>
          )}
        </section>
      )}

      <section className="grid gap-4 sm:grid-cols-3">
        {[
          { title: "Unlimited minutes", body: "No quota and no billing. Your CPU/GPU is the only limit." },
          { title: "Private by design", body: "Audio and transcripts stay in ./data and the engine's temp folder." },
          { title: "Free forever", body: "Open-source Whisper models + built-in SQLite. No API keys required." },
        ].map((c) => (
          <div key={c.title} className="card p-4">
            <h3 className="text-sm font-semibold text-white">{c.title}</h3>
            <p className="mt-1 text-xs leading-relaxed text-mist-400">{c.body}</p>
          </div>
        ))}
      </section>
    </div>
  );
}
