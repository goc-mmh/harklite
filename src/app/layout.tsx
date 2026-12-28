import type { Metadata } from "next";
import "./globals.css";
import { AppShell } from "@/components/AppShell";

export const metadata: Metadata = {
  title: "HarkLite — unlimited local meeting notes",
  description:
    "Self-hosted, unlimited transcription and meeting summaries that run entirely on your own machine. No accounts, no API keys, no per-minute limits.",
};

export default function RootLayout({ children }: LayoutProps<"/">) {
  return (
    <html lang="en" className="h-full">
      <body className="min-h-full">
        <AppShell>{children}</AppShell>
      </body>
    </html>
  );
}
