import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { afterAll, beforeAll, describe, expect, it } from "vitest";

const TMP = mkdtempSync(path.join(tmpdir(), "harklite-test-"));
process.env.HARKLITE_DATA_DIR = TMP;

type RouteModule<T extends string> = Record<T, (req: Request, ctx?: unknown) => Promise<Response>>;

let meetingsRoute: RouteModule<"GET" | "POST">;
let meetingRoute: RouteModule<"GET" | "PATCH" | "DELETE">;
let actionsRoute: RouteModule<"POST">;
let exportRoute: RouteModule<"GET">;
let summarizeRoute: RouteModule<"POST">;

beforeAll(async () => {
  meetingsRoute = (await import("@/app/api/meetings/route")) as unknown as RouteModule<"GET" | "POST">;
  meetingRoute = (await import("@/app/api/meetings/[id]/route")) as unknown as RouteModule<"GET" | "PATCH" | "DELETE">;
  actionsRoute = (await import("@/app/api/meetings/[id]/actions/route")) as unknown as RouteModule<"POST">;
  exportRoute = (await import("@/app/api/meetings/[id]/export/route")) as unknown as RouteModule<"GET">;
  summarizeRoute = (await import("@/app/api/meetings/[id]/summarize/route")) as unknown as RouteModule<"POST">;
});

afterAll(() => {
  rmSync(TMP, { recursive: true, force: true });
});

const jsonRequest = (url: string, method: string, body: unknown) =>
  new Request(url, { method, headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });

const ctx = (id: string) => ({ params: Promise.resolve({ id }) });

describe("meetings API flow", () => {
  let meetingId = "";

  it("rejects invalid JSON and empty payloads", async () => {
    const bad = await meetingsRoute.POST(new Request("http://x/api/meetings", { method: "POST", body: "{" }));
    expect(bad.status).toBe(400);
    const empty = await meetingsRoute.POST(jsonRequest("http://x/api/meetings", "POST", { transcript: "  " }));
    expect(empty.status).toBe(400);
  });

  it("creates a meeting with a locally generated summary", async () => {
    const res = await meetingsRoute.POST(
      jsonRequest("http://x/api/meetings", "POST", {
        title: "Weekly sync",
        transcript:
          "We reviewed the roadmap and the team is happy. Priya will send the pricing deck to sales by Friday. We decided to launch the beta next week. Should we invite support?",
        segments: [
          { start: 0, end: 5, text: "We reviewed the roadmap and the team is happy." },
          { start: 5, end: 12, text: "Priya will send the pricing deck to sales by Friday." },
        ],
        durationSec: 12,
        model: "base.en",
        language: "en",
        engine: "local",
      }),
    );
    expect(res.status).toBe(201);
    const body = (await res.json()) as { meeting: { id: string; analysis: { actionItems: unknown[]; overview: string } } };
    meetingId = body.meeting.id;
    expect(meetingId).toBeTruthy();
    expect(body.meeting.analysis.overview.length).toBeGreaterThan(10);
    expect(body.meeting.analysis.actionItems.length).toBeGreaterThanOrEqual(1);
  });

  it("lists and fetches the meeting", async () => {
    const list = await meetingsRoute.GET(new Request("http://x/api/meetings"));
    const listBody = (await list.json()) as { items: Array<{ id: string; excerpt: string }>; total: number };
    expect(listBody.total).toBe(1);
    expect(listBody.items[0].id).toBe(meetingId);
    expect(listBody.items[0].excerpt.length).toBeGreaterThan(0);

    const found = await meetingsRoute.GET(new Request("http://x/api/meetings?q=priya"));
    expect(((await found.json()) as { items: unknown[] }).items).toHaveLength(1);

    const missing = await meetingsRoute.GET(new Request("http://x/api/meetings?q=zzzz"));
    expect(((await missing.json()) as { items: unknown[] }).items).toHaveLength(0);

    const one = await meetingRoute.GET(new Request("http://x/api/meetings/" + meetingId), ctx(meetingId));
    expect(one.status).toBe(200);
  });

  it("returns 404 for unknown ids", async () => {
    const res = await meetingRoute.GET(new Request("http://x"), ctx("nope"));
    expect(res.status).toBe(404);
    const del = await meetingRoute.DELETE(new Request("http://x", { method: "DELETE" }), ctx("nope"));
    expect(del.status).toBe(404);
  });

  it("patches title and notes", async () => {
    const res = await meetingRoute.PATCH(
      jsonRequest("http://x", "PATCH", { title: "Renamed sync", notes: "Follow up Monday" }),
      ctx(meetingId),
    );
    expect(res.status).toBe(200);
    const body = (await res.json()) as { meeting: { title: string; notes: string; analysis: { title: string } } };
    expect(body.meeting.title).toBe("Renamed sync");
    expect(body.meeting.notes).toBe("Follow up Monday");

    const bad = await meetingRoute.PATCH(jsonRequest("http://x", "PATCH", { nothing: true }), ctx(meetingId));
    expect(bad.status).toBe(400);
  });

  it("toggles an action item and keeps done state on re-summarise", async () => {
    const getRes = await meetingRoute.GET(new Request("http://x"), ctx(meetingId));
    const { meeting } = (await getRes.json()) as {
      meeting: { analysis: { actionItems: Array<{ id: string; text: string }> } };
    };
    const first = meeting.analysis.actionItems[0];

    const toggled = await actionsRoute.POST(
      jsonRequest("http://x", "POST", { actionId: first.id, done: true }),
      ctx(meetingId),
    );
    expect(toggled.status).toBe(200);
    const tBody = (await toggled.json()) as { meeting: { analysis: { actionItems: Array<{ id: string; done: boolean }> } } };
    expect(tBody.meeting.analysis.actionItems.find((a) => a.id === first.id)?.done).toBe(true);

    const invalid = await actionsRoute.POST(jsonRequest("http://x", "POST", { actionId: 1 }), ctx(meetingId));
    expect(invalid.status).toBe(400);

    const re = await summarizeRoute.POST(jsonRequest("http://x", "POST", { engine: "local" }), ctx(meetingId));
    expect(re.status).toBe(200);
    const reBody = (await re.json()) as { meeting: { analysis: { actionItems: Array<{ text: string; done: boolean }> } } };
    const same = reBody.meeting.analysis.actionItems.find((a) => a.text === first.text);
    expect(same?.done).toBe(true);
  });

  it("exports srt, vtt, md, txt and json", async () => {
    const srt = await exportRoute.GET(new Request("http://x?format=srt"), ctx(meetingId));
    expect(srt.status).toBe(200);
    expect(srt.headers.get("Content-Type")).toContain("subrip");
    expect(srt.headers.get("Content-Disposition")).toContain("renamed-sync.srt");
    const srtText = await srt.text();
    expect(srtText).toContain("-->");
    expect(srtText).toContain("Priya");

    for (const format of ["vtt", "md", "txt", "json"]) {
      const res = await exportRoute.GET(new Request(`http://x?format=${format}`), ctx(meetingId));
      expect(res.status).toBe(200);
      const text = await res.text();
      expect(text.length).toBeGreaterThan(10);
      if (format === "vtt") expect(text.startsWith("WEBVTT")).toBe(true);
      if (format === "json") expect(JSON.parse(text).id).toBe(meetingId);
    }

    const fallback = await exportRoute.GET(new Request("http://x?format=exe"), ctx(meetingId));
    expect(fallback.headers.get("Content-Disposition")).toContain(".md");
  });

  it("deletes the meeting", async () => {
    const res = await meetingRoute.DELETE(new Request("http://x", { method: "DELETE" }), ctx(meetingId));
    expect(res.status).toBe(200);
    const gone = await meetingRoute.GET(new Request("http://x"), ctx(meetingId));
    expect(gone.status).toBe(404);
  });
});
