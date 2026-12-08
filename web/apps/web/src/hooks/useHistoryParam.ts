import { useCallback } from "react";
import { useOverlayHistory } from "./useHistoryOverlay";

/**
X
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
