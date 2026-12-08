import { Film, Tv } from "lucide-react";
import type { ScrobbleSession } from "../../api";
import { KICKER } from "../typography";

/** ", S2E5" for an episode with both numbers, otherwise nothing. */
const episodeOf = (session: ScrobbleSession) =>
  session.type === "episode" && session.season != null && session.episode != null
    ? `, S${session.season}E${session.episode}`
    : "";

/** What a media server says is playing right now — a live Plex/Jellyfin scrobble. */
export function NowPlayingList({
  sessions,
  onOpen,
}: {
  sessions: ScrobbleSession[];
  /** Opens the title panel for the film, or the show an episode belongs to (#1110). */
  onOpen: (session: ScrobbleSession) => void;
}) {
  if (sessions.length === 0) return null;
  return (
    <section className="space-y-2">
      {/* h2, not h3: this is a top-level Discover section, and the only
          heading above it is the sr-only h1. The KICKER class is what makes
          it look like a kicker — the level says where it sits. */}
      <h2 className={`flex items-center gap-2 ${KICKER}`} style={{ color: "var(--text-mute)" }}>
        <span className="relative flex h-2 w-2">
          <span className="animate-ping absolute inline-flex h-full w-full rounded-full bg-success opacity-75" />
          <span className="relative inline-flex rounded-full h-2 w-2 bg-success" />
        </span>
        Playing now
      </h2>
      <div className="space-y-2">
        {sessions.map((session) => (
          // A button, so the row opens its title from a click or the keyboard.
          // Spans throughout: a button holds phrasing content only.
          <button
            key={session.id}
            type="button"
            onClick={() => onOpen(session)}
            aria-label={`Open details for ${session.name ?? session.imdbId}${episodeOf(session)}, ${session.status}`}
            className="glass-row flex w-full items-center gap-3 rounded-xl bg-[var(--bg-1)] p-3 text-left transition-colors hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
            style={{ border: "1px solid var(--border)" }}
          >
            <span
              className="flex h-12 w-12 flex-none items-center justify-center overflow-hidden rounded-lg"
              style={{ background: "var(--surface-strong)" }}
            >
              {session.poster ? (
                <img src={session.poster} alt="" className="h-full w-full object-cover" loading="lazy" />
              ) : session.type === "movie" ? (
                <Film className="h-5 w-5" style={{ color: "var(--text-mute)" }} />
              ) : (
                <Tv className="h-5 w-5" style={{ color: "var(--text-mute)" }} />
              )}
            </span>
            <span className="block min-w-0 flex-1">
              <span className="block truncate text-sm font-medium" style={{ color: "var(--text)" }}>
                {session.name ?? session.imdbId}
                {session.type === "episode" && session.season != null && session.episode != null && (
                  <span style={{ color: "var(--text-mute)" }}>
                    {" "}S{session.season}E{session.episode}
                  </span>
                )}
              </span>
              <span className="mt-1.5 block h-1.5 w-full overflow-hidden rounded-full" style={{ background: "var(--surface-strong)" }}>
                <span
                  className={`block h-full rounded-full ${session.status === "paused" ? "bg-warning" : "bg-success"}`}
                  style={{ width: `${Math.round(session.progress)}%` }}
                />
              </span>
            </span>
            <span className="meta-row flex-none" style={{ color: "var(--text-mute)" }}>
              {session.status}
            </span>
          </button>
        ))}
      </div>
    </section>
  );
}
