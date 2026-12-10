import { useEffect, useState } from "react";
import { Link } from "react-router";
import { AlertCircle, ChevronRight } from "lucide-react";
import { DotSpinner } from "../DotSpinner";
import { api, type HomeRow } from "../../api";
import { useTvProfile } from "./TvProfileContext";
import { errorMessage } from "./reorder";

/** How many rows the preview lists before "and N more". */
const PREVIEW_ROWS = 8;

/**
 * A profile's Home rows as the TV lays them out, loaded once per profile:
 * null until they arrive, with `error` set when they can't be read.
 */
export function useHomeRows(profileId: string | null) {
  const [rows, setRows] = useState<HomeRow[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!profileId) return;
    let cancelled = false;
    api.getHomeLayout(profileId).then(
      (layout) => {
        if (!cancelled) setRows(layout.rows);
      },
      (err: unknown) => {
        if (!cancelled) setError(errorMessage(err, "Couldn't load the Home rows."));
      }
    );
    return () => {
      cancelled = true;
    };
  }, [profileId]);

  return { rows, error };
}

/**
 * The first rows of a profile's Home screen on the TV, in order, read-only:
 * enough to see what a new device opens on, with the way to Home rows for
 * changing it.
 */
export function HomeRowsPreview() {
  const { profile } = useTvProfile();
  const profileId = profile?.id ?? null;
  const { rows, error } = useHomeRows(profileId);

  if (!profileId) {
    return (
      <p className="text-sm" style={{ color: "var(--text-dim)" }}>
        Choose a profile to see its Home rows.
      </p>
    );
  }

  const shown = (rows ?? []).filter((row) => !row.hidden);
  const hiddenCount = (rows ?? []).length - shown.length;

  return (
    <div className="space-y-3">
      {error ? (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {error}
        </p>
      ) : rows === null ? (
        <p className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
          <DotSpinner size={16} /> Loading the Home rows…
        </p>
      ) : shown.length === 0 ? (
        <p className="text-sm" style={{ color: "var(--text-dim)" }}>
          No rows yet: they come from the addons' catalogs and your lists, so add an addon in Sources first.
        </p>
      ) : (
        <ol className="space-y-1.5" aria-label="Home rows, top to bottom">
          {shown.slice(0, PREVIEW_ROWS).map((row, index) => (
            <li
              key={row.key}
              className="flex items-center gap-3 rounded-lg border px-3 py-2 text-sm"
              style={{ borderColor: "var(--border)", background: "var(--bg-1)", color: "var(--text)" }}
            >
              <span className="w-5 flex-none text-right text-xs tabular-nums" style={{ color: "var(--text-mute)" }} aria-hidden="true">
                {index + 1}
              </span>
              <span className="min-w-0 flex-1 truncate">{row.title}</span>
              {row.addonName && (
                <span className="hidden flex-none truncate text-xs sm:inline" style={{ color: "var(--text-mute)" }}>
                  {row.addonName}
                </span>
              )}
            </li>
          ))}
        </ol>
      )}
      {rows !== null && (shown.length > PREVIEW_ROWS || hiddenCount > 0) && (
        <p className="text-xs" style={{ color: "var(--text-mute)" }}>
          {[
            shown.length > PREVIEW_ROWS ? `and ${shown.length - PREVIEW_ROWS} more` : null,
            hiddenCount > 0 ? `${hiddenCount} hidden` : null,
          ]
            .filter(Boolean)
            .join(" · ")}
        </p>
      )}
      <Link
        to="/tv?section=tv-home"
        className="inline-flex items-center gap-1 rounded-lg py-1 text-sm font-medium text-accent-text focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
      >
        Reorder or hide rows <ChevronRight size={16} />
      </Link>
    </div>
  );
}
