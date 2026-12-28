import { NextResponse } from "next/server";
import { submitTranscription } from "@/lib/engine";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

const MAX_BYTES = 500 * 1024 * 1024;

export async function POST(request: Request) {
  let form: FormData;
  try {
    form = await request.formData();
  } catch {
    return NextResponse.json({ error: "Expected multipart form data" }, { status: 400 });
  }
  const file = form.get("file");
  if (!(file instanceof File) || file.size === 0) {
    return NextResponse.json({ error: "Audio file is required" }, { status: 400 });
  }
  if (file.size > MAX_BYTES) {
    return NextResponse.json({ error: "File is larger than 500 MB" }, { status: 413 });
  }
  const model = String(form.get("model") ?? "").trim();
  const language = String(form.get("language") ?? "").trim();

  try {
    const job = await submitTranscription(file, file.name || "audio", model, language);
    return NextResponse.json(job, { status: 202 });
  } catch (err) {
    return NextResponse.json(
      {
        error:
          err instanceof Error
            ? `Transcription engine unavailable: ${err.message}`
            : "Transcription engine unavailable",
      },
      { status: 503 },
    );
  }
}
