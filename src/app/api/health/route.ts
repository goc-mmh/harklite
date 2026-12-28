import { NextResponse } from "next/server";
import { engineHealth } from "@/lib/engine";
import { meetingStats } from "@/lib/db";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

export async function GET() {
  const engine = await engineHealth();
  return NextResponse.json({
    ok: true,
    app: "HarkLite 1.0.0",
    engine,
    engineUrl: process.env.HARKLITE_ENGINE_URL || "http://127.0.0.1:8178",
    ollama: {
      url: process.env.OLLAMA_URL || "http://127.0.0.1:11434",
      model: process.env.OLLAMA_MODEL || "llama3.2",
    },
    stats: meetingStats(),
  });
}
