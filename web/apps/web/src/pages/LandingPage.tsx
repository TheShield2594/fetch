import { userMessage } from "../utils/userMessage";
import { GITHUB_URL, PRIVACY_URL } from "../utils/projectLinks";
import {
  type FormEvent,
  type KeyboardEvent as ReactKeyboardEvent,
  type ReactNode,
  useCallback,
  useEffect,
  useId,
  useLayoutEffect,
  useRef,
  useState,
} from "react";
import { Pause, Play } from "lucide-react";
import { api, isTotpChallenge, runtimeConfig } from "../api";
import { BrandMark } from "../components/BrandMark";
import { DOT_RADIUS } from "../components/dotMatrix";
import { lockoutEnd, RECOVERY_GUIDE_URL, SecondFactorStep, SignInLockout } from "../components/auth/SignInParts";
import { avatarImageUrl, builtinAvatar } from "../utils/builtinAvatars";
import { clearBootLanding } from "../utils/bootLanding";
import { handOffWithTransition } from "../utils/viewTransition";
import { useReducedMotion } from "../hooks/useMotionPreference";
import { afterSignIn } from "../utils/sharedCopy";
import {
  DotDisplay,
  Dots,
  MosaicCandidate,
  TravellingRing,
  TypedLine,
  useRowEntrance,
} from "./LandingDisplay";

/*
 * The signed-out front page: what a stranger, or a friend whose session ran
 * out, sees at `/`.
 *
 * It is laid out like the TV's Home: a stack of rows, each with a label, and
 * one focus ring that travels across the tiles with the arrow keys as it does
 * with a remote. The first row is the sign-in form, so a friend can sign in
 * without reading anything; a stranger finds out what Fetch is below it.
 *
 * Below the first row the page is one evening in one house, labelled like a
 * TV listings guide: the kids at half six, Play at eight, asleep twenty
 * minutes in, the rest of the episode before bed, the room at midnight. The
 * times and episode agree with the Home screenshot (S2 E5, 38 of 58 minutes
 * left, its clock at 9:47): change them together. Dense rows (pictures, the Play
 * sequence) take turns with quiet ones (a sentence on the dark).
 *
 * Everything on it is true of the product today. It never names where films
 * and shows come from; it never shows a count, a quote or a price.
 */

/** The README's section on running the website, Docker Compose and all. */
export const RUN_YOUR_OWN_URL = `${GITHUB_URL}#the-fetch-website`;
/** Whose films the stills in the TV screenshots are from: CC BY asks for the credit. */
const STILLS_URL = `${GITHUB_URL}/blob/main/docs/third-party/film-stills.md`;
const LICENSE_URL = `${GITHUB_URL}/blob/main/LICENSE`;

/*
 * The Play button's reason line, in the TV's own words: `best_match_decided_by_binge_group`
 * in app/src/main/res/values/strings.xml, after the qualities the button lists.
 */
const REASON_SAME_RELEASE = "Same release as last episode";
const WINNER = "4K · Dolby Vision";
const CANDIDATES = ["1080p · SDR", "4K · HDR10", WINNER, "720p · SDR"] as const;

// ── Dot-matrix glyphs ─────────────────────────────────────────────────────────

/** The padlock on the kids tile, drawn on the same 5×7 grid as the letters. */
const LOCK_ROWS = [".###.", "#...#", "#...#", "#####", "##.##", "##.##", "#####"];
function DotLock({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 5 7" className={className} aria-hidden="true" focusable="false" fill="currentColor">
      {LOCK_ROWS.flatMap((row, y) =>
        [...row].map((cell, x) =>
          cell === "#" ? <circle key={`${x}-${y}`} cx={x + 0.5} cy={y + 0.5} r={DOT_RADIUS} /> : null
        )
      )}
    </svg>
  );
}

function PlayGlyph() {
  return (
    <svg viewBox="0 0 10 10" className="landing-play-glyph" aria-hidden="true" focusable="false" fill="currentColor">
      <path d="M2 1l7 4-7 4z" />
    </svg>
  );
}

// ── Rows and the moving focus ────────────────────────────────────────────────

const ROW = "[data-landing-row]";
const TILE = "[data-tile]";

/**
 * Arrow keys move focus the way a remote does: left and right along a row,
 * up and down between rows, and back up to the tile you left rather than the
 * row's first. Tab still walks every control in order.
 *
 * Inside a text field the left and right arrows move the caret until it
 * reaches the end of what is typed; only then do they leave the field.
 */
function useRowNavigation() {
  const remembered = useRef(new Map<Element, HTMLElement>());

  return useCallback((event: ReactKeyboardEvent<HTMLElement>) => {
    if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
    const { key } = event;
    if (key !== "ArrowLeft" && key !== "ArrowRight" && key !== "ArrowUp" && key !== "ArrowDown") return;
    const current = event.target instanceof HTMLElement ? event.target.closest<HTMLElement>(TILE) : null;
    const row = current?.closest(ROW);
    if (!current || !row) return;

    if (current instanceof HTMLInputElement && (key === "ArrowLeft" || key === "ArrowRight")) {
      const { selectionStart, selectionEnd, value } = current;
      // Password and text fields both report a caret; a field that can't
      // (an unusual type) just keeps its arrows.
      if (selectionStart === null || selectionStart !== selectionEnd) return;
      if (key === "ArrowLeft" && selectionStart > 0) return;
      if (key === "ArrowRight" && selectionStart < value.length) return;
    }

    // Tiles a breakpoint hides (display: none) are skipped.
    const visible = (el: HTMLElement) => (typeof el.checkVisibility === "function" ? el.checkVisibility() : true);
    const tiles = [...row.querySelectorAll<HTMLElement>(TILE)].filter(visible);
    const index = tiles.indexOf(current);
    let next: HTMLElement | undefined;

    if (key === "ArrowLeft") next = tiles[index - 1];
    else if (key === "ArrowRight") next = tiles[index + 1];
    else {
      const root = event.currentTarget;
      const rows = [...root.querySelectorAll(ROW)].filter((r) => r.querySelector(TILE));
      const target = rows[rows.indexOf(row) + (key === "ArrowDown" ? 1 : -1)];
      if (!target) return;
      remembered.current.set(row, current);
      const back = remembered.current.get(target);
      next = back && target.contains(back) && visible(back) ? back : ([...target.querySelectorAll<HTMLElement>(TILE)].find(visible));
    }

    if (!next) return;
    event.preventDefault();
    next.focus({ preventScroll: true });
    next.scrollIntoView?.({ block: "nearest", inline: "nearest" });
  }, []);
}

/**
 * A row's label, like a channel guide's: the time in the evening and what is
 * on, set in small dot-matrix caps. Screen readers hear the words.
 */
function RowLabel({ id, time, children }: { id: string; time?: string | undefined; children: string }) {
  const caps = (text: string) => text.toUpperCase().replace(/[^A-Z0-9 .':]/g, "");
  return (
    <h2 id={id} className="landing-row-label">
      <span className="landing-sr">{[time, children].filter(Boolean).join(". ")}</span>
      {time && <Dots text={caps(time)} className="landing-row-dots landing-row-time" />}
      {children && <Dots text={caps(children)} className="landing-row-dots" />}
    </h2>
  );
}

function Row({
  label,
  time,
  line,
  children,
  className = "",
}: {
  label: string;
  time?: string | undefined;
  line?: ReactNode;
  children?: ReactNode;
  className?: string;
}) {
  const id = useId();
  return (
    <section className={`landing-row ${className}`} aria-labelledby={id} data-landing-row>
      <div className="landing-row-head">
        <RowLabel id={id} time={time}>
          {label}
        </RowLabel>
        {line && <p className="landing-row-line">{line}</p>}
      </div>
      {children}
    </section>
  );
}

/**
 * A quiet row: one sentence on the dark, between two busy ones. The time is
 * its label, so the evening keeps moving.
 */
function QuietRow({ time, children }: { time: string; children: string }) {
  const id = useId();
  return (
    <section className="landing-row landing-row-quiet" aria-labelledby={id}>
      <RowLabel id={id} time={time}>
        {""}
      </RowLabel>
      <p className="landing-quiet-line landing-enter">{children}</p>
    </section>
  );
}

// ── Row 1: sign in ───────────────────────────────────────────────────────────

/**
 * A mailto link for [address], its reserved characters percent-encoded (RFC 6068) so a "?" or
 * "#" in the address can't start the query or fragment; the "@" between its two halves stays.
 */
export function mailtoHref(address: string, subject: string): string {
  const at = address.lastIndexOf("@");
  const local = encodeURIComponent(address.slice(0, at));
  const domain = encodeURIComponent(address.slice(at + 1));
  return `mailto:${local}@${domain}?subject=${encodeURIComponent(subject)}`;
}

function InviteTile({ className = "" }: { className?: string }) {
  const email = runtimeConfig.getInviteEmail();
  if (!email) {
    // No address configured: still a stop on the row, so a stranger isn't
    // left without an answer, but it says who to ask rather than pretending.
    return (
      // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- a tile on the remote-style rows: the ring has to be able to land on it, as on the TV
      <div className={`landing-tile landing-alt ${className}`} data-tile tabIndex={0}>
        <span className="landing-alt-title">Request an invite</span>
        <span className="landing-alt-sub">Ask whoever runs this Fetch</span>
      </div>
    );
  }
  return (
    <a
      className={`landing-tile landing-alt ${className}`}
      data-tile
      href={mailtoHref(email, "A Fetch invite")}
    >
      <span className="landing-alt-title">Request an invite</span>
      <span className="landing-alt-sub">Accounts are by invite</span>
    </a>
  );
}

function RunYourOwnTile() {
  return (
    <a className="landing-tile landing-alt" data-tile href={RUN_YOUR_OWN_URL} rel="noreferrer">
      <span className="landing-alt-title">Run your own</span>
      <span className="landing-alt-sub">For your household, on GitHub</span>
    </a>
  );
}

type Field = "username" | "password";

function SignInRow({
  usernameRef,
  onSignedIn,
  onNeedsWizard,
}: {
  usernameRef: React.RefObject<HTMLInputElement | null>;
  onSignedIn: () => void;
  onNeedsWizard: () => void;
}) {
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Partial<Record<Field, string>>>({});
  const [lockedUntil, setLockedUntil] = useState<number | null>(null);
  const clearLockout = useCallback(() => setLockedUntil(null), []);
  const [challenge, setChallenge] = useState<string | null>(null);
  const passwordRef = useRef<HTMLInputElement>(null);
  const userId = useId();
  const passId = useId();
  const errorId = useId();

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const errors: Partial<Record<Field, string>> = {};
    if (!username.trim()) errors.username = "Enter your username.";
    if (!password) errors.password = "Enter your password.";
    setFieldErrors(errors);
    if (errors.username || errors.password) {
      setError(null);
      (errors.username ? usernameRef : passwordRef).current?.focus();
      return;
    }
    setSubmitting(true);
    setError(null);
    try {
      const result = await api.login(username.trim(), password);
      if (isTotpChallenge(result)) {
        setChallenge(result.challenge);
        return;
      }
      // A temporary password from the admin: the setup card asks for a new
      // one, and it already knows how.
      if (result.mustChangePassword) onNeedsWizard();
      else onSignedIn();
    } catch (err) {
      const until = lockoutEnd(err);
      if (until !== null) {
        setLockedUntil(until);
        return;
      }
      setError(userMessage(err, "Couldn't reach Fetch. Try again in a moment."));
      passwordRef.current?.focus();
    } finally {
      setSubmitting(false);
    }
  };

  if (challenge) {
    return (
      <div className="landing-second-factor">
        <SecondFactorStep
          challenge={challenge}
          onSignedIn={(account) => (account.mustChangePassword ? onNeedsWizard() : onSignedIn())}
          onRestart={(message) => {
            setChallenge(null);
            setError(message);
          }}
        />
      </div>
    );
  }

  const fieldError = fieldErrors.username ?? fieldErrors.password;

  return (
    <>
      <div className="landing-signin" data-landing-row>
        <form className="landing-signin-form" onSubmit={submit} noValidate aria-label="Sign in">
          <label className="landing-tile landing-field" htmlFor={userId}>
            <span className="landing-field-label">Username</span>
            <input
              ref={usernameRef}
              id={userId}
              data-tile
              name="username"
              type="text"
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              autoComplete="username"
              autoCapitalize="none"
              spellCheck={false}
              aria-invalid={fieldErrors.username ? true : undefined}
              aria-describedby={fieldErrors.username || error ? errorId : undefined}
              className="landing-input"
            />
          </label>
          <label className="landing-tile landing-field" htmlFor={passId}>
            <span className="landing-field-label">Password</span>
            <input
              ref={passwordRef}
              id={passId}
              data-tile
              name="password"
              type="password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              autoComplete="current-password"
              aria-invalid={fieldErrors.password ? true : undefined}
              aria-describedby={fieldErrors.password || error ? errorId : undefined}
              className="landing-input"
            />
          </label>
          <button
            type="submit"
            data-tile
            className="landing-tile landing-go"
            disabled={submitting || lockedUntil !== null}
          >
            <PlayGlyph />
            {submitting ? "Signing in…" : "Sign in"}
          </button>
        </form>
        <div className="landing-strangers">
          <InviteTile />
          <RunYourOwnTile />
        </div>
      </div>
      <div className="landing-signin-status">
        {(fieldError ?? error) && (
          <p id={errorId} role="alert" className="landing-error">
            {fieldError ?? error}
          </p>
        )}
        {lockedUntil !== null && <SignInLockout key={lockedUntil} until={lockedUntil} onExpired={clearLockout} />}
        <details className="landing-forgot">
          <summary>Forgot password?</summary>
          <p>
            Ask whoever invited you to set a temporary one. Running this Fetch yourself? The{" "}
            <a href={RECOVERY_GUIDE_URL} target="_blank" rel="noreferrer">
              recovery guide
            </a>{" "}
            covers it.
          </p>
        </details>
      </div>
    </>
  );
}

// ── Press Play ───────────────────────────────────────────────────────────────

type PlayStage = "waiting" | "fetching" | "picked" | "done";
/** When each stage starts, in ms: the four copies arrive, one is picked, the button explains. */
const STAGE_TIMES: [PlayStage, number][] = [
  ["fetching", 0],
  ["picked", 1440],
  ["done", 1920],
];

const PICK = { avif: "/landing/pick.avif", webp: "/landing/pick.webp" };

function PressPlayRow({ reduced }: { reduced: boolean }) {
  const [stage, setStage] = useState<PlayStage>("waiting");
  const [run, setRun] = useState(0);
  const ref = useRef<HTMLDivElement>(null);
  const shownStage = reduced ? "done" : stage;

  // Plays once, the first time the row is on screen; the Replay tile runs it
  // again. Off screen nothing is scheduled.
  useEffect(() => {
    if (reduced) return;
    const el = ref.current;
    if (!el) return;
    let timers: number[] = [];
    const start = () => {
      timers = STAGE_TIMES.map(([s, at]) => window.setTimeout(() => setStage(s), at));
    };
    if (run > 0 || typeof IntersectionObserver === "undefined") {
      start();
      return () => timers.forEach(clearTimeout);
    }
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries.some((e) => e.isIntersecting)) {
          observer.disconnect();
          start();
        }
      },
      { threshold: 0.5 },
    );
    observer.observe(el);
    return () => {
      observer.disconnect();
      timers.forEach(clearTimeout);
    };
  }, [reduced, run]);

  const picked = shownStage === "picked" || shownStage === "done";
  return (
    <Row
      time="8:00 PM"
      label="Press Play"
      line="Four copies of the same episode turn up. Fetch plays the one this TV can actually show, and the button says why."
    >
      <div ref={ref} className="landing-play" data-stage={shownStage}>
        <RemoteLoop reduced={reduced} />
        <div className="landing-play-stage">
        <div className="landing-candidates" aria-hidden="true">
          {CANDIDATES.map((quality, i) => (
            <div
              key={quality}
              className={`landing-candidate ${quality === WINNER ? "is-winner" : ""}`}
              style={{ "--i": i } as React.CSSProperties}
            >
              <MosaicCandidate
                src={PICK}
                winner={quality === WINNER}
                resolve={picked}
                started={shownStage !== "waiting"}
                reduced={reduced}
              >
                <span className="landing-candidate-quality">{quality}</span>
              </MosaicCandidate>
            </div>
          ))}
        </div>
        <div className="landing-play-result">
          <div className="landing-play-button" aria-hidden="true">
            <PlayGlyph />
            <span>
              <span className="landing-play-title">Play S2 E5</span>
              <span className="landing-play-reason">
                <TypedLine text={`${WINNER} · ${REASON_SAME_RELEASE}`} active={shownStage === "done"} reduced={reduced} />
              </span>
            </span>
          </div>
          {/* What the sequence shows, for anyone not watching it. */}
          <p className="landing-sr">
            Four copies of the same episode are found. Fetch plays the one in {WINNER}, and its Play button reads:
            Play S2 E5, {WINNER}, {REASON_SAME_RELEASE.toLowerCase()}.
          </p>
          {!reduced && (
            <button
              type="button"
              data-tile
              className="landing-tile landing-replay"
              onClick={() => {
                setStage("waiting");
                setRun((n) => n + 1);
              }}
            >
              Replay
            </button>
          )}
        </div>
        </div>
      </div>
    </Row>
  );
}

/**
 * The remote, pressed: the one thing on the page that loops. Muted, inline,
 * and paused while off screen; under reduced motion it is its poster frame.
 * It loops for good, so the tile is a pause button (WCAG 2.2.2).
 */
function RemoteLoop({ reduced }: { reduced: boolean }) {
  const ref = useRef<HTMLVideoElement>(null);
  const [paused, setPaused] = useState(false);
  useEffect(() => {
    const video = ref.current;
    if (!video) return;
    // Reduced motion, from the start or switched on while it plays: the poster frame.
    if (reduced || paused || typeof IntersectionObserver === "undefined") {
      video.pause();
      return;
    }
    const observer = new IntersectionObserver(([entry]) => {
      if (entry?.isIntersecting) void video.play().catch(() => {});
      else video.pause();
    });
    observer.observe(video);
    return () => {
      observer.disconnect();
      video.pause();
    };
  }, [reduced, paused]);
  // Decorative: the row's line says what it shows.
  const video = (
    <video
      ref={ref}
      muted
      loop
      playsInline
      preload="none"
      poster="/landing/remote-loop-poster.webp"
      width={1280}
      height={720}
      aria-hidden="true"
    >
      <source src="/landing/remote-loop.webm" type="video/webm" />
      <source src="/landing/remote-loop.mp4" type="video/mp4" />
    </video>
  );
  if (reduced) {
    return (
      // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- a tile on the remote-style rows: the ring has to be able to land on it, as on the TV
      <figure className="landing-tile landing-remote" data-tile tabIndex={0}>
        {video}
      </figure>
    );
  }
  return (
    <button
      type="button"
      className="landing-tile landing-remote"
      data-tile
      aria-label={paused ? "Play the remote animation" : "Pause the remote animation"}
      onClick={() => setPaused((p) => !p)}
    >
      {video}
      <span className="landing-remote-toggle" aria-hidden="true">
        {paused ? <Play size={18} /> : <Pause size={18} />}
      </span>
    </button>
  );
}

// ── Pictures, profiles, the facts ────────────────────────────────────────────

function Screenshot({
  name,
  alt,
  width,
  height,
  className = "",
}: {
  name: string;
  alt: string;
  width: number;
  height: number;
  className?: string;
}) {
  return (
    // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- a tile on the remote-style rows: the ring has to be able to land on it, as on the TV
    <figure className={`landing-tile landing-shot ${className}`} data-tile tabIndex={0}>
      <picture>
        <source srcSet={`/landing/${name}.avif`} type="image/avif" />
        <img src={`/landing/${name}.webp`} alt={alt} width={width} height={height} loading="lazy" decoding="async" />
      </picture>
    </figure>
  );
}

const PROFILES = [
  { name: "Sam", avatar: "fetch:bear" },
  { name: "Jo", avatar: "fetch:cat" },
  { name: "Grandad", avatar: "fetch:owl" },
  { name: "Kids", avatar: "fetch:cactus", kids: true },
] as const;

// The same test sentry.ts uses to decide whether to start.
const errorReportingOn = () => Boolean((window.__FETCH_SENTRY_DSN__ || import.meta.env.VITE_SENTRY_DSN || "").trim());

/**
 * Who learns what, as web/PRIVACY.md has it: a change there belongs here too. A server can turn on
 * error reporting (SENTRY_DSN, written into config.js), and then "no crash reports" would be
 * untrue on that server, so the last row says what is.
 */
const whoSeesWhat = () => [
  { who: "Your server", sees: "What you watched, and where you stopped." },
  { who: "Your addons and TMDB", sees: "Which titles you open." },
  {
    who: "Trakt, Simkl or an AI provider",
    sees: "What you watched, only if you connect them. What a kids profile watches never goes to AI.",
  },
  {
    who: "The people who make Fetch",
    sees: errorReportingOn()
      ? "Nothing about what you watch. This server reports its own errors to whoever runs it, with the titles you open taken out of the page addresses."
      : "Nothing about what you watch. No analytics, no crash reports.",
  },
];

// ── The page ─────────────────────────────────────────────────────────────────

export function LandingPage({
  onSignedIn,
  onNeedsWizard,
}: {
  /** Signed in with nothing left to do: the app takes over, at `next` when given. */
  onSignedIn: (next?: string) => void;
  /**
   * Something only the setup card handles: no admin yet (first run), or a
   * password that has to be changed before going further.
   */
  onNeedsWizard: () => void;
}) {
  const usernameRef = useRef<HTMLInputElement>(null);
  const rootRef = useRef<HTMLDivElement>(null);
  const onKeyDown = useRowNavigation();
  const reduced = useReducedMotion();
  useRowEntrance(rootRef, reduced);
  // Takes over from index.html's static first screen before this paints.
  useLayoutEffect(clearBootLanding, []);

  useEffect(() => {
    document.title = "Fetch: movies & shows, on your TV";
    usernameRef.current?.focus({ preventScroll: true });
  }, []);

  // A server with no admin yet is a first run, not a front page. Asked once;
  // the callback is read through a ref so a new one from the parent's render
  // doesn't ask again.
  const needsWizard = useRef(onNeedsWizard);
  useEffect(() => {
    needsWizard.current = onNeedsWizard;
  });
  useEffect(() => {
    let cancelled = false;
    api.getAuthStatus().then(
      (status) => {
        if (!cancelled && status.setupRequired) needsWizard.current();
      },
      () => {},
    );
    return () => {
      cancelled = true;
    };
  }, []);

  // Signed in: the big FETCH carries over into the next screen's wordmark.
  // A shared list's "Copy to my Fetch" that needed a sign-in first (#1258).
  const signedIn = () => handOffWithTransition(() => onSignedIn(afterSignIn()));
  const toSetupCard = () => handOffWithTransition(onNeedsWizard);

  return (
    // Not a control: one keydown listener for the arrow keys of every tile
    // inside, which are the controls.
    // eslint-disable-next-line jsx-a11y/no-static-element-interactions
    <div ref={rootRef} className="landing" data-theme="fetch" onKeyDown={onKeyDown}>
      <TravellingRing rootRef={rootRef} />
      <main>
        <section className="landing-hero" aria-labelledby="landing-title">
          <picture className="landing-atmosphere">
            <source
              srcSet="/landing/room-evening.avif 1600w, /landing/room-evening-2x.avif 3200w"
              sizes="100vw"
              type="image/avif"
            />
            <img
              src="/landing/room-evening.webp"
              srcSet="/landing/room-evening.webp 1600w, /landing/room-evening-2x.webp 3200w"
              sizes="100vw"
              alt=""
              width={1600}
              height={900}
              fetchPriority="high"
              decoding="async"
            />
          </picture>
          <h1 id="landing-title" className="landing-headline">
            <span className="landing-sr">Fetch</span>
            <DotDisplay text="FETCH" reduced={reduced} className="landing-headline-dots vt-wordmark" />
          </h1>
          <p className="landing-tagline">Movies &amp; shows, on your TV.</p>
          <SignInRow usernameRef={usernameRef} onSignedIn={signedIn} onNeedsWizard={toSetupCard} />
        </section>

        <Row
          time="6:30 PM"
          label="Kids first"
          line="Their own profile, their own row of cartoons. A parent picks what's on it, and when it stops."
        >
          <div className="landing-tiles">
            <Screenshot
              name="kids-corner"
              width={960}
              height={720}
              className="landing-shot-kids"
              alt="A corner of the living room in the early evening: a beanbag, a folded blanket, a plush bear and a knitted rabbit on the rug, lit by the TV."
            />
            {PROFILES.map((p) => (
              // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- a tile on the remote-style rows: the ring has to be able to land on it, as on the TV
              <div key={p.name} className="landing-tile landing-profile" data-tile tabIndex={0}>
                {"kids" in p && <DotLock className="landing-lock" />}
                <img
                  src={avatarImageUrl(p.avatar, 128)}
                  alt=""
                  width={84}
                  height={84}
                  loading="lazy"
                  decoding="async"
                  style={{ background: builtinAvatar(p.avatar)?.bgColor }}
                />
                <span>
                  {p.name}
                  {"kids" in p && <span className="landing-sr">, a kids' profile locked with a PIN</span>}
                </span>
              </div>
            ))}
          </div>
        </Row>

        <QuietRow time="7:55 PM">Four people, one TV, and nobody loses their place.</QuietRow>

        <PressPlayRow reduced={reduced} />

        <Row
          time="8:20 PM"
          label="Asleep"
          line="Twenty minutes in. Somebody turns it off, and Fetch keeps the place."
          className="landing-row-quiet"
        >
          {/* The TV's own resume line, in the display's dots. */}
          <p className="landing-resume landing-enter">
            <span className="landing-sr">Resume S2 E5, 38 minutes left</span>
            <Dots text="RESUME S2 E5" unlit className="landing-resume-dots" />
            <Dots text="38M LEFT" unlit className="landing-resume-dots landing-resume-left" />
          </p>
        </Row>

        <Row time="9:47 PM" label="Pick up where you left off" line="The episode you stopped in, with the minutes left on it, first thing on Home.">
          <div className="landing-tiles">
            <Screenshot
              name="home"
              width={1280}
              height={720}
              alt="Fetch's Home on a TV: The Long Field, resume season 2 episode 5 with 38 minutes left, above a Continue Watching row."
            />
            <Screenshot
              name="detail"
              width={1080}
              height={315}
              alt="A show's episodes on the TV: Episode 6 is marked Up next, with Episode 7 after it."
            />
          </div>
        </Row>

        <section className="landing-row landing-midnight" aria-labelledby="landing-midnight">
          <picture className="landing-midnight-room">
            <source srcSet="/landing/room-midnight.avif" type="image/avif" />
            <img
              src="/landing/room-midnight.webp"
              alt="The same living room at midnight, the TV off and the room dark."
              width={1600}
              height={900}
              loading="lazy"
              decoding="async"
            />
          </picture>
          <RowLabel id="landing-midnight" time="12:00 AM">
            {""}
          </RowLabel>
          <p className="landing-quiet-line landing-midnight-line">Your history lives on your own server.</p>
          <p id="landing-sees" className="landing-sees-title landing-enter">
            Who sees what
          </p>
          <dl className="landing-sees" aria-labelledby="landing-sees">
            {whoSeesWhat().map(({ who, sees }) => (
              <div key={who} className="landing-sees-row landing-enter">
                <dt>{who}</dt>
                <dd>{sees}</dd>
              </div>
            ))}
          </dl>
        </section>

        <Row label="Get Fetch">
          <div className="landing-tiles landing-tiles-stack">
            <a
              className="landing-tile landing-go"
              data-tile
              href="#landing-title"
              onClick={(e) => {
                e.preventDefault();
                // Back up to the sign-in row, the wordmark staying where it is.
                handOffWithTransition(() => {
                  window.scrollTo({ top: 0 });
                  usernameRef.current?.focus({ preventScroll: true });
                });
              }}
            >
              <PlayGlyph />
              Sign in
            </a>
            <InviteTile />
            <RunYourOwnTile />
          </div>
        </Row>
      </main>
      <footer className="landing-footer">
        <BrandMark className="landing-footer-mark" />
        <a href={GITHUB_URL} rel="noreferrer">
          GitHub
        </a>
        <a href={PRIVACY_URL} rel="noreferrer">
          Privacy
        </a>
        <a href={LICENSE_URL} rel="noreferrer">
          GPL-3.0 licence
        </a>
        <a href={STILLS_URL} rel="noreferrer">
          Film stills: Blender Foundation, CC BY
        </a>
      </footer>
    </div>
  );
}
