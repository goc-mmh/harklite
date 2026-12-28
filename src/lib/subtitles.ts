import type { Meeting, MeetingAnalysis, Segment } from "./types";

/** Format seconds as SRT/VTT timestamp: HH:MM:SS,mmm (SRT) or HH:MM:SS.mmm (VTT). */
export function fmtSubtitleTime(totalSeconds: number, msSeparator: "," | "." = ","): string {
  const clamped = Math.max(0, Number.isFinite(totalSeconds) ? totalSeconds : 0);
  const totalMs = Math.round(clamped * 1000);
  const ms = totalMs % 1000;
  const totalSec = Math.floor(totalMs / 1000);
  const s = totalSec % 60;
  const m = Math.floor(totalSec / 60) % 60;
  const h = Math.floor(totalSec / 3600);
  const pad = (n: number, width = 2) => String(n).padStart(width, "0");
  return `${pad(h)}:${pad(m)}:${pad(s)}${msSeparator}${pad(ms, 3)}`;
}

function cleanSegmentText(text: string): string {
  return text.replace(/\s+/g, " ").trim();
}

export function toSrt(segments: Segment[]): string {
  return segments
    .map((seg, index) => {
      const start = fmtSubtitleTime(seg.start, ",");
      const end = fmtSubtitleTime(Math.max(seg.end, seg.start + 0.4), ",");
      return `${index + 1}\n${start} --> ${end}\n${cleanSegmentText(seg.text)}\n`;
    })
    .join("\n")
    .trimEnd()
    .concat("\n");
}

export function toVtt(segments: Segment[]): string {
  const body = segments
    .map((seg) => {
      const start = fmtSubtitleTime(seg.start, ".");
      const end = fmtSubtitleTime(Math.max(seg.end, seg.start + 0.4), ".");
      return `${start} --> ${end}\n${cleanSegmentText(seg.text)}\n`;
    })
    .join("\n");
  return `WEBVTT\n\n${body}`.trimEnd().concat("\n");
}

export function toPlainText(segments: Segment[], transcript: string): string {
  if (segments.length === 0) return transcript.trim() + "\n";
  return segments.map((s) => cleanSegmentText(s.text)).join("\n") + "\n";
}

export function toMarkdown(meeting: Meeting): string {
  const a: MeetingAnalysis | null = meeting.analysis;
  const lines: string[] = [];
  lines.push(`# ${meeting.title || "Untitled meeting"}`, "");
  const meta: string[] = [];
  if (meeting.createdAt) meta.push(`Date: ${new Date(meeting.createdAt).toISOString().slice(0, 10)}`);
  if (meeting.durationSec > 0) meta.push(`Duration: ${formatDuration(meeting.durationSec)}`);
  if (meeting.language) meta.push(`Language: ${meeting.language}`);
  meta.push(`Words: ${a?.wordCount ?? 0}`);
  lines.push(meta.join(" · "), "");

  if (a) {
    if (a.overview) lines.push("## Overview", "", a.overview, "");
    if (a.keyPoints.length) {
      lines.push("## Key points", "");
      a.keyPoints.forEach((p) => lines.push(`- ${p}`));
      lines.push("");
    }
    if (a.actionItems.length) {
      lines.push("## Action items", "");
      a.actionItems.forEach((item) => {
        const extras = [item.owner ? `owner: ${item.owner}` : "", item.due ? `due: ${item.due}` : ""]
          .filter(Boolean)
          .join(", ");
        lines.push(`- [${item.done ? "x" : " "}] ${item.text}${extras ? ` (${extras})` : ""}`);
      });
      lines.push("");
    }
    if (a.decisions.length) {
      lines.push("## Decisions", "");
      a.decisions.forEach((d) => lines.push(`- ${d}`));
      lines.push("");
    }
    if (a.questions.length) {
      lines.push("## Open questions", "");
      a.questions.forEach((q) => lines.push(`- ${q}`));
      lines.push("");
    }
    if (a.topics.length) {
      lines.push("## Topics", "", a.topics.map((t) => `\`${t.label}\``).join(" "), "");
    }
  }

  if (meeting.notes.trim()) lines.push("## Notes", "", meeting.notes.trim(), "");
  lines.push("## Transcript", "");
  if (meeting.segments.length) {
    meeting.segments.forEach((s) => {
      lines.push(`**[${formatClock(s.start)}]** ${cleanSegmentText(s.text)}`, "");
    });
  } else {
    lines.push(meeting.transcript.trim(), "");
  }
  return lines.join("\n").trimEnd() + "\n";
}

function formatClock(totalSeconds: number): string {
  const s = Math.max(0, Math.floor(totalSeconds));
  const m = Math.floor(s / 60);
  const sec = s % 60;
  return `${String(m).padStart(2, "0")}:${String(sec).padStart(2, "0")}`;
}

function formatDuration(totalSeconds: number): string {
  const s = Math.max(0, Math.round(totalSeconds));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const sec = s % 60;
  if (h > 0) return `${h}h ${m}m`;
  if (m > 0) return `${m}m ${sec}s`;
  return `${sec}s`;
}

export type ExportFormat = "srt" | "vtt" | "md" | "txt" | "json";

export function buildExport(
  meeting: Meeting,
  format: ExportFormat,
): { body: string; contentType: string; extension: string } {
  switch (format) {
    case "srt":
      return { body: toSrt(meeting.segments), contentType: "application/x-subrip; charset=utf-8", extension: "srt" };
    case "vtt":
      return { body: toVtt(meeting.segments), contentType: "text/vtt; charset=utf-8", extension: "vtt" };
    case "md":
      return { body: toMarkdown(meeting), contentType: "text/markdown; charset=utf-8", extension: "md" };
    case "json":
      return { body: JSON.stringify(meeting, null, 2) + "\n", contentType: "application/json; charset=utf-8", extension: "json" };
    case "txt":
    default:
      return { body: toPlainText(meeting.segments, meeting.transcript), contentType: "text/plain; charset=utf-8", extension: "txt" };
  }
}

export function slugifyFilename(title: string, fallback = "meeting"): string {
  const slug = title
    .normalize("NFKD")
    .replace(/[^\w\s-]/g, "")
    .trim()
    .replace(/\s+/g, "-")
    .replace(/-+/g, "-")
    .toLowerCase()
    .slice(0, 60);
  return slug || fallback;
}
