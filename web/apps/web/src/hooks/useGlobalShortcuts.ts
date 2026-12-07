import { useEffect, useRef } from "react";
import { useLocation, useNavigate } from "react-router";
import { hasOpenModalLayer } from "./useEscapeKey";
import { GO_TO_SHORTCUTS, isTyping } from "../utils/shortcut";

/** How long "g" waits for the letter that says where to go. */
export const GO_TO_WINDOW_MS = 1500;

/** Marks the field "/" focuses on the Search page. */
export const SEARCH_INPUT_ATTR = "data-search-input";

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
    /** When "g" was pressed, while it is waiting for its letter. */
    let armedAt: number | null = null;

    const onKeyDown = (e: KeyboardEvent) => {
      const armed = armedAt !== null && performance.now() - armedAt <= GO_TO_WINDOW_MS;
      armedAt = null;
      if (e.metaKey || e.ctrlKey || e.altKey || e.repeat || isTyping(e.target) || hasOpenModalLayer()) return;

      if (armed) {
        const shortcut = GO_TO_SHORTCUTS.find((s) => s.key === e.key);
        if (!shortcut) return;
        // Capture phase, and stopped here: the letter is spent on going
        // somewhere, so a focused card's own keys (W, M) never see it.
        e.preventDefault();
        e.stopPropagation();
        void latest.current.navigate(shortcut.to);
        return;
      }

      if (e.key === "g") {
        armedAt = performance.now();
        return;
      }

      if (e.key === "/") {
        // Or the "/" lands in the field it just focused.
        e.preventDefault();
        const field =
          latest.current.pathname === "/search"
            ? document.querySelector<HTMLInputElement>(`input[${SEARCH_INPUT_ATTR}]`)
            : null;
        if (field) {
          field.focus();
          field.select();
        } else {
          latest.current.openPalette();
        }
      }
    };

    window.addEventListener("keydown", onKeyDown, { capture: true });
    return () => window.removeEventListener("keydown", onKeyDown, { capture: true });
  }, []);
}
