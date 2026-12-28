import { describe, expect, it } from "vitest";
import { buildExport, fmtSubtitleTime, slugifyFilename, toSrt, toVtt } from "@/lib/subtitles";
import { countWords, fmtClock } from "@/lib/format";
import type { Meeting } from "@/lib/types";

const SEGMENTS = [
  { start: 0, end: 2.5, text: "Hello everyone." },
  { start: 62.25, end: 65, text: "  Second   line\n  here. " },
];

const MEETING: Meeting = {
  id: "m1",
  title: "Q4 Planning / Sync",
  createdAt: "2026-12-27T10:00:00.000Z",
  updatedAt: "2026-12-27T10:00:00.000Z",
  durationSec: 125,
  language: "en",
  model: "base",
  source: "upload",
  fileName: "q4.mp3",
  transcript: "Hello everyone. Second line here.",
  segments: SEGMENTS,
  analysis: {
    title: "Q4 Planning",
    overview: "Short overview.",
    keyPoints: ["Point one"],
    actionItems: [{ id: "a1", text: "Send deck", owner: "Priya", due: "friday", done: false }],
    decisions: ["Launch beta"],
    questions: ["Who owns support?"],
    topics: [{ label: "planning", weight: 2 }],
    sentiment: "positive",
    wordCount: 6,
    generator: "local",
    generatedAt: "2026-12-27T10:01:00.000Z",
  },
  notes: "My note",
  tags: ["q4"],
};

describe("subtitle formatting", () => {
  it("formats SRT and VTT timestamps", () => {
    expect(fmtSubtitleTime(0, ",")).toBe("00:00:00,000");
    expect(fmtSubtitleTime(62.25, ",")).toBe("00:01:02,250");
    expect(fmtSubtitleTime(3661.5, ".")).toBe("01:01:01.500");
    expect(fmtSubtitleTime(-3, ",")).toBe("00:00:00,000");
  });

  it("builds numbered SRT blocks with normalized text", () => {
    const srt = toSrt(SEGMENTS);
    expect(srt).toContain("1\n00:00:00,000 --> 00:00:02,500\nHello everyone.");
    expect(srt).toContain("2\n00:01:02,250 --> 00:01:05,000\nSecond line here.");
    expect(srt.trimEnd().split("\n\n")).toHaveLength(2);
  });

  it("builds a WEBVTT file", () => {
    const vtt = toVtt(SEGMENTS);
    expect(vtt.startsWith("WEBVTT\n\n")).toBe(true);
    expect(vtt).toContain("00:01:02.250 --> 00:01:05.000");
  });

  it("builds markdown, text and json exports", () => {
    const md = buildExport(MEETING, "md");
    expect(md.extension).toBe("md");
    expect(md.body).toContain("# Q4 Planning / Sync");
    expect(md.body).toContain("- [ ] Send deck (owner: Priya, due: friday)");
    expect(md.body).toContain("**[01:02]** Second line here.");
    expect(md.body).toContain("My note");

    const txt = buildExport(MEETING, "txt");
    expect(txt.body).toBe("Hello everyone.\nSecond line here.\n");

    const json = buildExport(MEETING, "json");
    expect(JSON.parse(json.body).id).toBe("m1");
  });

  it("slugifies file names safely", () => {
    expect(slugifyFilename("Q4 Planning / Sync")).toBe("q4-planning-sync");
    expect(slugifyFilename("!!!")).toBe("meeting");
  });
});

describe("format helpers", () => {
  it("formats clocks and counts words", () => {
    expect(fmtClock(65)).toBe("1:05");
    expect(fmtClock(3725)).toBe("1:02:05");
    expect(countWords("Hello, world! यह हिंदी है")).toBe(5);
  });
});
