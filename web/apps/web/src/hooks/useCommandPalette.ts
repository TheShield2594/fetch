import { useCallback, useEffect, useRef } from "react";
import { hasOpenModalLayer } from "./useEscapeKey";
import { useHistoryOverlay } from "./useHistoryOverlay";

/**
 * Owns the ⌘K shortcut and the palette's open state.
 *
 * Split out from CommandPalette so the shortcut can be registered from the app
 * shell without pulling the palette's markup, search logic and result rows into
 * the entry bundle — the palette is closed on every cold start, and most
 * sessions never open it at all.
 *
 * Open is a history entry (#1075), so Back closes the palette rather than
 * leaving the page under it.
 */
export function useCommandPalette() {
  const { isOpen: open, open: show, close } = useHistoryOverlay("palette");
  const latest = useRef({ open, show, close });
  useEffect(() => {
    latest.current = { open, show, close };
  });
  const setOpen = useCallback((next: boolean) => (next ? show() : close()), [show, close]);

  // Escape is deliberately not handled here — CommandPalette registers it with
  // useEscapeKey so the palette takes its place in the layer stack instead of
  // closing alongside whatever is on top of it.
  useEffect(() => {
    const handler = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        // Holding the shortcut down autorepeats, and a toggle on every repeat
        // flickers the palette open and shut until the key is released.
        if (e.repeat) return;
        const palette = latest.current;
        // Closing is always allowed — the palette registers its own layer while
        // open, so it is the top of the stack and the shortcut that opened it
        // should shut it.
        if (palette.open) palette.close();
        // Opening is not. The palette used to arrive on top of an open detail
        // panel, which left two dialogs claiming `aria-modal` at once and put
        // the focus trap of the one underneath in charge of the one above.
        else if (!hasOpenModalLayer()) palette.show();
      }
    };
    window.addEventListener("keydown", handler);
    return () => window.removeEventListener("keydown", handler);
  }, []);

  return { open, setOpen };
}
