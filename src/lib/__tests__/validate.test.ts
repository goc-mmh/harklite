import { describe, expect, it } from "vitest";
import { parseExportFormat, parseMeetingPatch, parseNewMeeting, parseSegments, ValidationError } from "@/lib/validate";

describe("parseNewMeeting", () => {
  it("accepts transcript + segments and normalizes defaults", () => {
    const out = parseNewMeeting({
      transcript: " hello world ",
      segments: [{ start: "0", end: 2, text: " hello " }, { start: 1, end: 2, text: "" }],
      durationSec: 12,
      source: "recording",
      model: "base.en",
      language: "en",
    });
    expect(out.transcript).toBe("hello world");
    expect(out.segments).toEqual([{ start: 0, end: 2, text: "hello" }]);
    expect(out.source).toBe("recording");
    expect(out.summarize).toBe(true);
    expect(out.engine).toBe("auto");
  });

  it("builds transcript from segments when transcript is missing", () => {
    const out = parseNewMeeting({ segments: [{ start: 0, end: 1, text: "Only segments" }] });
    expect(out.transcript).toBe("Only segments");
  });

  it("rejects empty payloads", () => {
    expect(() => parseNewMeeting({})).toThrow(ValidationError);
    expect(() => parseNewMeeting(null)).toThrow(ValidationError);
    expect(() => parseNewMeeting({ transcript: "   " })).toThrow(ValidationError);
  });

  it("clamps bad numbers and unknown enum values", () => {
    const out = parseNewMeeting({ transcript: "x", durationSec: -5, source: "hack", engine: "gpt" });
    expect(out.durationSec).toBe(0);
    expect(out.source).toBe("upload");
    expect(out.engine).toBe("auto");
  });
});

describe("parseSegments", () => {
  it("drops malformed items and orders end >= start", () => {
    const segs = parseSegments([{ start: 5, end: 2, text: "a" }, { text: "no times" }, "nope", null]);
    expect(segs).toEqual([{ start: 5, end: 5, text: "a" }]);
    expect(parseSegments("not an array")).toEqual([]);
  });
});

describe("parseMeetingPatch", () => {
  it("keeps only editable fields and cleans tags", () => {
    const patch = parseMeetingPatch({ title: " New ", notes: "n", tags: [" Q4 ", "q4", 3, ""], id: "hack" });
    expect(patch).toEqual({ title: "New", notes: "n", tags: ["q4", "q4"] });
    expect("id" in patch).toBe(false);
  });

  it("throws when nothing editable is supplied", () => {
    expect(() => parseMeetingPatch({ id: "x" })).toThrow(ValidationError);
  });
});

describe("parseExportFormat", () => {
  it("whitelists formats", () => {
    expect(parseExportFormat("srt")).toBe("srt");
    expect(parseExportFormat("exe")).toBe("md");
    expect(parseExportFormat(null)).toBe("md");
  });
});
