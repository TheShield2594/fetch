import { Check, Loader2, X } from "lucide-react";
import type { CheckIn } from "../../api";
import { KICKER, SECTION_TITLE } from "../typography";
import { Poster } from "../Poster";
import { HERO_BACKDROP_SIZES, HERO_SCRIM } from "./hero";

/** The active check-in, featured at the top of Discover. */
export function NowWatchingHero({
  checkin,
  onCheckout,
  busy = null,
}: {
  checkin: CheckIn;
  /** The check-out in flight, from the caller's useCheckoutBusy: `true` logging, `false` not, `null` none. */
  busy?: boolean | null;
  /**
   * `true` logs the watch on the way out; `false` just ends the check-in.
   * The caller guards it against a second press and reports failures.
   */
  onCheckout: (logWatch: boolean) => void;
}) {
  const cinematic = Boolean(checkin.background);

  const label = (
    <div className="flex items-center gap-2">
      <span className="relative flex h-2 w-2">
        <span className="animate-ping absolute inline-flex h-full w-full rounded-full bg-accent-400 opacity-75" />
        <span className="relative inline-flex rounded-full h-2 w-2 bg-accent-500" />
      </span>
      <span className={`${KICKER} text-accent-text`}>Watching now</span>
    </div>
  );
  const title = (
    // A heading, not a styled paragraph. This is visually the largest thing on
    // Discover and it was invisible to heading navigation — the one
    // element a screen-reader user jumping by heading would most expect to land
    // on was the one they couldn't reach.
    <h2 className={`mt-1 truncate ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>{checkin.name}</h2>
  );
  const episode = checkin.season != null && checkin.episode != null && (
    <p className="mt-1 text-sm" style={{ color: "var(--text-dim)" }}>
      S{String(checkin.season).padStart(2, "0")}:E{String(checkin.episode).padStart(2, "0")}
    </p>
  );
  const actions = (
    <div className="relative z-10 flex flex-none items-center gap-2">
      <button
        type="button"
        onClick={() => onCheckout(true)}
        disabled={busy !== null}
        aria-busy={busy === true}
        className="btn-primary"
      >
        {busy === true ? <Loader2 className="h-4 w-4 animate-spin" aria-hidden /> : <Check className="h-4 w-4" />}
        {busy === true ? "Logging…" : "Finished"}
      </button>
      <button
        type="button"
        onClick={() => onCheckout(false)}
        disabled={busy !== null}
        aria-busy={busy === false}
        className="btn-secondary h-10 w-10 p-0"
        aria-label="Check out without logging"
      >
        {busy === false ? <Loader2 className="h-4 w-4 animate-spin" aria-hidden /> : <X className="h-4 w-4" />}
      </button>
    </div>
  );

  // The cinematic hero: the backdrop fills the card and the text sits in the
  // well the scrim rises from at the bottom — paired with the Continue Watching
  // hero, which is this same treatment on series progress rather than a live
  // check-in. Without a backdrop it stays the flat panel it was: a small poster
  // beside the text.
  if (cinematic) {
    return (
      <section className="relative flex flex-col justify-end overflow-hidden rounded-3xl p-5 sm:p-6" style={{ minHeight: "19rem", border: "1px solid var(--border)" }}>
        {/* The same backdrop treatment as ContinueWatchingHero — see there. */}
        <Poster
          src={checkin.background}
          alt=""
          variant="backdrop"
          eager
          sizes={HERO_BACKDROP_SIZES}
          className="absolute inset-0 h-full w-full"
        />
        <div className="absolute inset-0" style={{ background: HERO_SCRIM }} />
        <div className="relative z-10 min-w-0">
          {label}
          {title}
          {episode}
        </div>
        <div className="mt-4">{actions}</div>
      </section>
    );
  }

  return (
    <section className="relative overflow-hidden rounded-3xl" style={{ minHeight: "13rem", border: "1px solid var(--border)", background: "var(--bg-1)" }}>
      <div className="relative z-10 flex h-full flex-col gap-5 p-6 sm:flex-row sm:items-center">
        {checkin.poster && (
          <div className="h-32 w-[5.5rem] flex-none overflow-hidden rounded-xl" style={{ boxShadow: "0 0 0 1px var(--border), var(--elevation-2)" }}>
            <img src={checkin.poster} alt="" className="h-full w-full object-cover" loading="lazy" />
          </div>
        )}
        <div className="min-w-0 flex-1">
          {label}
          {title}
          {episode}
        </div>
        {actions}
      </div>
    </section>
  );
}
