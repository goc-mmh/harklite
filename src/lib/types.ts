/** Shared domain types for HarkLite. */

export type Segment = {
  start: number;
  end: number;
  text: string;
};

export type ActionItem = {
  id: string;
  text: string;
  owner: string | null;
  due: string | null;
  done: boolean;
};

export type Topic = {
  label: string;
  weight: number;
};

export type Sentiment = "positive" | "neutral" | "negative";

export type MeetingAnalysis = {
  title: string;
  overview: string;
  keyPoints: string[];
  actionItems: ActionItem[];
  decisions: string[];
  questions: string[];
  topics: Topic[];
  sentiment: Sentiment;
  wordCount: number;
  generator: "local" | "ollama";
  generatedAt: string;
};

export type MeetingSource = "upload" | "recording";

export type Meeting = {
  id: string;
  title: string;
  createdAt: string;
  updatedAt: string;
  durationSec: number;
  language: string;
  model: string;
  source: MeetingSource;
  fileName: string | null;
  transcript: string;
  segments: Segment[];
  analysis: MeetingAnalysis | null;
  notes: string;
  tags: string[];
};

export type MeetingSummary = Omit<
  Meeting,
  "segments" | "transcript" | "notes" | "analysis"
> & {
  excerpt: string;
  segmentCount: number;
  wordCount: number;
  actionCount: number;
  sentiment: Sentiment | null;
};

export type EngineJob = {
  id: string;
  status: "queued" | "processing" | "done" | "error";
  stage: string;
  progress: number;
  filename: string;
  sizeBytes: number;
  model: string;
  language: string;
  duration: number;
  segments: Segment[];
  text: string;
  error: string | null;
  elapsed: number;
};

export type EngineHealth = {
  ok: boolean;
  defaultModel: string;
  device: string;
  computeType: string;
  loadedModels: string[];
  queueLength: number;
  error?: string;
};
