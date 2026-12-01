import {
  type FormEvent,
  type KeyboardEvent as ReactKeyboardEvent,
  type ReactNode,
  useCallback,
  useEffect,
  useId,
  useRef,
  useState,
} from "react";
import { api, isTotpChallenge, runtimeConfig } from "../api";
import { BrandMark } from "../components/BrandMark";
import { DOT_PITCH, DOT_RADIUS, DOT_ROWS, dotMatrix } from "../components/dotMatrix";
import { lockoutEnd, RECOVERY_GUIDE_URL, SecondFactorStep, SignInLockout } from "../components/auth/SignInParts";
import "./landing.css";

/*
 * The signed-out front page: what a stranger, or a friend whose session ran
 * out, sees at `/`.
 *
 * It is laid out like the TV's Home: a stack of rows, each with a label, and
 * one focus ring that moves across the tiles with the arrow keys as it does
 * with a remote. The first row is the sign-in form, so a friend can sign in
 * without reading anything; a stranger finds out what Fetch is below it.
 *
 * Everything on it is true of the product today. It never names where films
 * and shows come from; it never shows a count, a quote or a price.
 */

const GITHUB_URL = "https://github.com/TheShield2594/fetch";
/** The README's section on running the website, Docker Compose and all. */
export const RUN_YOUR_OWN_URL = `${GITHUB_URL}#the-fetch-website`;
const PRIVACY_URL = `${GITHUB_URL}/blob/main/PRIVACY.md`;
const LICENSE_URL = `${GITHUB_URL}/blob/main/LICENSE`;

/*
 * The Play button's reason line, in the TV's own words: `best_match_decided_by_binge_group`
 * in app/src/main/res/values/strings.xml, after the qualities the button lists.
 */
const REASON_SAME_RELEASE = "Same release as last episode";
const WINNER = "4K · Dolby Vision";
const CANDIDATES = ["1080p · SDR", "4K · HDR10", WINNER, "720p · SDR"] as const;

// ── Dot-matrix type ──────────────────────────────────────────────────────────

/**
 * Text drawn on the dot matrix, with the display's unlit dots faintly behind
 * the lit ones when `unlit` is set, the way a real panel looks with the power
 * on. Always hidden from screen readers: the caller puts the same words in
 * the DOM as text.
 */
function Dots({ text, className, unlit = false }: { text: string; className?: string; unlit?: boolean }) {
  const { dots, width } = dotMatrix(text);
  let off: { cx: number; cy: number }[] = [];
  if (unlit) {
    const lit = new Set(dots.map((d) => `${d.cx},${d.cy}`));
    off = [...text].flatMap((char, index) =>
      char === " "
        ? []
        : Array.from({ length: 5 * DOT_ROWS }, (_, cell) => ({
            cx: index * DOT_PITCH + (cell % 5) + 0.5,
            cy: Math.floor(cell / 5) + 0.5,
          })).filter((d) => !lit.has(`${d.cx},${d.cy}`))
    );
  }
  return (
    <svg
      viewBox={`0 0 ${width} ${DOT_ROWS}`}
      className={className}
      aria-hidden="true"
      focusable="false"
      fill="currentColor"
    >
      {off.length > 0 && (
        <g className="landing-dots-off">
          {off.map(({ cx, cy }) => (
            <circle key={`o${cx}-${cy}`} cx={cx} cy={cy} r={DOT_RADIUS} />
          ))}
        </g>
      )}
      {dots.map(({ cx, cy }) => (
        <circle key={`${cx}-${cy}`} cx={cx} cy={cy} r={DOT_RADIUS} />
      ))}
    </svg>
  );
}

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

function RowLabel({ id, children }: { id: string; children: string }) {
  return (
    <h2 id={id} className="landing-row-label">
      <span className="landing-sr">{children}</span>
      <Dots text={children.toUpperCase().replace(/[^A-Z0-9 .']/g, "")} className="landing-row-dots" />
    </h2>
  );
}

function Row({
  label,
  line,
  children,
  className = "",
}: {
  label: string;
  line?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  const id = useId();
  return (
    <section className={`landing-row ${className}`} aria-labelledby={id} data-landing-row>
      <div className="landing-row-head">
        <RowLabel id={id}>{label}</RowLabel>
        {line && <p className="landing-row-line">{line}</p>}
      </div>
      {children}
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
      setError(err instanceof Error ? err.message : "Couldn't reach Fetch. Try again in a moment.");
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

// ── Row 2: Press Play ────────────────────────────────────────────────────────

type PlayStage = "waiting" | "fetching" | "picked" | "done";
const STAGE_TIMES: [PlayStage, number][] = [
  ["fetching", 0],
  ["picked", 1500],
  ["done", 2300],
];

function usePrefersReducedMotion() {
  const [reduced, setReduced] = useState(
    () => typeof window.matchMedia === "function" && window.matchMedia("(prefers-reduced-motion: reduce)").matches
  );
  useEffect(() => {
    if (typeof window.matchMedia !== "function") return;
    const query = window.matchMedia("(prefers-reduced-motion: reduce)");
    const update = () => setReduced(query.matches);
    query.addEventListener?.("change", update);
    return () => query.removeEventListener?.("change", update);
  }, []);
  return reduced;
}

function PressPlayRow() {
  const reduced = usePrefersReducedMotion();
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
    if (run > 0) {
      start();
      return () => timers.forEach(clearTimeout);
    }
    if (typeof IntersectionObserver === "undefined") {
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
      { threshold: 0.5 }
    );
    observer.observe(el);
    return () => {
      observer.disconnect();
      timers.forEach(clearTimeout);
    };
  }, [reduced, run]);

  return (
    <Row
      label="Press Play. It plays."
      line="Fetch checks what your TV can actually play and starts the best one. The button says why it picked it."
    >
      <div ref={ref} className="landing-play" data-stage={shownStage}>
        <div className="landing-candidates" aria-hidden="true">
          {CANDIDATES.map((quality, i) => (
            <div
              key={quality}
              className={`landing-candidate ${quality === WINNER ? "is-winner" : ""}`}
              style={{ "--i": i } as React.CSSProperties}
            >
              <picture>
                <source srcSet="/landing/pick.avif" type="image/avif" />
                <img src="/landing/pick.webp" alt="" width={440} height={248} loading="lazy" decoding="async" />
              </picture>
              <span className="landing-candidate-quality">{quality}</span>
            </div>
          ))}
        </div>
        <div className="landing-play-result">
          <div className="landing-play-button" aria-hidden="true">
            <PlayGlyph />
            <span>
              <span className="landing-play-title">Play S2 E6</span>
              <span className="landing-play-reason">
                {WINNER} · {REASON_SAME_RELEASE}
              </span>
            </span>
          </div>
          {/* What the sequence shows, for anyone not watching it. */}
          <p className="landing-sr">
            Four copies of the same episode are found. Fetch plays the one in {WINNER}, and its Play button reads:
            Play S2 E6, {WINNER}, {REASON_SAME_RELEASE.toLowerCase()}.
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
    </Row>
  );
}

// ── Rows 3–6 ─────────────────────────────────────────────────────────────────

function Screenshot({ name, alt, width, height }: { name: string; alt: string; width: number; height: number }) {
  return (
    // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- a tile on the remote-style rows: the ring has to be able to land on it, as on the TV
    <figure className="landing-tile landing-shot" data-tile tabIndex={0}>
      <picture>
        <source srcSet={`/landing/${name}.avif`} type="image/avif" />
        <img src={`/landing/${name}.webp`} alt={alt} width={width} height={height} loading="lazy" decoding="async" />
      </picture>
    </figure>
  );
}

const PROFILES = [
  { name: "Sam", avatar: "bear" },
  { name: "Jo", avatar: "cat" },
  { name: "Grandad", avatar: "controller" },
  { name: "Kids", avatar: "cactus", kids: true },
] as const;

/**
 * The first privacy fact. A server can turn on error reporting (SENTRY_DSN, written into
 * config.js), and then "no crash reports" would be untrue on that server, so it says what is.
 */
// The same test sentry.ts uses to decide whether to start.
const errorReportingOn = () => Boolean((window.__FETCH_SENTRY_DSN__ || import.meta.env.VITE_SENTRY_DSN || "").trim());
const firstFact = () =>
  errorReportingOn()
    ? { title: "No tracking.", body: "This server reports its own errors to whoever runs it. Nothing about what you watch." }
    : { title: "No telemetry.", body: "No crash or diagnostic reports either." };

const FACTS = [
  { title: "No analytics.", body: "Nothing counts what you watch." },
  { title: "No account to make.", body: "Your household runs its own Fetch, on its own server." },
] as const;

// ── The page ─────────────────────────────────────────────────────────────────

export function LandingPage({
  onSignedIn,
  onNeedsWizard,
}: {
  /** Signed in with nothing left to do: the app takes over. */
  onSignedIn: () => void;
  /**
   * Something only the setup card handles: no admin yet (first run), or a
   * password that has to be changed before going further.
   */
  onNeedsWizard: () => void;
}) {
  const usernameRef = useRef<HTMLInputElement>(null);
  const onKeyDown = useRowNavigation();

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
      () => {}
    );
    return () => {
      cancelled = true;
    };
  }, []);

  return (
    // Not a control: one keydown listener for the arrow keys of every tile
    // inside, which are the controls.
    // eslint-disable-next-line jsx-a11y/no-static-element-interactions
    <div className="landing" data-theme="fetch" onKeyDown={onKeyDown}>
      <main>
        <section className="landing-hero" aria-labelledby="landing-title">
          <picture className="landing-atmosphere">
            <source srcSet="/landing/room-evening.avif" type="image/avif" />
            <img
              src="/landing/room-evening.webp"
              alt=""
              width={1600}
              height={900}
              fetchPriority="high"
              decoding="async"
            />
          </picture>
          <h1 id="landing-title" className="landing-headline">
            <span className="landing-sr">Fetch</span>
            <Dots text="FETCH" unlit className="landing-headline-dots" />
          </h1>
          <p className="landing-tagline">Movies &amp; shows, on your TV.</p>
          <SignInRow
            usernameRef={usernameRef}
            onSignedIn={onSignedIn}
            onNeedsWizard={onNeedsWizard}
          />
        </section>

        <PressPlayRow />

        <Row label="Pick up where you left off" line="The episode you stopped in, with the minutes left on it.">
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

        <Row
          label="Everyone gets their own"
          line="Each person keeps their own place and their own list. Kids' profiles lock with a PIN, and a parent sets what they can watch."
        >
          <div className="landing-tiles">
            {PROFILES.map((p) => (
              // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- a tile on the remote-style rows: the ring has to be able to land on it, as on the TV
              <div key={p.name} className="landing-tile landing-profile" data-tile tabIndex={0}>
                {"kids" in p && <DotLock className="landing-lock" />}
                <img src={`/avatars/${p.avatar}.webp`} alt="" width={84} height={84} loading="lazy" decoding="async" />
                <span>
                  {p.name}
                  {"kids" in p && <span className="landing-sr">, a kids' profile locked with a PIN</span>}
                </span>
              </div>
            ))}
          </div>
        </Row>

        <Row label="Nothing leaves the house" className="landing-row-quiet">
          <div className="landing-tiles">
            {[firstFact(), ...FACTS].map((f) => (
              // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- a tile on the remote-style rows: the ring has to be able to land on it, as on the TV
              <div key={f.title} className="landing-tile landing-fact" data-tile tabIndex={0}>
                <p className="landing-fact-title">{f.title}</p>
                <p className="landing-fact-body">{f.body}</p>
              </div>
            ))}
          </div>
        </Row>

        <Row label="Get Fetch">
          <div className="landing-tiles landing-tiles-stack">
            <a
              className="landing-tile landing-go"
              data-tile
              href="#landing-title"
              onClick={(e) => {
                e.preventDefault();
                window.scrollTo({ top: 0 });
                usernameRef.current?.focus({ preventScroll: true });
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
      </footer>
    </div>
  );
}
