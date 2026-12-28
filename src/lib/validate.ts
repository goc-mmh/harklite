import type { Segment } from "./types";

/** Input validation for API routes (no external schema dependency). */

export type ValidatedNewMeeting = {
  title?: string;
  transcript: string;
  segments: Segment[];
  durationSec: number;
  language: string;
  model: string;
  source: "upload" | "recording";
  fileName: string | null;
  summarize: boolean;
  engine: "local" | "ollama" | "auto";
};

export class ValidationError extends Error {}

function asString(v: unknown, fallback = ""): string {
  return typeof v === "string" ? v : fallback;
}

export function parseSegments(v: unknown): Segment[] {
  if (!Array.isArray(v)) return [];
  const out: Segment[] = [];
  for (const item of v) {
    if (!item || typeof item !== "object") continue;
    const rec = item as Record<string, unknown>;
    const text = asString(rec.text).trim();
    const start = Number(rec.start);
    const end = Number(rec.end);
    if (!text || !Number.isFinite(start) || !Number.isFinite(end)) continue;
    out.push({ start: Math.max(0, start), end: Math.max(start, end), text });
  }
  return out;
}

export function parseNewMeeting(body: unknown): ValidatedNewMeeting {
  if (!body || typeof body !== "object") throw new ValidationError("Body must be a JSON object");
  const b = body as Record<string, unknown>;
  const transcript = asString(b.transcript).trim();
  const segments = parseSegments(b.segments);
  if (!transcript && segments.length === 0) {
    throw new ValidationError("transcript or segments is required");
  }
  const source = b.source === "recording" ? "recording" : "upload";
  const duration = Number(b.durationSec);
  const language = asString(b.language).trim().slice(0, 24);
  const model = asString(b.model).trim().slice(0, 64);
  const title = asString(b.title).trim().slice(0, 200);
  const fileName = asString(b.fileName).trim().slice(0, 255) || null;
  const engine = b.engine === "local" || b.engine === "ollama" || b.engine === "auto" ? b.engine : "auto";
  return {
    title: title || undefined,
    transcript: transcript || segments.map((s) => s.text).join(" "),
    segments,
    durationSec: Number.isFinite(duration) && duration > 0 ? Math.min(duration, 60 * 60 * 24) : 0,
    language,
    model,
    source,
    fileName,
    summarize: b.summarize !== false,
    engine,
  };
}

export type ValidatedMeetingPatch = {
  title?: string;
  notes?: string;
  tags?: string[];
  transcript?: string;
};

export function parseMeetingPatch(body: unknown): ValidatedMeetingPatch {
  if (!body || typeof body !== "object") throw new ValidationError("Body must be a JSON object");
  const b = body as Record<string, unknown>;
  const patch: ValidatedMeetingPatch = {};
  if (typeof b.title === "string") patch.title = b.title.trim().slice(0, 200);
  if (typeof b.notes === "string") patch.notes = b.notes.slice(0, 20_000);
  if (typeof b.transcript === "string") patch.transcript = b.transcript.slice(0, 2_000_000);
  if (Array.isArray(b.tags)) {
    patch.tags = b.tags
      .filter((t): t is string => typeof t === "string")
      .map((t) => t.trim().toLowerCase().slice(0, 32))
      .filter(Boolean)
      .slice(0, 12);
  }
  if (Object.keys(patch).length === 0) throw new ValidationError("No editable fields supplied");
  return patch;
}

export const EXPORT_FORMATS = ["srt", "vtt", "md", "txt", "json"] as const;
export type ExportFormatInput = (typeof EXPORT_FORMATS)[number];

export function parseExportFormat(v: string | null): ExportFormatInput {
  return (EXPORT_FORMATS as readonly string[]).includes(v ?? "") ? (v as ExportFormatInput) : "md";
}
