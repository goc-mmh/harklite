import { notFound } from "next/navigation";
import { MeetingView } from "@/components/MeetingView";
import { getMeeting } from "@/lib/db";

export const dynamic = "force-dynamic";

export default async function MeetingPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const meeting = getMeeting(id);
  if (!meeting) notFound();
  return <MeetingView meeting={meeting} />;
}
