import type { MouseEvent } from "react";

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

/** The card the open title morphed out of, for the morph back on close. */
let lastSource: WeakRef<HTMLElement> | null = null;

/** Overlays that already arrived through the morph carry this, so their own entrance never plays. */
export const ENTERED_ATTR = "data-vt-entered";
const OVERLAY_ENTRANCES = ".overlay-fade, .overlay-dialog, .overlay-sheet, .overlay-panel";

/**
 * Marks the overlays the morph brought in. `html.vt-title-open` holds their
 * entrance off while the transition runs, but it goes when the transition
 * settles, and an animation set again then starts again: on a phone the panel
 * would slide up from below the screen after the poster had already landed.
 * A marked overlay keeps it off for as long as it is mounted; React leaves an
 * attribute it never set alone, and the next open is a new element.
 */
function markEntered(): void {
  document.querySelectorAll(OVERLAY_ENTRANCES).forEach((element) => {
    if (!element.classList.contains("overlay-exit")) element.setAttribute(ENTERED_ATTR, "");
  });
}

export function reducedMotion(): boolean {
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
  // Kept for the way back (#1087), weakly: a card that unmounts while the
  // panel is up is not held on to for it.
  if (source && !panelOpen) lastSource = typeof WeakRef === "function" ? new WeakRef(source) : null;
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
      markEntered();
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

/** On screen, with some of it inside the viewport: a card scrolled away has nowhere to morph back to. */
function visibleInViewport(element: HTMLElement): boolean {
  const rect = element.getBoundingClientRect();
  if (rect.width === 0 || rect.height === 0) return false;
  return rect.bottom > 0 && rect.right > 0 && rect.top < window.innerHeight && rect.left < window.innerWidth;
}

/**
 * Closing a title (#1087): the panel's art morphs back into the card it was
 * opened from, the reverse of `openWithTransition`.
 *
 * Only when that card is still in the document and on screen, the browser has
 * the View Transitions API, motion is allowed and no other transition is
 * running. Otherwise `fallback` runs — by default `close` itself; the panel
 * passes its own animated close, so a panel opened from a link, or from a card
 * that has since scrolled away, fades out as it always has.
 *
 * The panel's art carries the name already (`.vt-title-hero`/`.vt-title-poster`
 * in index.css), so the old snapshot has it; the card takes the name only once
 * the panel has gone, since two elements named alike would abort the morph.
 */
export function closeWithTransition(close: () => void, fallback: () => void = close): void {
  const doc = document as ViewTransitionDocument;
  const source = lastSource?.deref() ?? null;
  const panelArt = document.querySelector(`[${TITLE_ART_ATTR}]`);
  if (
    !source ||
    !source.isConnected ||
    !panelArt ||
    running ||
    typeof doc.startViewTransition !== "function" ||
    reducedMotion() ||
    !visibleInViewport(source)
  ) {
    fallback();
    return;
  }
  running = true;
  lastSource = null;
  const done = () => {
    source.style.removeProperty("view-transition-name");
    running = false;
  };
  try {
    const transition = doc.startViewTransition(async () => {
      close();
      await waitFor(() => document.querySelector(`[${TITLE_ART_ATTR}]`) === null);
      if (document.querySelector(`[${TITLE_ART_ATTR}]`) === null) source.style.setProperty("view-transition-name", NAME);
    });
    settle(transition, done);
  } catch {
    done();
    close();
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


/**
 * A route change from the tab bar or the rail as a short crossfade of the
 * whole page (#1096), where it used to cut the old page out and fade the new
 * one in. Calls `go` directly — leaving `.route-enter` to play as before —
 * whenever the crossfade can't or shouldn't run: no View Transitions API,
 * reduced motion, another transition (the title morph) in flight, the title
 * panel open, or a link to the page already showing.
 */
export function navigateWithTransition(to: string, go: () => void): void {
  const doc = document as ViewTransitionDocument;
  const panelOpen = document.querySelector(`[${TITLE_ART_ATTR}]`) !== null;
  if (
    running ||
    panelOpen ||
    to === window.location.pathname ||
    typeof doc.startViewTransition !== "function" ||
    reducedMotion()
  ) {
    go();
    return;
  }
  running = true;
  const root = document.documentElement;
  // Fast tier, and the page's own `.route-enter` held off: the crossfade is
  // the entrance, and fading the new page in again under it would be two.
  root.classList.add("vt-route");
  const done = () => {
    root.classList.remove("vt-route");
    running = false;
  };
  try {
    const before = document.querySelector(".route-enter");
    const transition = doc.startViewTransition(async () => {
      go();
      // The router renders the new page a commit later: wait for its
      // `.route-enter` (keyed by path in App.tsx) before the new snapshot.
      await waitFor(
        () => {
          const now = document.querySelector(".route-enter");
          return now !== null && now !== before;
        },
        { afterChange: true }
      );
      // Its entrance stays off once the class above is gone, as an overlay
      // the title morph brought in does.
      document.querySelector(".route-enter")?.setAttribute(ENTERED_ATTR, "");
    });
    settle(transition, done);
  } catch {
    done();
    go();
  }
}

/**
 * A link's click, routed through `navigateWithTransition`. Leaves modified
 * and non-primary clicks (a new tab, a new window) to the browser.
 */
export function crossfadeLinkClick(event: MouseEvent<HTMLAnchorElement>, to: string, go: () => void): void {
  if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) {
    return;
  }
  event.preventDefault();
  navigateWithTransition(to, go);
}
