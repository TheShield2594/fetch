import { X } from "lucide-react";
import { useFocusTrap } from "../hooks/useFocusTrap";
import { useEscapeKey } from "../hooks/useEscapeKey";
import { CARD_SHORTCUTS } from "../utils/cardKeys";
import { GO_TO_SHORTCUTS } from "../utils/goToShortcuts";
import { SingleKeyShortcutsSwitch } from "./SingleKeyShortcutsSwitch";
import { SECTION_TITLE } from "./typography";

const IS_MAC = typeof navigator !== "undefined" && /Mac|iPhone|iPad/.test(navigator.platform);

/** Everywhere in the app, the pages to go to, then on a focused card. */
const GROUPS: { title: string; rows: readonly { keys: string; does: string }[] }[] = [
  {
    title: "Anywhere",
    rows: [
      { keys: IS_MAC ? "⌘ K" : "Ctrl K", does: "Search and go to anything" },
      { keys: "/", does: "Search" },
      { keys: "?", does: "Show these shortcuts" },
      { keys: "Esc", does: "Close a panel or dialog" },
    ],
  },
  {
    title: "Go to (G, then a letter)",
    rows: GO_TO_SHORTCUTS.map((shortcut) => ({ keys: `G ${shortcut.key.toUpperCase()}`, does: shortcut.label })),
  },
  { title: "On a focused card", rows: CARD_SHORTCUTS },
];

/** The sheet itself, fetched the first time "?" opens it. */
export function ShortcutsSheetDialog({ onClose }: { onClose: () => void }) {
  const dialogRef = useFocusTrap<HTMLDivElement>();
  useEscapeKey(onClose);

  return (
    <div className="overlay-scrim overlay-fade fixed inset-0 z-overlay-nested flex items-center justify-center p-4" onClick={onClose}>
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby="shortcuts-title"
        tabIndex={-1}
        className="glass-surface overlay-dialog w-full max-w-md rounded-3xl border p-6 shadow-e3 border-line bg-page-0"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="mb-4 flex items-center justify-between gap-3">
          <h2 id="shortcuts-title" className={`${SECTION_TITLE} text-ink`}>Keyboard shortcuts</h2>
          <button type="button" onClick={onClose} aria-label="Close" className="tap-target flex-none rounded-lg p-1 hover:opacity-80 text-ink-mute">
            <X className="h-4 w-4" />
          </button>
        </div>
        <div className="space-y-5">
          {GROUPS.map((group) => (
            <section key={group.title}>
              <h3 className="mb-2 text-xs font-semibold text-ink-mute">{group.title}</h3>
              <dl className="space-y-2">
                {group.rows.map((row) => (
                  <div key={row.keys} className="flex items-center justify-between gap-4 text-sm">
                    <dt className="text-ink-dim">{row.does}</dt>
                    <dd>
                      <kbd className="rounded px-1.5 py-0.5 text-xs font-medium bg-surface-strong text-ink">
                        {row.keys}
                      </kbd>
                    </dd>
                  </div>
                ))}
              </dl>
            </section>
          ))}
        </div>
        <div className="mt-5 border-t pt-4 border-line">
          <SingleKeyShortcutsSwitch id="shortcuts_single_key" />
        </div>
        {/* The palette has no button on a phone, by design (#1294). */}
        <p className="mt-5 text-xs text-ink-mute">
          {IS_MAC ? "⌘ K" : "Ctrl K"} is keyboard only. On a phone, use the Search tab.
        </p>
      </div>
    </div>
  );
}
