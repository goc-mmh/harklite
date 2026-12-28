import { countWords } from "./format";
import type { ActionItem, MeetingAnalysis, Segment, Sentiment, Topic } from "./types";

/**
 * HarkLite summariser.
 *
 * Two modes, both free and unlimited:
 *  1. `local`  — deterministic extractive summariser that runs in-process
 *                (TextRank-style sentence ranking + heuristic action/decision
 *                extraction). Zero dependencies, zero cost.
 *  2. `ollama` — optional: if a local Ollama server is reachable, ask it for a
 *                richer abstractive summary and fall back to `local` on error.
 */

const STOPWORDS = new Set(
  `a an the and or but if then than so because as at by for from in into of off on onto out over per to up via with within without is are was were be been being am do does did done doing have has had having i me my we our us you your he him his she her it its they them their this that these those there here what which who whom whose when where why how all any both each few more most other some such no nor not only own same too very can will just should now would could may might must shall about after again against before below between during above under until while also get got go going done make made take took say said says one two three thing things really actually okay ok yeah yes well mean know think want need like let lets guys today meeting discuss discussed talk talked look looks next first second last new good great right sure want going to gonna kind sort lot bit maybe probably perhaps thing stuff` .split(/\s+/),
);

const ACTION_PATTERNS: Array<{ re: RegExp; label: string }> = [
  { re: /\b(i|we|you|he|she|they|someone|everyone|let'?s|let us)\s+(will|shall|'ll|are going to|need to|have to|gotta|must|should)\b/i, label: "will" },
  { re: /\b(action item|action point|to-?do|follow[- ]up on|take care of|take ownership|own this|assigned to|assign(ed)?\s+\w+)\b/i, label: "action" },
  { re: /\b(need|needs|needed)\s+to\b/i, label: "needs" },
  { re: /\b(please|kindly)\s+\w+/i, label: "please" },
  { re: /\bby\s+(monday|tuesday|wednesday|thursday|friday|saturday|sunday|tomorrow|tonight|end of (the )?(day|week|month)|eow|eod|next week|next month|friday\b)/i, label: "due" },
  { re: /\b(send|share|prepare|schedule|book|email|call|review|update|fix|finish|complete|create|draft|submit|check|confirm|follow up|reach out|set up|follow up)\b/i, label: "verb" },
  { re: /^\s*(we|i)\s+(need to|must|will|should|have to|are going to|be going to)\b/i, label: "commit" },
];

const DECISION_PATTERNS = [
  /\b(we|i)'?ve?\s+(decided|agreed|chosen|concluded|settled)\b/i,
  /\b(decided|agreed|concluded|approved|finali[sz]ed|confirmed|signed off|opted for)\b/i,
  /\b(we'?ll (go with|use|proceed with|ship|launch))\b/i,
  /\b(the (plan|decision|final answer) is)\b/i,
];

const POSITIVE_WORDS = new Set(
  "good great excellent amazing awesome love happy thanks thank glad excited nice perfect welcome win success successful improvement improved benefit benefits strong progress awesome cool helpful confident positive support supported works".split(" "),
);
const NEGATIVE_WORDS = new Set(
  "bad worse worst problem problems issue issues bug bugs broken fail failed failure error errors blocked blocker delay delayed risk risky concern concerns worried confusing unhappy angry difficult hard painful crash crash dropped lost lose losing sorry unfortunately can't cannot won't didn't doesn't isn't".split(" "),
);

const TOPIC_STOP = new Set([...STOPWORDS]);

function splitSentences(text: string): string[] {
  const norm = text.replace(/\s+/g, " ").trim();
  if (!norm) return [];
  // Split on sentence-ending punctuation, keeping the punctuation attached.
  const raw = norm.split(/(?<=[.!?…])\s+(?=[A-Z0-9"'(“])|(?<=[.!?…])\s*$/);
  const out: string[] = [];
  for (const piece of raw) {
    const s = piece.trim();
    if (!s) continue;
    // Break up huge run-on sentences (Whisper often emits one long segment).
    if (s.length > 240) {
      const parts = s.split(/(?<=[,;:])\s+(?=(?:and|but|so|because|then|which|i|we|you|they|he|she|it|the|this|that|there)\b)/i);
      let buf = "";
      for (const p of parts) {
        if ((buf + " " + p).trim().length > 220 && buf) {
          out.push(buf.trim());
          buf = p;
        } else {
          buf = buf ? `${buf} ${p}` : p;
        }
      }
      if (buf.trim()) out.push(buf.trim());
    } else {
      out.push(s);
    }
  }
  return out;
}

function tokenize(sentence: string): string[] {
  return sentence
    .toLowerCase()
    .replace(/[^a-z0-9\u0900-\u097F\s'-]/g, " ")
    .split(/\s+/)
    .map((w) => w.replace(/^[-']+|[-']+$/g, ""))
    .filter((w) => w.length > 1 && !STOPWORDS.has(w));
}

/** Frequency-based extractive ranking with position and cue-phrase boosts. */
function rankSentences(sentences: string[], topK: number): string[] {
  if (sentences.length <= topK) return [...sentences];
  const freq = new Map<string, number>();
  for (const s of sentences) for (const w of tokenize(s)) freq.set(w, (freq.get(w) ?? 0) + 1);
  const maxFreq = Math.max(1, ...freq.values());

  const scored = sentences.map((s, i) => {
    const words = tokenize(s);
    let score = 0;
    for (const w of words) score += (freq.get(w) ?? 0) / maxFreq;
    score = words.length ? score / Math.sqrt(words.length) : 0;
    if (i === 0) score *= 1.25; // opening line usually carries context
    if (/\b(summary|summarize|overview|key (point|takeaway)|in short|to sum up|bottom line)\b/i.test(s)) score *= 1.4;
    if (/\b(decided|action item|deadline|next step|we agreed)\b/i.test(s)) score *= 1.3;
    if (s.length < 25) score *= 0.5;
    return { s, i, score };
  });

  scored.sort((a, b) => b.score - a.score);
  return scored
    .slice(0, topK)
    .sort((a, b) => a.i - b.i)
    .map((x) => x.s);
}

function extractTopics(sentences: string[], count = 6): Topic[] {
  const freq = new Map<string, number>();
  const bigrams = new Map<string, number>();
  for (const s of sentences) {
    const words = tokenize(s);
    for (let i = 0; i < words.length; i++) {
      const w = words[i];
      if (w.length >= 3 && !TOPIC_STOP.has(w)) freq.set(w, (freq.get(w) ?? 0) + 1);
      if (i + 1 < words.length) {
        const b = `${w} ${words[i + 1]}`;
        if (w.length >= 3 && words[i + 1].length >= 3) bigrams.set(b, (bigrams.get(b) ?? 0) + 1);
      }
    }
  }
  const scored: Topic[] = [];
  for (const [label, weight] of bigrams) {
    if (weight >= 2) scored.push({ label, weight: weight * 1.6 });
  }
  for (const [label, weight] of freq) {
    if (weight >= 2) scored.push({ label, weight });
  }
  scored.sort((a, b) => b.weight - a.weight || a.label.localeCompare(b.label));
  const chosen: Topic[] = [];
  for (const t of scored) {
    if (chosen.length >= count) break;
    if (chosen.some((c) => c.label.includes(t.label) || t.label.includes(c.label))) continue;
    chosen.push({ label: t.label, weight: Math.round(t.weight * 10) / 10 });
  }
  return chosen;
}

function detectSentiment(text: string): Sentiment {
  const words = text.toLowerCase().match(/[a-z']+/g) ?? [];
  let pos = 0;
  let neg = 0;
  for (const w of words) {
    if (POSITIVE_WORDS.has(w)) pos++;
    if (NEGATIVE_WORDS.has(w)) neg++;
  }
  const total = pos + neg;
  if (total === 0) return "neutral";
  const ratio = pos / total;
  if (ratio >= 0.62) return "positive";
  if (ratio <= 0.38) return "negative";
  return "neutral";
}

const WEEKDAYS = "monday|tuesday|wednesday|thursday|friday|saturday|sunday";

function extractDue(sentence: string): string | null {
  const patterns: RegExp[] = [
    new RegExp(`\\bby\\s+((?:next\\s+|this\\s+)?(?:${WEEKDAYS}))\\b`, "i"),
    /\bby\s+(tomorrow|tonight|end of (?:the )?(?:day|week|month)|eod|eow)\b/i,
    /\bby\s+(\d{1,2}(?:st|nd|rd|th)?\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*)\b/i,
    /\b(?:due|deadline|before)\s+(tomorrow|next week|next month|friday|monday)\b/i,
    /\b(next week|next month|tomorrow)\b/i,
  ];
  for (const re of patterns) {
    const m = sentence.match(re);
    if (m) return m[1].replace(/\s+/g, " ").trim().toLowerCase();
  }
  return null;
}

const OWNER_NAMES = /\b([A-Z][a-z]{2,})\s+(will|is going to|can|should|needs? to|has to|shall)\b/;

function extractOwner(sentence: string): string | null {
  const named = sentence.match(OWNER_NAMES);
  if (named && !["The", "This", "That", "We", "They", "It", "There"].includes(named[1])) {
    return named[1];
  }
  const assigned = sentence.match(/\b(?:assigned to|owner[:\s]+|for)\s+([A-Z][a-z]{2,})\b/);
  if (assigned) return assigned[1];
  return null;
}

function looksLikeAction(sentence: string): boolean {
  if (/\?$/.test(sentence.trim())) return false;
  if (sentence.split(/\s+/).length < 4) return false;
  let hits = 0;
  for (const { re } of ACTION_PATTERNS) if (re.test(sentence)) hits++;
  // Strong single cues
  if (/\b(action item|action point|to-?do|follow[- ]?up)\b/i.test(sentence)) return true;
  return hits >= 1 && /\b(need|needs|will|shall|should|must|have to|going to|gonna|assign|please|by|tomorrow|next week|send|share|prepare|schedule|review|update|fix|finish|complete|follow up|reach out|set up)\b/i.test(sentence);
}

function looksLikeDecision(sentence: string): boolean {
  return DECISION_PATTERNS.some((re) => re.test(sentence)) && sentence.split(/\s+/).length >= 4;
}

function looksLikeQuestion(sentence: string): boolean {
  return /\?$/.test(sentence.trim()) && sentence.trim().length > 8;
}

function cleanupSentence(s: string): string {
  return s.replace(/\s+/g, " ").replace(/^[\s,;:-]+/, "").trim();
}

export type SummarizeOptions = {
  title?: string;
  maxKeyPoints?: number;
  actionItems?: ActionItem[];
};

export function summarizeLocal(
  transcript: string,
  segments: Segment[] = [],
  options: SummarizeOptions = {},
): MeetingAnalysis {
  const source = transcript.trim() || segments.map((s) => s.text).join(" ").trim();
  const sentences = splitSentences(source).map(cleanupSentence).filter((s) => s.length > 2);
  const maxKeyPoints = options.maxKeyPoints ?? Math.min(8, Math.max(3, Math.ceil(sentences.length / 4)));

  const keyPoints = sentences.length
    ? rankSentences(sentences, maxKeyPoints)
    : [];

  let overview: string;
  if (sentences.length === 0) {
    overview = "No speech was detected in this recording.";
  } else if (sentences.length <= 3) {
    overview = sentences.join(" ");
  } else {
    const lead = sentences[0];
    const ranked = rankSentences(sentences.slice(1), Math.min(2, Math.max(1, Math.floor(sentences.length / 6))));
    overview = [lead, ...ranked].join(" ").replace(/\s+/g, " ").slice(0, 620).trim();
    if (!/[.!?…]$/.test(overview)) overview += "…";
  }

  const seen = new Set<string>();
  const actionItems: ActionItem[] = [];
  const decisions: string[] = [];
  const questions: string[] = [];

  for (const raw of sentences) {
    const s = cleanupSentence(raw);
    const key = s.toLowerCase().replace(/[^a-z0-9]+/g, " ").trim();
    if (!key || seen.has(key)) continue;

    if (looksLikeDecision(s) && decisions.length < 6) {
      decisions.push(s);
      seen.add(key);
    }
    if (looksLikeAction(s) && actionItems.length < 10) {
      actionItems.push({
        id: `a${actionItems.length + 1}`,
        text: s.length > 220 ? s.slice(0, 217).trimEnd() + "…" : s,
        owner: extractOwner(s),
        due: extractDue(s),
        done: false,
      });
      seen.add(key);
    }
    if (looksLikeQuestion(s) && questions.length < 6) {
      questions.push(s);
      seen.add(key);
    }
  }

  const words = countWords(source);
  const inferredTitle = options.title?.trim() || inferTitle(keyPoints, sentences);

  return {
    title: inferredTitle,
    overview,
    keyPoints,
    actionItems: options.actionItems ?? actionItems,
    decisions,
    questions,
    topics: extractTopics(sentences.length ? sentences : [source]),
    sentiment: detectSentiment(source),
    wordCount: words,
    generator: "local",
    generatedAt: new Date().toISOString(),
  };
}

function inferTitle(keyPoints: string[], sentences: string[]): string {
  const first = keyPoints[0] ?? sentences[0] ?? "";
  const words = first.replace(/[^\w\s'-]/g, " ").split(/\s+/).filter(Boolean).slice(0, 8);
  if (!words.length) return "Untitled recording";
  const title = words.join(" ").replace(/^(and|so|but|well|okay|ok|yeah|um|uh)\s+/i, "");
  return title.charAt(0).toUpperCase() + title.slice(1);
}

const OLLAMA_SYSTEM_PROMPT = `You summarise meeting transcripts. Reply with ONLY valid JSON matching this shape:
{"overview": string, "keyPoints": string[], "actionItems": [{"text": string, "owner": string|null, "due": string|null}], "decisions": string[], "questions": string[], "topics": string[]}
Rules: write in the same language as the transcript; never invent facts, owners or dates that are not in the transcript; keep overview to 3-4 sentences.`;

/** Optional Ollama call (local LLM server, e.g. `ollama run llama3.2`). */
async function summarizeOllama(
  transcript: string,
  base: MeetingAnalysis,
  url: string,
  model: string,
  timeoutMs = 90_000,
): Promise<MeetingAnalysis | null> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(`${url.replace(/\/$/, "")}/api/generate`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        model,
        system: OLLAMA_SYSTEM_PROMPT,
        prompt: `Transcript (truncate-safe, first 24000 chars):\n${transcript.slice(0, 24000)}`,
        stream: false,
        format: "json",
        options: { temperature: 0.2 },
      }),
      signal: controller.signal,
    });
    if (!res.ok) return null;
    const data = (await res.json()) as { response?: string };
    const parsed = JSON.parse(data.response ?? "{}") as {
      overview?: string;
      keyPoints?: string[];
      actionItems?: Array<{ text?: string; owner?: string | null; due?: string | null }>;
      decisions?: string[];
      questions?: string[];
      topics?: string[];
    };
    if (!parsed.overview || !Array.isArray(parsed.keyPoints)) return null;
    const items: ActionItem[] = (parsed.actionItems ?? [])
      .filter((x) => typeof x?.text === "string" && x.text.trim())
      .map((x, i) => ({
        id: `o${i + 1}`,
        text: String(x.text).trim(),
        owner: x.owner ? String(x.owner).trim() : null,
        due: x.due ? String(x.due).trim() : null,
        done: false,
      }));
    return {
      ...base,
      overview: parsed.overview.trim(),
      keyPoints: parsed.keyPoints.map((p) => String(p)).filter((p) => p.trim()).slice(0, 10),
      actionItems: items.length ? items : base.actionItems,
      decisions: (parsed.decisions ?? []).map(String).filter((d) => d.trim()).slice(0, 6),
      questions: (parsed.questions ?? []).map(String).filter((q) => q.trim()).slice(0, 6),
      topics: (parsed.topics ?? []).map((label) => ({ label: String(label), weight: 1 })).slice(0, 8),
      generator: "ollama",
      generatedAt: new Date().toISOString(),
    };
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

export type SummarizeEngine = "local" | "ollama" | "auto";

export async function summarizeTranscript(
  transcript: string,
  segments: Segment[] = [],
  options: SummarizeOptions & { engine?: SummarizeEngine; ollamaUrl?: string; ollamaModel?: string } = {},
): Promise<MeetingAnalysis> {
  const base = summarizeLocal(transcript, segments, options);
  const engine = options.engine ?? "auto";
  if (engine === "local" || !transcript.trim()) return base;
  const url = options.ollamaUrl || process.env.OLLAMA_URL || "http://127.0.0.1:11434";
  const model = options.ollamaModel || process.env.OLLAMA_MODEL || "llama3.2";
  const enhanced = await summarizeOllama(transcript, base, url, model);
  return enhanced ?? base;
}
