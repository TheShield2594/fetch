/**
 * Holding a navigation until someone answers "Discard changes?", under the
 * plain `BrowserRouter`. React Router's `useBlocker` does this only under a
 * data router, which costs ~17 kB gzip of cold start (over the bundle budget),
 * so this does the two halves itself:
 *
 * - In-app navigation (links, `navigate()`) goes through the router's
 *   navigator; `guardNavigator` wraps its `push` and `replace`.
 * - Back and Forward arrive as `popstate`, after the URL has changed. The
 *   listener here runs before the router's (installed first, in capture) and,
 *   when a guard objects, keeps the router from seeing the event and steps the
 *   history back to where it was. Proceeding steps forward again, and lets
 *   that one through.
 */

export type NextLocation = { pathname: string; search: string; hash: string };

export type NavigationGuard = {
  /** Whether leaving for `next` needs asking about. */
  shouldBlock: (next: NextLocation) => boolean;
  /** Ask; call `proceed` to go on with the navigation, or nothing to stay. */
  onBlocked: (proceed: () => void) => void;
};

const guards = new Set<NavigationGuard>();

const blockingGuard = (next: NextLocation) => [...guards].find((guard) => guard.shouldBlock(next));

let installed = false;
/** The history index the router is showing: where a refused Back returns to. */
let shownIndex: number | null = null;
/** `popstate`s this module caused, which the router must not see. */
let swallowPops = 0;
/** A step this module took on someone's say-so, which the router must see. */
let passNextPop = false;

/** Adds `guard` until the returned function is called. */
export function addNavigationGuard(guard: NavigationGuard): () => void {
  // Navigations before any guard wrapped the navigator went unseen; the entry
  // showing now is the one a refused Back returns to.
  shownIndex = historyIndex();
  guards.add(guard);
  return () => {
    guards.delete(guard);
  };
}

const historyIndex = (): number | null => {
  const idx = (window.history.state as { idx?: unknown } | null)?.idx;
  return typeof idx === "number" ? idx : null;
};

/**
 * Listens for Back and Forward. Call once, before the router mounts, so this
 * listener runs ahead of the router's own.
 */
export function installNavigationGuard() {
  if (installed || typeof window === "undefined") return;
  installed = true;
  shownIndex = historyIndex();
  window.addEventListener(
    "popstate",
    (event) => {
      if (swallowPops > 0) {
        swallowPops -= 1;
        event.stopImmediatePropagation();
        return;
      }
      const nextIndex = historyIndex();
      const delta = nextIndex !== null && shownIndex !== null ? nextIndex - shownIndex : null;
      if (passNextPop) {
        passNextPop = false;
        shownIndex = nextIndex;
        return;
      }
      const { pathname, search, hash } = window.location;
      const guard = delta ? blockingGuard({ pathname, search, hash }) : undefined;
      if (!guard || !delta) {
        shownIndex = nextIndex;
        return;
      }
      // The router keeps showing the page; the address bar goes back to it.
      event.stopImmediatePropagation();
      swallowPops += 1;
      window.history.go(-delta);
      guard.onBlocked(() => {
        passNextPop = true;
        window.history.go(delta);
      });
    },
    { capture: true }
  );
}

type Navigator = {
  push: (to: unknown, ...rest: unknown[]) => void;
  replace: (to: unknown, ...rest: unknown[]) => void;
  createHref: (to: never) => string;
};

const guarded = new WeakSet<object>();

/** Routes the navigator's `push` and `replace` through the guards. Once per navigator. */
export function guardNavigator(navigator: Navigator) {
  if (guarded.has(navigator)) return;
  guarded.add(navigator);
  for (const method of ["push", "replace"] as const) {
    const original = navigator[method].bind(navigator);
    navigator[method] = (to: unknown, ...rest: unknown[]) => {
      const go = () => {
        original(to, ...rest);
        shownIndex = historyIndex();
      };
      let next: NextLocation;
      try {
        const url = new URL(navigator.createHref(to as never), window.location.href);
        next = { pathname: url.pathname, search: url.search, hash: url.hash };
      } catch {
        go();
        return;
      }
      const guard = blockingGuard(next);
      if (guard) guard.onBlocked(go);
      else go();
    };
  }
}
