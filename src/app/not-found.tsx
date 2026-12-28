import Link from "next/link";

export default function NotFound() {
  return (
    <div className="card mx-auto mt-16 max-w-md p-8 text-center">
      <p className="text-xs font-semibold uppercase tracking-[0.16em] text-violet-400">404</p>
      <h1 className="mt-2 text-2xl font-semibold text-white">Meeting not found</h1>
      <p className="mt-2 text-sm text-mist-400">It may have been deleted, or the link is wrong.</p>
      <Link href="/library" className="btn btn-primary mt-6">
        Back to library
      </Link>
    </div>
  );
}
