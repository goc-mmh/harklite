"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useMemo, useRef, useState } from "react";
import { fmtClock, fmtDateTime } from "@/lib/format";
import type { Meeting } from "@/lib/types";
import {
  ArrowLeftIcon,
  CheckIcon,
  ClockIcon,
  DownloadIcon,
  RefreshIcon,
  SearchIcon,
  SparkIcon,
  TrashIcon,
} from "./icons";

const EXPORTS = [
  { format: "md", label: "Markdown (.md)" },
  { format: "txt", label: "Plain text (.txt)" },
  { format: "srt", label: "Subtitles (.srt)" },
  { format: "vtt", label: "WebVTT (.vtt)" },
  { format: "json", label: "JSON (.json)" },
] as const;

const SENTIMENT_STYLE: Record<string, string> = {
  positive: "text-teal-400 border-teal-400/25 bg-teal-400/10",
  neutral: "text-mist-300 border-white/10 bg-white/[0.05]",
  negative: "text-rose-400 border-rose-400/25 bg-rose-400/10",
};

export function MeetingView({ meeting: initial }: { meeting: Meeting }) {
  const router = useRouter();
  const [meeting, setMeeting] = useState(initial);
  const [title, setTitle] = useState(initial.title);
  const [notes, setNotes] = useState(initial.notes);
  const [notesState, setNotesState] = useState<"idle" | "saving" | "saved">("idle");
  const [query, setQuery] = useState("");
  const [summarizing, setSummarizing] = useState(false);
  const [summarizeError, setSummarizeError] = useState<string | null>(null);
  const [copied, setCopied] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const notesTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  const segments = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return meeting.segments;
    return meeting.segments.filter((s) => s.text.toLowerCase().includes(q));
  }, [meeting.segments, query]);

  const patch = async (body: Record<string, unknown>) => {
    const res = await fetch(`/api/meetings/${meeting.id}`, {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    const data = (await res.json()) as { meeting?: Meeting };
    if (data.meeting) setMeeting(data.meeting);
    return data.meeting ?? null;
  };

  const saveTitle = async () => {
    const clean = title.trim();
    if (!clean || clean === meeting.title) {
      setTitle(meeting.title);
      return;
    }
    await patch({ title: clean });
  };

  const onNotesChange = (value: string) => {
    setNotes(value);
    setNotesState("saving");
    if (notesTimer.current) clearTimeout(notesTimer.current);
    notesTimer.current = setTimeout(async () => {
      await patch({ notes: value });
      setNotesState("saved");
      setTimeout(() => setNotesState("idle"), 1800);
    }, 700);
  };

  const toggleAction = async (actionId: string, done: boolean) => {
    const res = await fetch(`/api/meetings/${meeting.id}/actions`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ actionId, done }),
    });
    const data = (await res.json()) as { meeting?: Meeting };
    if (data.meeting) setMeeting(data.meeting);
  };

  const regenerate = async () => {
    setSummarizing(true);
    setSummarizeError(null);
    try {
      const res = await fetch(`/api/meetings/${meeting.id}/summarize`, { method: "POST" });
      const data = (await res.json()) as { meeting?: Meeting; error?: string };
      if (!res.ok || !data.meeting) throw new Error(data.error || "Summarise failed");
      setMeeting(data.meeting);
    } catch (err) {
      setSummarizeError(err instanceof Error ? err.message : "Summarise failed");
    } finally {
      setSummarizing(false);
    }
  };

  const copyTranscript = async () => {
    try {
      await navigator.clipboard.writeText(meeting.transcript);
      setCopied(true);
      setTimeout(() => setCopied(false), 1600);
    } catch {
      setCopied(false);
    }
  };

  const remove = async () => {
    if (!window.confirm("Delete this meeting and its transcript? This cannot be undone.")) return;
    setDeleting(true);
    const res = await fetch(`/api/meetings/${meeting.id}`, { method: "DELETE" });
    if (res.ok) router.push("/library");
    else setDeleting(false);
  };

  const a = meeting.analysis;
  const doneCount = a?.actionItems.filter((i) => i.done).length ?? 0;

  return (
    <div className="space-y-6">
      <div className="hl-rise">
        <Link href="/library" className="btn btn-ghost mb-4 -ml-1 px-3 py-1.5 text-xs">
          <ArrowLeftIcon width={14} height={14} /> Library
        </Link>
        <div className="flex flex-wrap items-start justify-between gap-4">
          <div className="min-w-0 flex-1">
            <input
              aria-label="Meeting title"
              value={title}
              onChange={(e) => setTitle(e.target.value)}
              onBlur={() => void saveTitle()}
              onKeyDown={(e) => {
                if (e.key === "Enter") (e.target as HTMLInputElement).blur();
              }}
              className="w-full rounded-lg bg-transparent text-2xl font-semibold tracking-tight text-white outline-none transition hover:bg-white/[0.04] focus:bg-white/[0.06] focus:ring-2 focus:ring-violet-500/30 sm:text-3xl"
            />
            <div className="mt-2 flex flex-wrap items-center gap-2 text-xs text-mist-400">
              <span className="inline-flex items-center gap-1">
                <ClockIcon width={13} height={13} /> {fmtClock(meeting.durationSec)}
              </span>
              <span>·</span>
              <span>{fmtDateTime(meeting.createdAt)}</span>
              <span>·</span>
              <span>{meeting.language || "auto-detect"}</span>
              <span>·</span>
              <span>model {meeting.model || "—"}</span>
              <span>·</span>
              <span>{a?.wordCount ?? 0} words</span>
              {a && (
                <span className={`rounded-full border px-2 py-0.5 ${SENTIMENT_STYLE[a.sentiment] ?? SENTIMENT_STYLE.neutral}`}>
                  {a.sentiment} tone
                </span>
              )}
            </div>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <a href={`/api/meetings/${meeting.id}/export?format=md`} download className="btn btn-ghost">
              <DownloadIcon /> Markdown
            </a>
            <details className="relative">
              <summary className="btn btn-ghost list-none cursor-pointer">More exports</summary>
              <div className="card absolute right-0 z-20 mt-1 w-48 bg-ink-850 p-1.5">
                {EXPORTS.map((e) => (
                  <a
                    key={e.format}
                    href={`/api/meetings/${meeting.id}/export?format=${e.format}`}
                    download
                    className="block rounded-lg px-3 py-2 text-sm text-mist-200 hover:bg-white/[0.07] hover:text-white"
                  >
                    {e.label}
                  </a>
                ))}
              </div>
            </details>
            <button type="button" className="btn btn-danger" onClick={() => void remove()} disabled={deleting}>
              <TrashIcon /> {deleting ? "Deleting…" : "Delete"}
            </button>
          </div>
        </div>
      </div>

      <div className="grid gap-5 xl:grid-cols-[minmax(0,1fr)_minmax(0,1.05fr)]">
        {/* Summary column */}
        <section className="card p-5 sm:p-6">
          <div className="flex items-center justify-between gap-3">
            <h2 className="flex items-center gap-2 text-base font-semibold text-white">
              <SparkIcon className="text-violet-400" /> Summary
            </h2>
            <button type="button" className="btn btn-ghost px-3 py-1.5 text-xs" onClick={() => void regenerate()} disabled={summarizing}>
              <RefreshIcon width={14} height={14} /> {summarizing ? "Summarising…" : "Regenerate"}
            </button>
          </div>
          {summarizeError && <p className="mt-2 text-xs text-rose-400">{summarizeError}</p>}

          {!a ? (
            <p className="mt-4 text-sm text-mist-400">
              No summary yet. Press <span className="text-mist-200">Regenerate</span> to build one from the transcript.
            </p>
          ) : (
            <div className="mt-4 space-y-5">
              <div>
                <h3 className="label">Overview</h3>
                <p className="text-sm leading-relaxed text-mist-200">{a.overview}</p>
              </div>

              {a.keyPoints.length > 0 && (
                <div>
                  <h3 className="label">Key points</h3>
                  <ul className="space-y-2">
                    {a.keyPoints.map((p, i) => (
                      <li key={i} className="flex gap-2.5 text-sm leading-relaxed text-mist-200">
                        <span className="mt-2 size-1.5 shrink-0 rounded-full bg-violet-400" />
                        <span>{p}</span>
                      </li>
                    ))}
                  </ul>
                </div>
              )}

              <div>
                <h3 className="label">
                  Action items · {doneCount}/{a.actionItems.length} done
                </h3>
                {a.actionItems.length === 0 ? (
                  <p className="text-sm text-mist-400">None detected. You can spot them in the transcript below.</p>
                ) : (
                  <ul className="space-y-2">
                    {a.actionItems.map((item) => (
                      <li
                        key={item.id}
                        className="flex items-start gap-3 rounded-xl border border-white/8 bg-ink-900/50 px-3 py-2.5"
                      >
                        <button
                          type="button"
                          role="checkbox"
                          aria-checked={item.done}
                          aria-label={item.done ? "Mark as not done" : "Mark as done"}
                          onClick={() => void toggleAction(item.id, !item.done)}
                          className={`mt-0.5 grid size-5 shrink-0 place-items-center rounded-md border transition ${
                            item.done ? "border-teal-400 bg-teal-400/20 text-teal-400" : "border-white/20 text-transparent hover:border-white/40"
                          }`}
                        >
                          <CheckIcon width={13} height={13} />
                        </button>
                        <div className="min-w-0 flex-1">
                          <p className={`text-sm leading-relaxed ${item.done ? "text-mist-400 line-through" : "text-mist-100"}`}>
                            {item.text}
                          </p>
                          {(item.owner || item.due) && (
                            <div className="mt-1 flex flex-wrap gap-1.5">
                              {item.owner && <span className="chip">owner: {item.owner}</span>}
                              {item.due && <span className="chip text-amber-400">due: {item.due}</span>}
                            </div>
                          )}
                        </div>
                      </li>
                    ))}
                  </ul>
                )}
              </div>

              {a.decisions.length > 0 && (
                <div>
                  <h3 className="label">Decisions</h3>
                  <ul className="space-y-1.5">
                    {a.decisions.map((d, i) => (
                      <li key={i} className="flex gap-2.5 text-sm text-mist-200">
                        <CheckIcon className="mt-0.5 shrink-0 text-teal-400" width={15} height={15} />
                        <span>{d}</span>
                      </li>
                    ))}
                  </ul>
                </div>
              )}

              {a.questions.length > 0 && (
                <div>
                  <h3 className="label">Open questions</h3>
                  <ul className="space-y-1.5">
                    {a.questions.map((q, i) => (
                      <li key={i} className="text-sm text-mist-200">
                        <span className="mr-2 text-mist-400">?</span>
                        {q}
                      </li>
                    ))}
                  </ul>
                </div>
              )}

              {a.topics.length > 0 && (
                <div>
                  <h3 className="label">Topics</h3>
                  <div className="flex flex-wrap gap-1.5">
                    {a.topics.map((t) => (
                      <button
                        key={t.label}
                        type="button"
                        className="chip transition hover:border-violet-400/40 hover:text-white"
                        onClick={() => setQuery(t.label)}
                      >
                        {t.label}
                      </button>
                    ))}
                  </div>
                </div>
              )}

              <p className="text-[11px] text-mist-400">
                Generated {a.generator === "ollama" ? "with your local Ollama model" : "by the built-in extractive summariser"} ·{" "}
                {fmtDateTime(a.generatedAt)}
              </p>
            </div>
          )}

          <div className="mt-6 border-t border-white/8 pt-5">
            <label htmlFor="notes" className="label">
              Your notes
            </label>
            <textarea
              id="notes"
              value={notes}
              onChange={(e) => onNotesChange(e.target.value)}
              rows={5}
              placeholder="Add your own notes, follow-ups or context…"
              className="input resize-y leading-relaxed"
            />
            <p className="mt-1.5 h-4 text-[11px] text-mist-400">
              {notesState === "saving" ? "Saving…" : notesState === "saved" ? "Saved locally" : ""}
            </p>
          </div>
        </section>

        {/* Transcript column */}
        <section className="card flex min-h-[420px] flex-col p-5 sm:p-6">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <h2 className="text-base font-semibold text-white">Transcript</h2>
            <button type="button" className="btn btn-ghost px-3 py-1.5 text-xs" onClick={() => void copyTranscript()}>
              {copied ? "Copied!" : "Copy transcript"}
            </button>
          </div>

          <div className="relative mt-3">
            <SearchIcon className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-mist-400" width={15} height={15} />
            <input
              type="search"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Search inside the transcript…"
              aria-label="Search transcript"
              className="input pl-9"
            />
          </div>

          {meeting.segments.length > 0 ? (
            <ol className="mt-4 flex-1 space-y-2 overflow-y-auto pr-1" style={{ maxHeight: "62vh" }}>
              {segments.map((seg, i) => (
                <li key={`${seg.start}-${i}`} className="flex gap-3 rounded-lg px-2 py-1.5 transition hover:bg-white/[0.04]">
                  <span className="w-14 shrink-0 pt-0.5 font-mono text-[11px] text-violet-400 tabular-nums">
                    {fmtClock(seg.start)}
                  </span>
                  <p className="text-sm leading-relaxed text-mist-200">{seg.text}</p>
                </li>
              ))}
              {segments.length === 0 && (
                <li className="px-2 py-6 text-center text-sm text-mist-400">No segments match “{query}”.</li>
              )}
            </ol>
          ) : (
            <p className="mt-4 whitespace-pre-wrap text-sm leading-relaxed text-mist-200">{meeting.transcript}</p>
          )}
        </section>
      </div>
    </div>
  );
}
