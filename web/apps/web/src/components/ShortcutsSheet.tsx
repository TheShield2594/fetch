import { useEffect, useState } from "react";
import { X } from "lucide-react";
import { useFocusTrap } from "../hooks/useFocusTrap";
import { hasOpenModalLayer, useEscapeKey } from "../hooks/useEscapeKey";
import { CARD_SHORTCUTS } from "../utils/cardShortcuts";
import { SECTION_TITLE } from "./typography";

const IS_MAC = typeof navigator !== "undefined" && /Mac|iPhone|iPad/.test(navigator.platform);

/** Everywhere in the app, then on a focused card. */
const GROUPS: { title: string; rows: readonly { keys: string; does: string }[] }[] = [
  {
    title: "Anywhere",
    rows: [
      { keys: IS_MAC ? "⌘ K" : "Ctrl K", does: "Search and go to anything" },
      { keys: "?", does: "Show these shortcuts" },
      { keys: "Esc", does: "Close a panel or dialog" },
    ],
  },
  { title: "On a focused card", rows: CARD_SHORTCUTS },
];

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
  return <Sheet onClose={() => setOpen(false)} />;
}

function Sheet({ onClose }: { onClose: () => void }) {
  const dialogRef = useFocusTrap<HTMLDivElement>();
  useEscapeKey(onClose);

  return (
    <div className="overlay-scrim overlay-fade fixed inset-0 z-[60] flex items-center justify-center p-4" onClick={onClose}>
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby="shortcuts-title"
        tabIndex={-1}
        className="glass-surface overlay-dialog w-full max-w-md rounded-3xl border p-6 shadow-e3"
        style={{ borderColor: "var(--border)", background: "var(--bg-0)" }}
        onClick={(e) => e.stopPropagation()}
      >
        <div className="mb-4 flex items-center justify-between gap-3">
          <h2 id="shortcuts-title" className={SECTION_TITLE} style={{ color: "var(--text)" }}>Keyboard shortcuts</h2>
          <button type="button" onClick={onClose} aria-label="Close" className="tap-target flex-none rounded-lg p-1 hover:opacity-80" style={{ color: "var(--text-mute)" }}>
            <X className="h-4 w-4" />
          </button>
        </div>
        <div className="space-y-5">
          {GROUPS.map((group) => (
            <section key={group.title}>
              <h3 className="mb-2 text-xs font-semibold" style={{ color: "var(--text-mute)" }}>{group.title}</h3>
              <dl className="space-y-2">
                {group.rows.map((row) => (
                  <div key={row.keys} className="flex items-center justify-between gap-4 text-sm">
                    <dt style={{ color: "var(--text-dim)" }}>{row.does}</dt>
                    <dd>
                      <kbd className="rounded px-1.5 py-0.5 text-xs font-medium" style={{ background: "var(--surface-strong)", color: "var(--text)" }}>
                        {row.keys}
                      </kbd>
                    </dd>
                  </div>
                ))}
              </dl>
            </section>
          ))}
        </div>
      </div>
    </div>
  );
}
