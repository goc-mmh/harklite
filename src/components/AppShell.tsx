"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import type { ReactNode } from "react";
import { LibraryIcon, MicIcon, SettingsIcon, WaveIcon } from "./icons";

const NAV = [
  { href: "/", label: "Studio", icon: MicIcon, match: (p: string) => p === "/" || p.startsWith("/meetings/") },
  { href: "/library", label: "Library", icon: LibraryIcon, match: (p: string) => p.startsWith("/library") },
  { href: "/settings", label: "Settings", icon: SettingsIcon, match: (p: string) => p.startsWith("/settings") },
];

export function AppShell({ children }: { children: ReactNode }) {
  const pathname = usePathname() ?? "/";

  return (
    <div className="mx-auto flex min-h-screen w-full max-w-[1440px] flex-col lg:flex-row">
      <aside className="sticky top-0 z-30 flex items-center justify-between gap-4 border-b border-white/8 bg-ink-950/80 px-4 py-3 backdrop-blur-xl lg:h-screen lg:w-64 lg:flex-col lg:items-stretch lg:justify-start lg:border-r lg:border-b-0 lg:px-5 lg:py-6">
        <Link href="/" className="flex items-center gap-2.5 focus-visible:outline-2 focus-visible:outline-violet-400 rounded-lg">
          <span className="grid size-9 place-items-center rounded-xl bg-linear-to-br from-violet-500 to-violet-600 text-white shadow-[0_10px_24px_-10px_rgba(124,108,242,0.9)]">
            <WaveIcon width={20} height={20} />
          </span>
          <span className="leading-tight">
            <span className="block text-[15px] font-semibold tracking-tight text-white">HarkLite</span>
            <span className="block text-[11px] text-mist-400">local · unlimited</span>
          </span>
        </Link>

        <nav aria-label="Primary" className="hidden lg:mt-8 lg:flex lg:flex-col lg:gap-1">
          {NAV.map(({ href, label, icon: Icon, match }) => {
            const active = match(pathname);
            return (
              <Link
                key={href}
                href={href}
                aria-current={active ? "page" : undefined}
                className={`flex items-center gap-3 rounded-xl px-3 py-2.5 text-sm font-medium transition focus-visible:outline-2 focus-visible:outline-violet-400 ${
                  active
                    ? "bg-violet-500/15 text-white ring-1 ring-violet-400/30"
                    : "text-mist-300 hover:bg-white/[0.05] hover:text-white"
                }`}
              >
                <Icon className={active ? "text-violet-400" : "text-mist-400"} />
                {label}
              </Link>
            );
          })}
        </nav>

        <div className="hidden lg:mt-auto lg:block">
          <div className="rounded-xl border border-white/8 bg-white/[0.03] p-3.5 text-xs leading-relaxed text-mist-400">
            <p className="mb-1 font-medium text-mist-200">100% on this machine</p>
            No cloud, no account, no minutes counter. Your audio never leaves your computer.
          </div>
        </div>

        <nav aria-label="Primary mobile" className="flex items-center gap-1 lg:hidden">
          {NAV.map(({ href, label, icon: Icon, match }) => {
            const active = match(pathname);
            return (
              <Link
                key={href}
                href={href}
                aria-label={label}
                aria-current={active ? "page" : undefined}
                className={`grid size-10 place-items-center rounded-xl transition ${
                  active ? "bg-violet-500/20 text-violet-400" : "text-mist-300 hover:bg-white/[0.06]"
                }`}
              >
                <Icon />
              </Link>
            );
          })}
        </nav>
      </aside>

      <main className="min-w-0 flex-1 px-4 pb-16 pt-6 sm:px-6 lg:px-10 lg:pt-9">{children}</main>
    </div>
  );
}
