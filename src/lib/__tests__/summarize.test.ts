import { describe, expect, it } from "vitest";
import { summarizeLocal } from "@/lib/summarize";
import type { Segment } from "@/lib/types";

const TRANSCRIPT = `Okay everyone, thanks for joining the weekly product sync. We reviewed the onboarding drop-off numbers and they improved from forty percent to twenty-eight percent after the new checklist shipped. Priya will send the updated pricing deck to the sales team by Friday. We decided to launch the beta on the fifteenth of next month. Should we invite the support leads to the next review? The design team needs to prepare the empty states for the library page. Overall this was a very productive meeting and the team is happy with the progress.`;

const SEGMENTS: Segment[] = [
  { start: 0, end: 12.5, text: "Okay everyone, thanks for joining the weekly product sync." },
  { start: 12.5, end: 25, text: "We reviewed the onboarding drop-off numbers and they improved from forty percent to twenty-eight percent after the new checklist shipped." },
];

describe("summarizeLocal", () => {
  it("extracts a non-empty overview and key points", () => {
    const result = summarizeLocal(TRANSCRIPT, SEGMENTS);
    expect(result.overview.length).toBeGreaterThan(20);
    expect(result.keyPoints.length).toBeGreaterThan(0);
    expect(result.keyPoints.length).toBeLessThanOrEqual(8);
    expect(result.generator).toBe("local");
  });

  it("detects action items with owners and due dates", () => {
    const result = summarizeLocal(TRANSCRIPT, SEGMENTS);
    expect(result.actionItems.length).toBeGreaterThanOrEqual(2);
    const send = result.actionItems.find((a) => /pricing deck/i.test(a.text));
    expect(send).toBeDefined();
    expect(send?.owner).toBe("Priya");
    expect(send?.due).toContain("friday");
    const prep = result.actionItems.find((a) => /empty states/i.test(a.text));
    expect(prep).toBeDefined();
  });

  it("detects decisions and open questions", () => {
    const result = summarizeLocal(TRANSCRIPT, SEGMENTS);
    expect(result.decisions.some((d) => /decided to launch the beta/i.test(d))).toBe(true);
    expect(result.questions.some((q) => /support leads/i.test(q))).toBe(true);
    expect(result.actionItems.some((a) => /\?$/.test(a.text))).toBe(false);
  });

  it("counts words and finds repeated topics", () => {
    const result = summarizeLocal(TRANSCRIPT, SEGMENTS);
    expect(result.wordCount).toBeGreaterThan(60);
    expect(result.topics.length).toBeGreaterThan(0);
    expect(result.topics.some((t) => t.weight >= 2)).toBe(true);
  });

  it("handles empty transcripts without throwing", () => {
    const result = summarizeLocal("", []);
    expect(result.overview).toMatch(/no speech/i);
    expect(result.keyPoints).toEqual([]);
    expect(result.actionItems).toEqual([]);
    expect(result.wordCount).toBe(0);
  });

  it("keeps a user-supplied title", () => {
    const result = summarizeLocal(TRANSCRIPT, SEGMENTS, { title: "Weekly product sync" });
    expect(result.title).toBe("Weekly product sync");
  });
});
