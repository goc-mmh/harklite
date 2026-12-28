import { NextResponse } from "next/server";
import { getMeeting } from "@/lib/db";
import { buildExport, slugifyFilename } from "@/lib/subtitles";
import { parseExportFormat } from "@/lib/validate";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

type Ctx = { params: Promise<{ id: string }> };

export async function GET(request: Request, ctx: Ctx) {
  const { id } = await ctx.params;
  const meeting = getMeeting(id);
  if (!meeting) return NextResponse.json({ error: "Meeting not found" }, { status: 404 });
  const format = parseExportFormat(new URL(request.url).searchParams.get("format"));
  const { body, contentType, extension } = buildExport(meeting, format);
  const filename = `${slugifyFilename(meeting.title)}.${extension}`;
  return new Response(body, {
    status: 200,
    headers: {
      "Content-Type": contentType,
      "Content-Disposition": `attachment; filename="${filename}"`,
      "Cache-Control": "no-store",
    },
  });
}
