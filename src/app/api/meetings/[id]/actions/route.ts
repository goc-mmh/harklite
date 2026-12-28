import { NextResponse } from "next/server";
import { toggleActionItem } from "@/lib/db";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

type Ctx = { params: Promise<{ id: string }> };

export async function POST(request: Request, ctx: Ctx) {
  const { id } = await ctx.params;
  let body: { actionId?: unknown; done?: unknown };
  try {
    body = (await request.json()) as { actionId?: unknown; done?: unknown };
  } catch {
    return NextResponse.json({ error: "Invalid JSON body" }, { status: 400 });
  }
  if (typeof body.actionId !== "string" || typeof body.done !== "boolean") {
    return NextResponse.json({ error: "actionId (string) and done (boolean) are required" }, { status: 400 });
  }
  const meeting = toggleActionItem(id, body.actionId, body.done);
  if (!meeting) return NextResponse.json({ error: "Meeting or action item not found" }, { status: 404 });
  return NextResponse.json({ meeting });
}
