import fs from "node:fs";
import path from "node:path";
import { DatabaseSync } from "node:sqlite";
import type { ActionItem, Meeting, MeetingAnalysis, MeetingSummary } from "./types";
import { clip } from "./format";

/**
 * Zero-setup local storage: one SQLite file (built into Node 22+, no native
 * build step, no server, no account). Override the location with HARKLITE_DATA_DIR.
 */
export function dataDir(): string {
  const dir = process.env.HARKLITE_DATA_DIR || path.join(process.cwd(), "data");
  fs.mkdirSync(dir, { recursive: true });
  return dir;
}

const DB_FILE = () => path.join(dataDir(), "harklite.db");

type MeetingRow = {
  id: string;
  title: string;
  created_at: string;
  updated_at: string;
  duration_sec: number;
  language: string;
  model: string;
  source: string;
  file_name: string | null;
  transcript: string;
  segments_json: string;
  analysis_json: string | null;
  notes: string;
  tags_json: string;
};

type GlobalWithDb = typeof globalThis & { __harkliteDb?: DatabaseSync };

function db(): DatabaseSync {
  const g = globalThis as GlobalWithDb;
  if (g.__harkliteDb) return g.__harkliteDb;
  const conn = new DatabaseSync(DB_FILE());
  conn.exec("PRAGMA journal_mode = WAL;");
  conn.exec(`
    CREATE TABLE IF NOT EXISTS meetings (
      id TEXT PRIMARY KEY,
      title TEXT NOT NULL,
      created_at TEXT NOT NULL,
      updated_at TEXT NOT NULL,
      duration_sec REAL NOT NULL DEFAULT 0,
      language TEXT NOT NULL DEFAULT '',
      model TEXT NOT NULL DEFAULT '',
      source TEXT NOT NULL DEFAULT 'upload',
      file_name TEXT,
      transcript TEXT NOT NULL DEFAULT '',
      segments_json TEXT NOT NULL DEFAULT '[]',
      analysis_json TEXT,
      notes TEXT NOT NULL DEFAULT '',
      tags_json TEXT NOT NULL DEFAULT '[]'
    );
    CREATE INDEX IF NOT EXISTS idx_meetings_created ON meetings(created_at DESC);
  `);
  g.__harkliteDb = conn;
  return conn;
}

function parseJson<T>(raw: string | null, fallback: T): T {
  if (!raw) return fallback;
  try {
    return JSON.parse(raw) as T;
  } catch {
    return fallback;
  }
}

function rowToMeeting(row: MeetingRow): Meeting {
  return {
    id: row.id,
    title: row.title,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
    durationSec: Number(row.duration_sec) || 0,
    language: row.language || "",
    model: row.model || "",
    source: row.source === "recording" ? "recording" : "upload",
    fileName: row.file_name,
    transcript: row.transcript || "",
    segments: parseJson(row.segments_json, []),
    analysis: parseJson<MeetingAnalysis | null>(row.analysis_json, null),
    notes: row.notes || "",
    tags: parseJson<string[]>(row.tags_json, []),
  };
}

export type NewMeeting = {
  id?: string;
  title?: string;
  durationSec: number;
  language: string;
  model: string;
  source: "upload" | "recording";
  fileName: string | null;
  transcript: string;
  segments: Meeting["segments"];
};

export function createMeeting(input: NewMeeting): Meeting {
  const now = new Date().toISOString();
  const id = input.id || crypto.randomUUID();
  const title = (input.title || "").trim() || "Untitled recording";
  db()
    .prepare(
      `INSERT INTO meetings (id, title, created_at, updated_at, duration_sec, language, model, source, file_name, transcript, segments_json)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    )
    .run(
      id,
      title,
      now,
      now,
      input.durationSec,
      input.language,
      input.model,
      input.source,
      input.fileName,
      input.transcript,
      JSON.stringify(input.segments ?? []),
    );
  return getMeeting(id) as Meeting;
}

export function listMeetings(): MeetingSummary[] {
  const rows = db()
    .prepare(
      `SELECT id, title, created_at, updated_at, duration_sec, language, model, source, file_name,
              transcript, segments_json, analysis_json, notes, tags_json
       FROM meetings ORDER BY created_at DESC`,
    )
    .all() as MeetingRow[];
  return rows.map((row) => {
    const m = rowToMeeting(row);
    const analysis = m.analysis;
    return {
      id: m.id,
      title: m.title,
      createdAt: m.createdAt,
      updatedAt: m.updatedAt,
      durationSec: m.durationSec,
      language: m.language,
      model: m.model,
      source: m.source,
      fileName: m.fileName,
      tags: m.tags,
      excerpt: clip(analysis?.overview || m.transcript, 170),
      segmentCount: m.segments.length,
      wordCount: analysis?.wordCount ?? 0,
      actionCount: analysis?.actionItems.length ?? 0,
      sentiment: analysis?.sentiment ?? null,
    };
  });
}

export function getMeeting(id: string): Meeting | null {
  const row = db().prepare("SELECT * FROM meetings WHERE id = ?").get(id) as MeetingRow | undefined;
  return row ? rowToMeeting(row) : null;
}

export type MeetingPatch = Partial<
  Pick<Meeting, "title" | "notes" | "tags" | "analysis" | "transcript" | "segments">
>;

export function updateMeeting(id: string, patch: MeetingPatch): Meeting | null {
  const current = getMeeting(id);
  if (!current) return null;
  const next: Meeting = {
    ...current,
    ...patch,
    title: (patch.title ?? current.title).trim() || "Untitled recording",
    updatedAt: new Date().toISOString(),
  };
  db()
    .prepare(
      `UPDATE meetings SET title = ?, updated_at = ?, transcript = ?, segments_json = ?, analysis_json = ?, notes = ?, tags_json = ? WHERE id = ?`,
    )
    .run(
      next.title,
      next.updatedAt,
      next.transcript,
      JSON.stringify(next.segments),
      next.analysis ? JSON.stringify(next.analysis) : null,
      next.notes,
      JSON.stringify(next.tags),
      id,
    );
  return getMeeting(id);
}

export function deleteMeeting(id: string): boolean {
  const res = db().prepare("DELETE FROM meetings WHERE id = ?").run(id);
  return Number(res.changes) > 0;
}

export function toggleActionItem(id: string, actionId: string, done: boolean): Meeting | null {
  const m = getMeeting(id);
  if (!m?.analysis) return null;
  const items: ActionItem[] = m.analysis.actionItems.map((a) =>
    a.id === actionId ? { ...a, done } : a,
  );
  return updateMeeting(id, { analysis: { ...m.analysis, actionItems: items } });
}

export function meetingStats() {
  const row = db()
    .prepare(
      `SELECT COUNT(*) AS total, COALESCE(SUM(duration_sec), 0) AS seconds,
              COALESCE(SUM(LENGTH(transcript)), 0) AS chars FROM meetings`,
    )
    .get() as { total: number; seconds: number; chars: number };
  return {
    total: Number(row.total) || 0,
    seconds: Number(row.seconds) || 0,
    chars: Number(row.chars) || 0,
  };
}
