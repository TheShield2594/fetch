import { userMessage } from "../../utils/userMessage";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { ExternalLink, Star } from "lucide-react";
import { api, ApiError, type MediaType, type RatingType } from "../../api";
import { ImdbLogo, RtLogo, McIcon, TmdbLogo } from "./RatingLogos";
import { StarPicker } from "../StarPicker";
import { STARS_MAX, formatStars } from "../../utils/rating";
import type { ShowToast } from "../../hooks/useToast";
import { KICKER } from "../typography";
import { useMediaQuery } from "../../hooks/useMediaQuery";

/**
 * The TMDB link, as the last entry of the ratings row.
 *
 * It was a row of its own under the ratings, holding one small link. IMDb is
 * deliberately absent from it: the IMDb score in the row is its own link, so
 * the mark appears once, on the number it belongs to.
 */
export function TmdbLink({
  tmdbId, type,
}: {
  tmdbId: number | null | undefined;
  type: MediaType;
}) {
  if (tmdbId == null) return null;
  return (
    <a
      href={`https://www.themoviedb.org/${type === "movie" ? "movie" : "tv"}/${tmdbId}`}
      target="_blank"
      rel="noopener noreferrer"
      className="flex items-center gap-1 rounded-md py-0.5 text-xs transition-opacity hover:opacity-80"
      style={{ color: "var(--text-dim)" }}
      aria-label="View on TMDB"
    >
      <TmdbLogo />
      <ExternalLink className="h-3 w-3" />
    </a>
  );
}

export function ExternalRatings({
  imdbId, imdbRating, rtScore, mcScore, tmdbId, type, loading = false,
}: {
  /** For the TMDB link that closes the row. */
  tmdbId: number | null | undefined;
  type: MediaType;
  /** Makes the IMDb score its own link — see the note on `TmdbLink`. */
  imdbId: string;
  imdbRating: number | null | undefined;
  rtScore: number | null | undefined;
  mcScore: number | null | undefined;
  /** True while the detail bundle that may enrich these scores is in flight. */
  loading?: boolean;
}) {
  if (imdbRating == null && rtScore == null && mcScore == null) {
    // Scores often arrive with the detail bundle rather than on the item
    // itself; hold the row's space instead of springing it open mid-read.
    if (!loading) {
      // No scores, but still a way out to the title's TMDB page.
      if (tmdbId == null) return null;
      return (
        <div>
          <h3 className={`mb-2 ${KICKER}`} style={{ color: "var(--text-mute)" }}>Ratings</h3>
          <TmdbLink tmdbId={tmdbId} type={type} />
        </div>
      );
    }
    return (
      <div>
        <h3 className={`mb-2 ${KICKER}`} style={{ color: "var(--text-mute)" }}>Ratings</h3>
        <div className="flex flex-wrap items-center gap-4">
          {[1, 2, 3].map((i) => (
            <div key={i} className="skeleton h-5 w-16 rounded" />
          ))}
        </div>
      </div>
    );
  }
  return (
    <div>
      <h3 className={`mb-2 ${KICKER}`} style={{ color: "var(--text-mute)" }}>Ratings</h3>
      <div className="flex flex-wrap items-center gap-4">
        {imdbRating != null && (
          <a
            href={`https://www.imdb.com/title/${encodeURIComponent(imdbId)}/`}
            target="_blank"
            rel="noopener noreferrer"
            className="flex items-center gap-1.5 rounded-md transition-opacity hover:opacity-80"
            aria-label={`IMDb rating ${imdbRating.toFixed(1)} out of 10 — view on IMDb`}
          >
            <ImdbLogo />
            <span className="text-sm font-semibold" style={{ color: "var(--text)" }}>{imdbRating.toFixed(1)}</span>
            <span className="text-xs" style={{ color: "var(--text-mute)" }}>/10</span>
            <ExternalLink className="h-3 w-3" style={{ color: "var(--text-mute)" }} />
          </a>
        )}
        {rtScore != null && (
          <div className="flex items-center gap-1.5">
            <RtLogo score={rtScore} />
            {/* The tomato already says fresh or rotten; the number stays
                neutral, so a review score never borrows the colours that mean
                "working" and "broken". */}
            <span className="text-sm font-semibold" style={{ color: "var(--text)" }}>{rtScore}%</span>
          </div>
        )}
        {mcScore != null && (
          <div className="flex items-center gap-1.5">
            <McIcon score={mcScore} />
            <span className="text-sm font-semibold" style={{ color: "var(--text)" }}>{mcScore}</span>
            <span className="text-xs" style={{ color: "var(--text-mute)" }}>/100</span>
          </div>
        )}
        <TmdbLink tmdbId={tmdbId} type={type} />
      </div>
    </div>
  );
}

export function StarRating({
  imdbId, type, season, episode, onError, onToast, subject,
}: {
  imdbId: string;
  type: RatingType;
  /** Required for `season` and `episode` ratings; ignored otherwise. */
  season?: number;
  episode?: number;
  onError?: (message: string) => void;
  /**
   * Says what was saved, with Undo, as rating from a card does: the stars
   * alone changing was the only sign a rating had been kept.
   */
  onToast?: ShowToast | undefined;
  /** The title, for that message. */
  subject?: string | undefined;
}) {
  const [userRating, setUserRating] = useState<number | null>(null);
  const [saving, setSaving] = useState(false);
  const [loaded, setLoaded] = useState(false);
  const [loadError, setLoadError] = useState<string | null>(null);

  const target = useMemo(() => ({ season, episode }), [season, episode]);

  // What this control is currently about. A cancelled flag can't carry a
  // request across a change of subject: the next effect resets it before the
  // previous request lands, so the old answer arrives looking current and
  // writes another title's rating into these stars. Comparing identities
  // instead means a reply is only ever applied to the thing it was asked about.
  const identity = `${type}:${imdbId}:${season ?? ""}:${episode ?? ""}`;
  const identityRef = useRef(identity);
  identityRef.current = identity;
  const isCurrent = (requested: string) => identityRef.current === requested;

  const load = useCallback(async () => {
    const requested = `${type}:${imdbId}:${season ?? ""}:${episode ?? ""}`;
    try {
      const res = await api.getRating(type, imdbId, target);
      // `{ rating: null }` is "not rated yet", as a 404 is.
      if (isCurrent(requested)) setUserRating(res.rating?.rating ?? null);
    } catch (err) {
      if (isCurrent(requested)) {
        // A title you haven't rated is the common case, not a failure.
        if (err instanceof ApiError && err.status === 404) setUserRating(null);
        else setLoadError(userMessage(err, "Couldn't load your rating."));
      }
    } finally {
      if (isCurrent(requested)) setLoaded(true);
    }
  }, [type, imdbId, season, episode, target]);

  useEffect(() => {
    setUserRating(null); setLoaded(false); setLoadError(null);
    void load();
  }, [load]);

  const handleRate = async (rating: number) => {
    if (saving) return;
    const requested = identity;
    setSaving(true);
    try {
      const previous = userRating;
      // Undo puts back exactly what was there: the old rating, or none.
      const undo = () => {
        const back = previous === null ? api.deleteRating(type, imdbId, target) : api.setRating(imdbId, type, previous, target);
        void back
          .then(() => { if (isCurrent(requested)) setUserRating(previous); })
          .catch((err: unknown) => onError?.(userMessage(err, "Couldn't undo the rating.")));
      };
      if (userRating === rating) {
        await api.deleteRating(type, imdbId, target);
        if (isCurrent(requested)) setUserRating(null);
        onToast?.(subject ? `Removed your rating of ${subject}` : "Rating removed", "info", { action: { label: "Undo", onAction: undo } });
      } else {
        const res = await api.setRating(imdbId, type, rating, target);
        // `{ rating: null }` is "not rated yet", as a 404 is.
        if (isCurrent(requested)) setUserRating(res.rating?.rating ?? null);
        const stars = `${formatStars(rating)} out of ${STARS_MAX}`;
        onToast?.(subject ? `Rated ${subject} ${stars}` : `Rated ${stars}`, "success", { action: { label: "Undo", onAction: undo } });
      }
    } catch (err) {
      if (isCurrent(requested)) onError?.(userMessage(err, "Failed to save rating"));
    } finally {
      // Unconditional: if the panel moved on mid-save, the control still has to
      // come back to life for whatever it is showing now.
      setSaving(false);
    }
  };

  const retryLoadRating = useCallback(() => {
    setLoadError(null); setLoaded(false);
    void load();
  }, [load]);

  // The hint names the gesture the reader has: a phone taps.
  const coarse = useMediaQuery("(pointer: coarse)");

  if (!loaded) return <div className="skeleton h-8 w-40 rounded-lg" />;

  return (
    <div>
      <h3 className={`mb-2 flex items-center gap-2 ${KICKER}`} style={{ color: "var(--text-mute)" }}>
        <Star className="h-3.5 w-3.5" /> Your rating <span className="font-normal">(out of {STARS_MAX})</span>
      </h3>
      <StarPicker value={userRating} onRate={(value) => void handleRate(value)} disabled={saving} />
      {userRating !== null && (
        <p className="mt-1 text-2xs" style={{ color: "var(--text-mute)" }}>
          {coarse ? "Tap" : "Click"} your current rating again to remove it.
        </p>
      )}
      {loadError && (
        <p role="alert" className="mt-1 flex items-center gap-2 text-xs text-danger">
          {loadError}
          <button type="button" onClick={retryLoadRating} className="underline underline-offset-2 hover:no-underline">Retry</button>
        </p>
      )}
    </div>
  );
}
