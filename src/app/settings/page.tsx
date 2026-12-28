import { SettingsView } from "@/components/SettingsView";
import { engineHealth } from "@/lib/engine";
import { meetingStats } from "@/lib/db";

export const dynamic = "force-dynamic";

export default async function SettingsPage() {
  const engine = await engineHealth();
  const stats = meetingStats();
  return (
    <SettingsView
      initialEngine={engine}
      initialStats={stats}
      engineUrl={process.env.HARKLITE_ENGINE_URL || "http://127.0.0.1:8178"}
      ollamaUrl={process.env.OLLAMA_URL || "http://127.0.0.1:11434"}
      ollamaModel={process.env.OLLAMA_MODEL || "llama3.2"}
      sttModel={process.env.HARKLITE_STT_MODEL || "base"}
    />
  );
}
