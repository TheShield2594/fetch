import { hasOpenModalLayer } from "../hooks/useEscapeKey";
import { GO_TO_SHORTCUTS } from "./goToShortcuts";
import { isTyping, singleKeyShortcutsOn } from "./shortcut";

/** How long "g" waits for the letter that says where to go. */
export const GO_TO_WINDOW_MS = 1500;

/** Marks the field "/" focuses on the Search page. */
export const SEARCH_INPUT_ATTR = "data-search-input";

/** What the shortcuts act on, read when a key arrives. */
export type GlobalShortcutTargets = {
  navigate: (to: string) => void | Promise<void>;
  pathname: string;
  openPalette: () => void;
};

/**
 * The key handler behind useGlobalShortcuts, in a chunk of its own so the
 * cold start doesn't carry it. Returns the listener's removal.
 */
export function installGlobalShortcuts(targets: () => GlobalShortcutTargets): () => void {
  /** When "g" was pressed, while it is waiting for its letter. */
  let armedAt: number | null = null;

  const onKeyDown = (e: KeyboardEvent) => {
    const armed = armedAt !== null && performance.now() - armedAt <= GO_TO_WINDOW_MS;
    armedAt = null;
    if (e.metaKey || e.ctrlKey || e.altKey || e.repeat || isTyping(e.target) || hasOpenModalLayer()) return;
    if (!singleKeyShortcutsOn()) return;

    if (armed) {
      const shortcut = GO_TO_SHORTCUTS.find((s) => s.key === e.key);
      if (!shortcut) return;
      // Capture phase, and stopped here: the letter is spent on going
      // somewhere, so a focused card's own keys (W, M) never see it.
      e.preventDefault();
      e.stopPropagation();
      void targets().navigate(shortcut.to);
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
        targets().pathname === "/search"
          ? document.querySelector<HTMLInputElement>(`input[${SEARCH_INPUT_ATTR}]`)
          : null;
      if (field) {
        field.focus();
        field.select();
      } else {
        targets().openPalette();
      }
    }
  };

  window.addEventListener("keydown", onKeyDown, { capture: true });
  return () => window.removeEventListener("keydown", onKeyDown, { capture: true });
}
