import { NextResponse } from "next/server";
import { createMeeting, listMeetings, updateMeeting } from "@/lib/db";
import { summarizeTranscript } from "@/lib/summarize";
import { parseNewMeeting, ValidationError } from "@/lib/validate";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

export async function GET(request: Request) {
  const q = new URL(request.url).searchParams.get("q")?.trim().toLowerCase() ?? "";
  const all = listMeetings();
  const items = q
    ? all.filter(
        (m) =>
          m.title.toLowerCase().includes(q) ||
          m.excerpt.toLowerCase().includes(q) ||
          m.tags.some((t) => t.includes(q)),
      )
    : all;
  return NextResponse.json({ items, total: all.length });
}

export async function POST(request: Request) {
  let body: unknown;
  try {
    body = await request.json();
  } catch {
    return NextResponse.json({ error: "Invalid JSON body" }, { status: 400 });
  }
  try {
    const input = parseNewMeeting(body);
    const meeting = createMeeting({
      title: input.title,
      durationSec: input.durationSec,
      language: input.language,
      model: input.model,
      source: input.source,
      fileName: input.fileName,
      transcript: input.transcript,
      segments: input.segments,
    });

    if (input.summarize) {
      const analysis = await summarizeTranscript(input.transcript, input.segments, {
        title: input.title,
        engine: input.engine,
      });
      const updated = updateMeeting(meeting.id, {
        analysis,
        title: input.title || analysis.title,
      });
      return NextResponse.json({ meeting: updated ?? meeting }, { status: 201 });
    }
    return NextResponse.json({ meeting }, { status: 201 });
  } catch (err) {
    if (err instanceof ValidationError) {
      return NextResponse.json({ error: err.message }, { status: 400 });
    }
    return NextResponse.json({ error: "Could not save meeting" }, { status: 500 });
  }
}
