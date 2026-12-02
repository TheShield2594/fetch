/*
 * Poster-to-panel continuity when a title opens.
 *
 * Opening a title was a hard cut: a scrim faded and a card popped from 0.97,
 * and the poster that was tapped had no relationship to the header that
 * appeared. Where the browser has the View Transitions API, the tapped art is
 * named `title-art` for the old snapshot, the panel names its own art the same
 * (`.vt-title-hero` / `.vt-title-poster` in index.css), and the browser morphs
 * one into the other. Everywhere else — and under reduced motion — the open
 * happens exactly as before and the overlay's own pop plays.
 */

const NAME = "title-art";
/** How long the new state may take to draw its art before the morph gives up and crossfades. */
const WAIT_MS = 400;
/** The panel marks the art it wants the morph to land on with this attribute. */
export const TITLE_ART_ATTR = "data-title-art";

type ViewTransition = { finished: Promise<void>; ready?: Promise<void>; updateCallbackDone?: Promise<void> };
type ViewTransitionDocument = Document & {
  startViewTransition?: (update: () => Promise<void> | void) => ViewTransition;
};

/**
 * Settles a transition's promises. A skipped or timed-out transition rejects
 * `ready` and `updateCallbackDone` as well as `finished`; the page is in its
 * new state either way, so none of them is an error worth surfacing.
 */
function settle(transition: ViewTransition, done: () => void): void {
  transition.finished.then(done, done);
  transition.ready?.catch(() => {});
  transition.updateCallbackDone?.catch(() => {});
}

/**
 * Resolves once `ready()` holds, or after `WAIT_MS`.
 *
 * Watches the DOM rather than polling on animation frames: while a view
 * transition's update callback is pending the browser stops rendering, so
 * frame callbacks barely run. Polled that way the wait never saw the panel
 * arrive, the page held still for the browser's four-second limit, and the
 * morph was dropped.
 */
function waitFor(ready: () => boolean, { afterChange = false } = {}): Promise<void> {
  return new Promise((resolve) => {
    // `afterChange`: the old state can already pass (one wordmark on screen
    // before the hand-off as after it), so only a change to the page counts.
    if (!afterChange && ready()) return resolve();
    const finish = () => {
      observer.disconnect();
      window.clearTimeout(timer);
      resolve();
    };
    const observer = new MutationObserver(() => {
      if (ready()) finish();
    });
    observer.observe(document.body, { childList: true, subtree: true, attributes: true });
    const timer = window.setTimeout(finish, WAIT_MS);
  });
}

let running = false;

function reducedMotion(): boolean {
  return typeof window.matchMedia === "function" && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
}

/** Resolves once an element carrying the panel's art marker is in the document, or after `WAIT_MS`. */
const waitForTarget = () => waitFor(() => document.querySelector(`[${TITLE_ART_ATTR}]`) !== null);

/**
 * Runs `open` — something that opens the title panel — as a view transition
 * from `source`, the art of the card that was tapped. Falls back to calling
 * `open` directly.
 */
export function openWithTransition(source: HTMLElement | null, open: () => void): void {
  const doc = document as ViewTransitionDocument;
  // A panel already open is a hop between titles, not a card becoming a page.
  const panelOpen = document.querySelector(`[${TITLE_ART_ATTR}]`) !== null;
  if (!source || running || panelOpen || typeof doc.startViewTransition !== "function" || reducedMotion()) {
    open();
    return;
  }
  running = true;
  const root = document.documentElement;
  source.style.setProperty("view-transition-name", NAME);
  root.classList.add("vt-title-open");
  try {
    const transition = doc.startViewTransition(async () => {
      open();
      // The navigation is a router transition and the panel mounts a commit
      // after it, so the new snapshot waits for the panel rather than for a
      // flush. The source gives its name up before that snapshot: two elements
      // named alike would abort the whole transition.
      await waitForTarget();
      source.style.removeProperty("view-transition-name");
    });
    const done = () => {
      source.style.removeProperty("view-transition-name");
      root.classList.remove("vt-title-open");
      running = false;
    };
    // `finished` rejects when the browser skips the transition; either way the
    // page is in its new state and only the bookkeeping is left.
    settle(transition, done);
  } catch {
    source.style.removeProperty("view-transition-name");
    root.classList.remove("vt-title-open");
    running = false;
    open();
  }
}

/**
 * The wordmark staying put across a hand-off between whole screens: the
 * front page to the app, or back up to the front page's sign-in row. Every
 * wordmark that can be on either side carries `.vt-wordmark`; for the length
 * of the transition the root's `vt-wordmark-handoff` class names them
 * `fetch-wordmark` (index.css), so the browser carries one into the other and
 * crossfades the rest. Outside a hand-off they carry no name, so they stay out
 * of the title panel's transitions.
 *
 * Falls back to calling `update` directly, and under reduced motion.
 */
export function handOffWithTransition(update: () => void): void {
  const doc = document as ViewTransitionDocument;
  if (running || typeof doc.startViewTransition !== "function" || reducedMotion()) {
    update();
    return;
  }
  running = true;
  const root = document.documentElement;
  root.classList.add("vt-wordmark-handoff");
  const done = () => {
    root.classList.remove("vt-wordmark-handoff");
    running = false;
  };
  try {
    const transition = doc.startViewTransition(async () => {
      update();
      // The next screen may be a lazy chunk: give it a moment to put its
      // wordmark down, then crossfade whatever is there.
      await waitFor(() => document.querySelectorAll(".vt-wordmark").length === 1, { afterChange: true });
    });
    settle(transition, done);
  } catch {
    done();
    update();
  }
}

