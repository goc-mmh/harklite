import { LibraryView } from "@/components/LibraryView";
import { listMeetings } from "@/lib/db";

export const dynamic = "force-dynamic";

export default function LibraryPage() {
  const items = listMeetings();
  return <LibraryView initialItems={items} />;
}
