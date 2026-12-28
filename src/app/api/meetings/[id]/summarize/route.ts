import { NextResponse } from "next/server";
import { getMeeting, updateMeeting } from "@/lib/db";
import { summarizeTranscript } from "@/lib/summarize";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

type Ctx = { params: Promise<{ id: string }> };

export async function POST(request: Request, ctx: Ctx) {
  const { id } = await ctx.params;
  const meeting = getMeeting(id);
  if (!meeting) return NextResponse.json({ error: "Meeting not found" }, { status: 404 });
  if (!meeting.transcript.trim() && meeting.segments.length === 0) {
    return NextResponse.json({ error: "Transcript is empty" }, { status: 400 });
  }

  let engine: "local" | "ollama" | "auto" = "auto";
  try {
    const body = (await request.json()) as { engine?: string };
    if (body.engine === "local" || body.engine === "ollama" || body.engine === "auto") {
      engine = body.engine;
    }
  } catch {
    /* empty body is fine */
  }

  const analysis = await summarizeTranscript(meeting.transcript, meeting.segments, {
    title: meeting.title === "Untitled recording" ? undefined : meeting.title,
    engine,
  });
  const keepDone = new Map(meeting.analysis?.actionItems.map((a) => [a.text, a.done]) ?? []);
  analysis.actionItems = analysis.actionItems.map((a) => ({
    ...a,
    done: keepDone.get(a.text) ?? false,
  }));
  const updated = updateMeeting(id, { analysis });
  return NextResponse.json({ meeting: updated });
}
