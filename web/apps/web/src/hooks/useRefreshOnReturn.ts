import { useEffect, useRef } from "react";

/**
 * Runs `refresh` when someone comes back to a page left open: the tab or the
 * installed app shown again, or the connection back after dropping (#1104).
 *
 * Without it, a page only asked on mount, so an app left open on the Shelf
 * kept its Up next and "42 min left" from before an evening of watching on the
 * TV. `refresh` decides for itself whether anything is stale enough to ask
 * again (`allFresh`): a quick tab switch should cost no requests.
 */
export function useRefreshOnReturn(refresh: () => void): void {
  const latest = useRef(refresh);
  useEffect(() => {
    latest.current = refresh;
  });

  useEffect(() => {
    const onVisibility = () => {
      if (document.visibilityState === "visible") latest.current();
    };
    const onOnline = () => latest.current();
    document.addEventListener("visibilitychange", onVisibility);
    window.addEventListener("online", onOnline);
    return () => {
      document.removeEventListener("visibilitychange", onVisibility);
      window.removeEventListener("online", onOnline);
    };
  }, []);
}
