import type { ReactNode } from "react";
import { X } from "lucide-react";

/**
 * A select mode's bar: how many are picked, Select all/none, the page's own
 * actions (`children`) and Done. Sticks to the bottom of the screen, above the
 * tab bar on a phone, while the grid it acts on scrolls under it.
 *
 * Shared by the Lists page and the Shelf's Library (#1090), so a select mode
 * reads and works the same wherever there is one.
 */
export function SelectionToolbar({
  count,
  allSelected,
  onToggleAll,
  onDone,
  label = "Selected titles",
  children,
}: {
  count: number;
  /** Whether everything shown is selected, which turns "Select all" into "Select none". */
  allSelected: boolean;
  onToggleAll: () => void;
  onDone: () => void;
  label?: string | undefined;
  children?: ReactNode;
}) {
  return (
    <div
      role="toolbar"
      aria-label={label}
      className="glass-surface sticky bottom-[calc(5rem+env(safe-area-inset-bottom))] z-30 mt-4 flex flex-wrap items-center gap-2 rounded-2xl border px-3 py-2 shadow-e2 sm:bottom-4"
      style={{ borderColor: "var(--border)", background: "color-mix(in srgb, var(--bg-1) 92%, transparent)" }}
    >
      <p className="min-w-0 flex-1 text-sm font-medium" style={{ color: "var(--text)" }} aria-live="polite">
        {count === 0 ? "Select titles" : `${count} selected`}
      </p>
      <button type="button" onClick={onToggleAll} className="btn-secondary btn-sm">
        {allSelected ? "Select none" : "Select all"}
      </button>
      {children}
      <button
        type="button"
        onClick={onDone}
        aria-label="Done selecting"
        className="rounded-lg p-1.5 hover:bg-[var(--surface)]"
        style={{ color: "var(--text-mute)" }}
      >
        <X className="h-4 w-4" />
      </button>
    </div>
  );
}
