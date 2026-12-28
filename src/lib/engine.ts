import type { EngineHealth, EngineJob, Segment } from "./types";

/** Server-side client for the local Python transcription engine. */
export function engineUrl(): string {
  return (process.env.HARKLITE_ENGINE_URL || "http://127.0.0.1:8178").replace(/\/$/, "");
}

type RawHealth = {
  ok?: boolean;
  default_model?: string;
  device?: string;
  compute_type?: string;
  loaded_models?: string[];
  queue_length?: number;
};

type RawJob = {
  id: string;
  status: EngineJob["status"];
  stage?: string;
  progress?: number;
  filename?: string;
  size_bytes?: number;
  model?: string;
  language?: string;
  duration?: number;
  segments?: Segment[];
  text?: string;
  error?: string | null;
  elapsed?: number;
};

export async function engineHealth(timeoutMs = 2500): Promise<EngineHealth> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(`${engineUrl()}/health`, { cache: "no-store", signal: controller.signal });
    if (!res.ok) throw new Error(`Engine responded ${res.status}`);
    const raw = (await res.json()) as RawHealth;
    return {
      ok: Boolean(raw.ok),
      defaultModel: raw.default_model ?? "base",
      device: raw.device ?? "cpu",
      computeType: raw.compute_type ?? "int8",
      loadedModels: raw.loaded_models ?? [],
      queueLength: raw.queue_length ?? 0,
    };
  } catch (err) {
    return {
      ok: false,
      defaultModel: process.env.HARKLITE_STT_MODEL || "base",
      device: "unknown",
      computeType: "unknown",
      loadedModels: [],
      queueLength: 0,
      error:
        err instanceof Error && err.name === "AbortError"
          ? "Engine did not answer in time"
          : err instanceof Error
            ? err.message
            : "Engine unreachable",
    };
  } finally {
    clearTimeout(timer);
  }
}

export async function submitTranscription(
  file: Blob,
  filename: string,
  model: string,
  language: string,
): Promise<{ id: string; status: EngineJob["status"] }> {
  const form = new FormData();
  form.set("file", file, filename);
  if (model) form.set("model", model);
  if (language) form.set("language", language);
  const res = await fetch(`${engineUrl()}/transcribe`, { method: "POST", body: form });
  if (!res.ok) {
    let detail = `Engine responded ${res.status}`;
    try {
      const body = (await res.json()) as { detail?: string };
      if (body.detail) detail = body.detail;
    } catch {
      /* ignore */
    }
    throw new Error(detail);
  }
  const data = (await res.json()) as { id: string; status: EngineJob["status"] };
  return { id: data.id, status: data.status };
}

export async function fetchEngineJob(id: string): Promise<EngineJob | null> {
  const res = await fetch(`${engineUrl()}/jobs/${encodeURIComponent(id)}`, { cache: "no-store" });
  if (res.status === 404) return null;
  if (!res.ok) throw new Error(`Engine responded ${res.status}`);
  const raw = (await res.json()) as RawJob;
  return {
    id: raw.id,
    status: raw.status,
    stage: raw.stage ?? raw.status,
    progress: raw.progress ?? 0,
    filename: raw.filename ?? "audio",
    sizeBytes: raw.size_bytes ?? 0,
    model: raw.model ?? "",
    language: raw.language ?? "",
    duration: raw.duration ?? 0,
    segments: raw.segments ?? [],
    text: raw.text ?? "",
    error: raw.error ?? null,
    elapsed: raw.elapsed ?? 0,
  };
}
