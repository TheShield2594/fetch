import { lazy, Suspense, useEffect, useState } from "react";
import { hasOpenModalLayer } from "../hooks/useEscapeKey";

const Sheet = lazy(() => import("./ShortcutsSheetDialog").then((m) => ({ default: m.ShortcutsSheetDialog })));

const OPEN_EVENT = "fetch:shortcuts";

/** Opens the sheet from a menu item, as "?" does. */
export const openShortcutsSheet = () => window.dispatchEvent(new Event(OPEN_EVENT));

/** True while typing, where "?" is a character rather than a command. */
const isTyping = (target: EventTarget | null) =>
  target instanceof HTMLElement &&
  (target.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(target.tagName));

/**
 * The keyboard shortcuts, on "?" — the key most apps answer with this list.
 *
 * They were listed only in the ⌘K palette's footer, which is where you look
 * once you already know there are shortcuts.
 */
export function ShortcutsSheet() {
  const [open, setOpen] = useState(false);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "?" || e.metaKey || e.ctrlKey || e.altKey || isTyping(e.target)) return;
      if (!open && hasOpenModalLayer()) return;
      e.preventDefault();
      setOpen((v) => !v);
    };
    const onOpen = () => setOpen(true);
    window.addEventListener("keydown", onKey);
    window.addEventListener(OPEN_EVENT, onOpen);
    return () => {
      window.removeEventListener("keydown", onKey);
      window.removeEventListener(OPEN_EVENT, onOpen);
    };
  }, [open]);

  if (!open) return null;
  return (
    <Suspense fallback={null}>
      <Sheet onClose={() => setOpen(false)} />
    </Suspense>
  );
}
