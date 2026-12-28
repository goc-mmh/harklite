"use client";

import Link from "next/link";
import { useMemo, useState } from "react";
import { fmtClock, fmtDate, clip } from "@/lib/format";
import type { MeetingSummary } from "@/lib/types";
import { ClockIcon, LibraryIcon, MicIcon, SearchIcon, SparkIcon, UploadIcon } from "./icons";

const SENTIMENT_STYLE: Record<string, string> = {
  positive: "text-teal-400 border-teal-400/25 bg-teal-400/10",
  neutral: "text-mist-300 border-white/10 bg-white/[0.05]",
  negative: "text-rose-400 border-rose-400/25 bg-rose-400/10",
};

export function LibraryView({ initialItems }: { initialItems: MeetingSummary[] }) {
  const [items, setItems] = useState(initialItems);
  const [query, setQuery] = useState("");
  const [sort, setSort] = useState<"newest" | "longest" | "title">("newest");
  const [refreshing, setRefreshing] = useState(false);

  const visible = useMemo(() => {
    const q = query.trim().toLowerCase();
    const filtered = q
      ? items.filter(
          (m) =>
            m.title.toLowerCase().includes(q) ||
            m.excerpt.toLowerCase().includes(q) ||
            m.tags.some((t) => t.includes(q)),
        )
      : items;
    return [...filtered].sort((a, b) => {
      if (sort === "longest") return b.durationSec - a.durationSec;
      if (sort === "title") return a.title.localeCompare(b.title);
      return new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime();
    });
  }, [items, query, sort]);

  const refresh = async () => {
    setRefreshing(true);
    try {
      const res = await fetch("/api/meetings", { cache: "no-store" });
      const data = (await res.json()) as { items: MeetingSummary[] };
      setItems(data.items ?? []);
    } finally {
      setRefreshing(false);
    }
  };

  const totalMinutes = Math.round(items.reduce((sum, m) => sum + m.durationSec, 0) / 60);
  const openActions = items.reduce((sum, m) => sum + m.actionCount, 0);

  return (
    <div className="space-y-6">
      <header className="hl-rise flex flex-wrap items-end justify-between gap-4">
        <div>
          <p className="mb-1.5 text-xs font-semibold uppercase tracking-[0.16em] text-violet-400">Library</p>
          <h1 className="text-2xl font-semibold tracking-tight text-white sm:text-3xl">Your recordings</h1>
          <p className="mt-2 text-sm text-mist-300">
            {items.length} meeting{items.length === 1 ? "" : "s"} · {totalMinutes} min transcribed · {openActions}{" "}
            action item{openActions === 1 ? "" : "s"} found
          </p>
        </div>
        <div className="flex gap-2">
          <button type="button" className="btn btn-ghost" onClick={() => void refresh()} disabled={refreshing}>
            {refreshing ? "Refreshing…" : "Refresh"}
          </button>
          <Link href="/" className="btn btn-primary">
            <MicIcon /> New recording
          </Link>
        </div>
      </header>

      <div className="card flex flex-col gap-3 p-4 sm:flex-row sm:items-center">
        <div className="relative flex-1">
          <SearchIcon className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-mist-400" width={16} height={16} />
          <input
            type="search"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Search titles, summaries and tags…"
            aria-label="Search meetings"
            className="input pl-9"
          />
        </div>
        <select
          aria-label="Sort meetings"
          className="input sm:w-48"
          value={sort}
          onChange={(e) => setSort(e.target.value as typeof sort)}
        >
          <option value="newest">Newest first</option>
          <option value="longest">Longest first</option>
          <option value="title">Title A–Z</option>
        </select>
      </div>

      {items.length === 0 ? (
        <div className="card flex flex-col items-center gap-3 px-6 py-16 text-center">
          <span className="grid size-14 place-items-center rounded-2xl bg-violet-500/15 text-violet-400">
            <LibraryIcon width={26} height={26} />
          </span>
          <h2 className="text-lg font-semibold text-white">Nothing saved yet</h2>
          <p className="max-w-sm text-sm text-mist-400">
            Record a meeting or upload an audio file in the Studio — the transcript, summary and action items will show up
            here.
          </p>
          <Link href="/" className="btn btn-primary mt-1">
            <UploadIcon /> Go to Studio
          </Link>
        </div>
      ) : visible.length === 0 ? (
        <div className="card px-6 py-10 text-center text-sm text-mist-400">
          No meetings match “{query}”.
        </div>
      ) : (
        <ul className="grid gap-4 md:grid-cols-2 xl:grid-cols-3">
          {visible.map((m) => (
            <li key={m.id} className="hl-rise">
              <Link
                href={`/meetings/${m.id}`}
                className="card group flex h-full flex-col p-5 transition hover:border-violet-400/35 hover:bg-white/[0.055] focus-visible:outline-2 focus-visible:outline-violet-400"
              >
                <div className="flex items-start justify-between gap-3">
                  <h2 className="text-[15px] font-semibold leading-snug text-white group-hover:text-violet-400">
                    {m.title}
                  </h2>
                  <span className="chip shrink-0">
                    {m.source === "recording" ? <MicIcon width={12} height={12} /> : <UploadIcon width={12} height={12} />}
                    {m.source}
                  </span>
                </div>
                <p className="mt-2 line-clamp-3 flex-1 text-sm leading-relaxed text-mist-300">
                  {clip(m.excerpt, 200) || "No transcript text available."}
                </p>
                <div className="mt-4 flex flex-wrap items-center gap-2 text-[11px] text-mist-400">
                  <span className="inline-flex items-center gap-1">
                    <ClockIcon width={12} height={12} /> {fmtClock(m.durationSec)}
                  </span>
                  <span>·</span>
                  <span>{fmtDate(m.createdAt)}</span>
                  <span>·</span>
                  <span>{m.language || "auto"}</span>
                  {m.actionCount > 0 && (
                    <span className="ml-auto inline-flex items-center gap-1 rounded-full border border-amber-400/25 bg-amber-400/10 px-2 py-0.5 text-amber-400">
                      <SparkIcon width={11} height={11} /> {m.actionCount}
                    </span>
                  )}
                  {m.sentiment && (
                    <span className={`rounded-full border px-2 py-0.5 ${SENTIMENT_STYLE[m.sentiment] ?? SENTIMENT_STYLE.neutral}`}>
                      {m.sentiment}
                    </span>
                  )}
                </div>
              </Link>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
