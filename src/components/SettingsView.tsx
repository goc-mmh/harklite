"use client";

import { useState } from "react";
import type { EngineHealth } from "@/lib/types";
import { RefreshIcon } from "./icons";

type Stats = { total: number; seconds: number; chars: number };

type Props = {
  initialEngine: EngineHealth;
  initialStats: Stats;
  engineUrl: string;
  ollamaUrl: string;
  ollamaModel: string;
  sttModel: string;
};

export function SettingsView({ initialEngine, initialStats, engineUrl, ollamaUrl, ollamaModel, sttModel }: Props) {
  const [engine, setEngine] = useState(initialEngine);
  const [stats, setStats] = useState(initialStats);
  const [checking, setChecking] = useState(false);

  const refresh = async () => {
    setChecking(true);
    try {
      const res = await fetch("/api/health", { cache: "no-store" });
      const data = (await res.json()) as { engine: EngineHealth; stats: Stats };
      setEngine(data.engine);
      setStats(data.stats);
    } finally {
      setChecking(false);
    }
  };

  const minutes = Math.round(stats.seconds / 60);

  return (
    <div className="space-y-6">
      <header className="hl-rise flex flex-wrap items-end justify-between gap-4">
        <div>
          <p className="mb-1.5 text-xs font-semibold uppercase tracking-[0.16em] text-violet-400">Settings</p>
          <h1 className="text-2xl font-semibold tracking-tight text-white sm:text-3xl">Engine &amp; storage</h1>
          <p className="mt-2 text-sm text-mist-300">Read-only overview of how HarkLite is running on this machine.</p>
        </div>
        <button type="button" className="btn btn-ghost" onClick={() => void refresh()} disabled={checking}>
          <RefreshIcon width={15} height={15} /> {checking ? "Checking…" : "Re-check"}
        </button>
      </header>

      <section className="grid gap-4 md:grid-cols-3">
        <div className="card p-5">
          <p className="label">Local database</p>
          <p className="text-3xl font-semibold text-white">{stats.total}</p>
          <p className="mt-1 text-xs text-mist-400">meetings saved in ./data/harklite.db (SQLite)</p>
        </div>
        <div className="card p-5">
          <p className="label">Transcribed</p>
          <p className="text-3xl font-semibold text-white">{minutes}<span className="ml-1 text-base font-normal text-mist-400">min</span></p>
          <p className="mt-1 text-xs text-mist-400">{stats.chars.toLocaleString()} characters of transcript</p>
        </div>
        <div className="card p-5">
          <p className="label">Cost so far</p>
          <p className="text-3xl font-semibold text-teal-400">₹0</p>
          <p className="mt-1 text-xs text-mist-400">no API keys, no metering, no per-minute billing</p>
        </div>
      </section>

      <section className="card p-5 sm:p-6">
        <div className="flex items-center justify-between gap-3">
          <h2 className="text-base font-semibold text-white">Transcription engine (Whisper, local)</h2>
          <span
            className={`chip ${engine.ok ? "border-teal-400/30 bg-teal-400/10 text-teal-400" : "border-rose-400/30 bg-rose-400/10 text-rose-400"}`}
          >
            {engine.ok ? "● online" : "● offline"}
          </span>
        </div>
        <dl className="mt-4 grid gap-x-8 gap-y-3 text-sm sm:grid-cols-2">
          <div className="flex justify-between gap-4 border-b border-white/5 pb-2">
            <dt className="text-mist-400">Engine URL</dt>
            <dd className="font-mono text-xs text-mist-200">{engineUrl}</dd>
          </div>
          <div className="flex justify-between gap-4 border-b border-white/5 pb-2">
            <dt className="text-mist-400">Default model</dt>
            <dd className="font-mono text-xs text-mist-200">{engine.defaultModel || sttModel}</dd>
          </div>
          <div className="flex justify-between gap-4 border-b border-white/5 pb-2">
            <dt className="text-mist-400">Device / compute</dt>
            <dd className="font-mono text-xs text-mist-200">
              {engine.device} · {engine.computeType}
            </dd>
          </div>
          <div className="flex justify-between gap-4 border-b border-white/5 pb-2">
            <dt className="text-mist-400">Models loaded in memory</dt>
            <dd className="font-mono text-xs text-mist-200">{engine.loadedModels.join(", ") || "none yet"}</dd>
          </div>
          <div className="flex justify-between gap-4 border-b border-white/5 pb-2">
            <dt className="text-mist-400">Queue length</dt>
            <dd className="font-mono text-xs text-mist-200">{engine.queueLength}</dd>
          </div>
          <div className="flex justify-between gap-4 border-b border-white/5 pb-2">
            <dt className="text-mist-400">Status</dt>
            <dd className="text-xs text-mist-200">{engine.ok ? "Ready" : engine.error || "Not reachable"}</dd>
          </div>
        </dl>
      </section>

      <section className="card p-5 sm:p-6">
        <h2 className="text-base font-semibold text-white">Optional: local LLM summaries (Ollama)</h2>
        <p className="mt-2 text-sm leading-relaxed text-mist-300">
          By default summaries come from the built-in extractive summariser, which needs nothing extra. If you install{" "}
          <a
            href="https://ollama.com"
            target="_blank"
            rel="noreferrer"
            className="text-violet-400 underline decoration-violet-400/40 underline-offset-2 hover:text-violet-300"
          >
            Ollama
          </a>{" "}
          and pull a model (for example <code className="rounded bg-white/10 px-1.5 py-0.5 text-xs">ollama pull {ollamaModel}</code>),
          HarkLite will automatically ask it for richer, abstractive summaries and fall back to the built-in one if it is
          unavailable.
        </p>
        <dl className="mt-4 grid gap-x-8 gap-y-3 text-sm sm:grid-cols-2">
          <div className="flex justify-between gap-4 border-b border-white/5 pb-2">
            <dt className="text-mist-400">Ollama URL</dt>
            <dd className="font-mono text-xs text-mist-200">{ollamaUrl}</dd>
          </div>
          <div className="flex justify-between gap-4 border-b border-white/5 pb-2">
            <dt className="text-mist-400">Ollama model</dt>
            <dd className="font-mono text-xs text-mist-200">{ollamaModel}</dd>
          </div>
        </dl>
        <pre className="mt-4 overflow-x-auto rounded-xl bg-ink-950/70 p-3.5 text-xs leading-relaxed text-mist-300">
{`# optional: pull a small local LLM once, then restart HarkLite
ollama pull ${ollamaModel}`}
        </pre>
      </section>

      <section className="card p-5 sm:p-6">
        <h2 className="text-base font-semibold text-white">Environment variables</h2>
        <div className="mt-3 overflow-x-auto">
          <table className="w-full text-left text-sm">
            <thead className="text-xs uppercase tracking-wider text-mist-400">
              <tr>
                <th className="pb-2 pr-4 font-semibold">Variable</th>
                <th className="pb-2 pr-4 font-semibold">Default</th>
                <th className="pb-2 font-semibold">Purpose</th>
              </tr>
            </thead>
            <tbody className="text-mist-200">
              {[
                ["HARKLITE_ENGINE_URL", "http://127.0.0.1:8178", "Where the Python Whisper engine listens"],
                ["HARKLITE_DATA_DIR", "./data", "Folder for the SQLite database"],
                ["HARKLITE_STT_MODEL", "base", "Default Whisper model for the engine"],
                ["HARKLITE_STT_DEVICE", "cpu", "cpu, cuda or auto (use cuda if you have an NVIDIA GPU)"],
                ["HARKLITE_STT_COMPUTE", "int8 (cpu)", "int8, float16, float32"],
                ["OLLAMA_URL / OLLAMA_MODEL", "http://127.0.0.1:11434 / llama3.2", "Optional local LLM for summaries"],
              ].map(([k, v, d]) => (
                <tr key={k} className="border-t border-white/5">
                  <td className="py-2 pr-4 font-mono text-xs text-teal-400">{k}</td>
                  <td className="py-2 pr-4 font-mono text-xs text-mist-300">{v}</td>
                  <td className="py-2 text-xs text-mist-300">{d}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
    </div>
  );
}
