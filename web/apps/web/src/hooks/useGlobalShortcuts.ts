import { useEffect, useRef } from "react";
import { useLocation, useNavigate } from "react-router";

/**
 * The shortcuts that work from anywhere (#1074), beside ⌘K (useCommandPalette)
 * and "?" (ShortcutsSheet):
 *
 * - "/" searches: on /search it puts the cursor in the page's own field, with
 *   what is there selected; everywhere else it opens the palette.
 * - "g" then a letter goes to a page (GO_TO_SHORTCUTS).
 *
 * None of them fires with a modifier held, while typing in a field, or while a
 * dialog is open: the keys are characters there, or belong to the dialog.
 *
 * The handler (utils/globalShortcuts) is fetched once the shell has mounted
 * rather than shipped in the entry: nothing is typed before the first paint.
 */
export function useGlobalShortcuts({ openPalette }: { openPalette: () => void }) {
  const navigate = useNavigate();
  const { pathname } = useLocation();
  // Read when a key arrives, so the listener is added once.
  const latest = useRef({ navigate, pathname, openPalette });
  useEffect(() => {
    latest.current = { navigate, pathname, openPalette };
  });

  useEffect(() => {
    let live = true;
    let remove: (() => void) | undefined;
    void import("../utils/globalShortcuts").then(({ installGlobalShortcuts }) => {
      if (live) remove = installGlobalShortcuts(() => latest.current);
    });
    return () => {
      live = false;
      remove?.();
    };
  }, []);
}
