import { useEffect, useState } from "react";
import { CheckCheck } from "lucide-react";
import { api, markWatchStateStale, type MediaType, type PlaybackProgress } from "../../api";
import { playbackMinutesLeft } from "../../pages/shelf";
import type { ShowToast } from "../../hooks/useToast";

/**
 * Where the TV or the desktop app stopped part-way through this title (#1119):
 * a film's own resume point, or a series' most recently paused episode, which
 * is stored under the series id.
 *
 * Its own request, fetched after the panel opens and never waited on: a
 * failure, like no resume point, is no line at all.
 */
export function usePanelResumePoint(imdbId: string, type: MediaType) {
  // Held with the title it belongs to, so a hop to another title shows nothing
  // until that title's own answer is in, without clearing state in the effect.
  const [found, setFound] = useState<{ key: string; point: PlaybackProgress | null } | null>(null);
  const key = `${type}:${imdbId}`;
  useEffect(() => {
    const controller = new AbortController();
    const load =
      type === "movie"
        ? api.getPlaybackFor(imdbId, undefined, controller.signal).then((r) => r.playback)
        : api
            .getPlayback(controller.signal)
            // Newest first, as the API sorts them.
            .then((r) => r.playback.find((p) => p.type === "episode" && p.imdbId === imdbId) ?? null);
    load.then(
      (point) => {
        if (!controller.signal.aborted) setFound({ key, point });
      },
      () => undefined
    );
    return () => controller.abort();
  }, [key, imdbId, type]);
  return {
    point: found?.key === key ? found.point : null,
    clear: () => setFound({ key, point: null }),
  };
}

/** "Paused at S2 E3 · 42 min left", or "42% watched" when the player sent only a percentage. */
export function resumePointLabel(point: PlaybackProgress): string {
  const minutes = playbackMinutesLeft(point);
  const left = minutes !== null ? `${minutes} min left` : `${Math.round(point.progress)}% watched`;
  return point.type === "episode" && point.season != null && point.episode != null
    ? `Paused at S${point.season} E${point.episode} · ${left}`
    : left;
}

export function ResumePointLine({
  point,
  onFinished,
  onShowToast,
}: {
  point: PlaybackProgress;
  /** After the watch is logged and the resume point removed. */
  onFinished: () => void;
  onShowToast: ShowToast;
}) {
  const [busy, setBusy] = useState(false);
  const percent = Math.min(Math.max(point.progress, 0), 100);

  const markFinished = async () => {
    setBusy(true);
    try {
      const watchedAt = new Date().toISOString();
      if (point.type === "movie") {
        await api.logWatch({ type: "movie", imdbId: point.imdbId, watchedAt });
      } else {
        await api.logWatch({
          type: "episode",
          imdbId: point.imdbId,
          seriesImdbId: point.imdbId,
          season: point.season ?? undefined,
          episode: point.episode ?? undefined,
          watchedAt,
        });
      }
      await api.deletePlayback(point.id);
      markWatchStateStale();
      onShowToast("Marked as finished", "success");
      onFinished();
    } catch {
      onShowToast("Couldn't mark it as finished", "error");
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="mt-3 flex items-center gap-3 lg:max-w-md" data-testid="resume-point">
      <div className="min-w-0 flex-1">
        <p className="text-footnote font-medium" style={{ color: "var(--text-dim)" }}>
          {resumePointLabel(point)}
        </p>
        <div
          className="mt-1.5 h-1 overflow-hidden rounded-full"
          style={{ background: "var(--surface-strong)" }}
          role="progressbar"
          aria-label="Watched so far"
          aria-valuemin={0}
          aria-valuemax={100}
          aria-valuenow={Math.round(percent)}
        >
          <div className="h-full rounded-full" style={{ width: `${percent}%`, background: "var(--accent)" }} />
        </div>
      </div>
      <button
        type="button"
        onClick={() => void markFinished()}
        disabled={busy}
        className="btn-secondary flex-none rounded-xl px-3 py-1.5 text-footnote"
      >
        <CheckCheck aria-hidden="true" className="h-3.5 w-3.5" />
        Mark as finished
      </button>
    </div>
  );
}
