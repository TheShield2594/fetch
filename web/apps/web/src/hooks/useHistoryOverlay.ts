import { useCallback, useEffect, useRef } from "react";
import { useLocation, useNavigate, type Location } from "react-router";

/*
 * Overlays that Back closes (#1075), the way the title panel's `?title=` does.
 *
 * The More sheet, the palette and the profile menu used to be component state,
 * so Android's Back, or the browser's, left the page instead of closing them.
 * Opening one now pushes a history entry for the same address with a flag in
 * its state (or, for the Calendar's day list, a search parameter), and the
 * overlay is open exactly while the entry showing carries it.
 *
 * Closing from inside (×, Escape, the scrim) steps back over the entry it
 * pushed, so it leaves nothing behind for Back to land on. An entry this tab
 * did not push — after a reload, say — has nothing behind it known to be the
 * same page, so closing it rewrites the entry in place instead.
 *
 * A link followed from inside an overlay should replace its entry rather than
 * stack on it (`replace` on the link), so Back from the destination returns to
 * the page, not to the overlay over it.
 */

type OverlayState = {
  /** The flag-style overlay open on this entry. */
  overlay?: string;
  /** For each overlay open on this entry, the id of the push that opened it. */
  overlayIds?: Record<string, string>;
};

/** Ids of the pushes this tab made: an entry carrying one has its page behind it. */
const pushed = new Set<string>();
let counter = 0;

const stateOf = (state: unknown): OverlayState & Record<string, unknown> =>
  state && typeof state === "object" ? (state as OverlayState & Record<string, unknown>) : {};

const withoutOverlay = (state: OverlayState & Record<string, unknown>, key: string, dropFlag: boolean) => {
  const { overlay, overlayIds, ...rest } = state;
  const ids = { ...overlayIds };
  delete ids[key];
  return {
    ...rest,
    ...(overlay !== undefined && !dropFlag ? { overlay } : {}),
    ...(Object.keys(ids).length > 0 ? { overlayIds: ids } : {}),
  };
};

function useOverlayHistory() {
  const location = useLocation();
  const navigate = useNavigate();
  // Read when called, so `open` and `close` keep one identity across navigations.
  const locationRef = useRef<Location>(location);
  useEffect(() => {
    locationRef.current = location;
  });

  /** Pushes `search` on this path, recording the push under `key`. */
  const push = useCallback(
    (key: string, search: string, extra: OverlayState = {}) => {
      const here = locationRef.current;
      const state = stateOf(here.state);
      const id = `${key}:${Date.now().toString(36)}:${++counter}`;
      pushed.add(id);
      void navigate(
        { pathname: here.pathname, search, hash: here.hash },
        { state: { ...state, ...extra, overlayIds: { ...state.overlayIds, [key]: id } } }
      );
    },
    [navigate]
  );

  /** Steps back over `key`'s push, or rewrites this entry to `search` without it. */
  const pop = useCallback(
    (key: string, search: string, dropFlag: boolean) => {
      const here = locationRef.current;
      const state = stateOf(here.state);
      const id = state.overlayIds?.[key];
      if (id && pushed.has(id)) {
        void navigate(-1);
        return;
      }
      void navigate(
        { pathname: here.pathname, search, hash: here.hash },
        { replace: true, state: withoutOverlay(state, key, dropFlag) }
      );
    },
    [navigate]
  );

  return { location, locationRef, push, pop };
}

/**
 * An overlay named `key` whose open state lives in history: `open()` pushes an
 * entry, Back closes it, and `close()` removes the entry it pushed.
 */
export function useHistoryOverlay(key: string) {
  const { location, locationRef, push, pop } = useOverlayHistory();
  const isOpen = stateOf(location.state).overlay === key;

  const open = useCallback(() => {
    const here = locationRef.current;
    if (stateOf(here.state).overlay === key) return;
    push(key, here.search, { overlay: key });
  }, [key, push, locationRef]);

  const close = useCallback(() => {
    const here = locationRef.current;
    if (stateOf(here.state).overlay !== key) return;
    pop(key, here.search, true);
  }, [key, pop, locationRef]);

  return { isOpen, open, close };
}

/**
 * The same for an overlay addressed by a search parameter — the Calendar's
 * `?day=` — so a reload or a shared link opens it too.
 */
export function useHistoryParam(param: string) {
  const { location, locationRef, push, pop } = useOverlayHistory();
  const value = new URLSearchParams(location.search).get(param);

  const open = useCallback(
    (next: string) => {
      const params = new URLSearchParams(locationRef.current.search);
      if (params.get(param) === next) return;
      params.set(param, next);
      push(param, `?${params}`);
    },
    [param, push, locationRef]
  );

  const close = useCallback(() => {
    const params = new URLSearchParams(locationRef.current.search);
    if (!params.has(param)) return;
    params.delete(param);
    const search = params.toString();
    pop(param, search ? `?${search}` : "", false);
  }, [param, pop, locationRef]);

  return { value, open, close };
}
