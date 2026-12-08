import { useEffect, useId, useRef, useState } from "react";
import { EyeOff, Link2, MoreHorizontal, Share2, Undo2, X, type LucideIcon } from "lucide-react";
import { useEscapeKey } from "../../hooks/useEscapeKey";

/** One row of the menu: an icon, what it does, and a line on what that means. */
function MenuItem({
  icon: Icon,
  label,
  hint,
  onSelect,
}: {
  icon: LucideIcon;
  label: string;
  hint?: string | undefined;
  onSelect: () => void;
}) {
  return (
    <button
      type="button"
      onClick={onSelect}
      className="flex w-full items-start gap-3 px-3.5 py-3 text-left transition-colors hover:bg-[var(--surface)]"
    >
      <Icon className="mt-0.5 h-4 w-4 flex-none" style={{ color: "var(--text-dim)" }} aria-hidden="true" />
      <span className="min-w-0">
        <span className="block text-sm font-medium" style={{ color: "var(--text)" }}>
          {label}
        </span>
        {hint && (
          <span className="mt-0.5 block text-xs" style={{ color: "var(--text-mute)" }}>
            {hint}
          </span>
        )}
      </span>
    </button>
  );
}

/**
 * The overflow beside the panel's primary action, holding what is done to a
 * title rarely: passing it on, and for a show, dropping it or taking that back.
 *
 * Dropping was a section of its own above the episode list — a heading, two
 * lines of explanation and a button, for something done to a show once if ever.
 * It keeps its explanation here, where it costs a 50px square until asked for.
 *
 * Every title has the menu, for its link (#1111). The drop item is passed only
 * for a series, and only once its dropped state is known; offering to drop a
 * show that is already dropped is worse than the item arriving a beat late.
 *
 * A disclosure rather than `role="menu"`, as the lists control on this panel
 * is: a handful of items does not need arrow-key navigation promised for it.
 */
export function MoreActionsMenu({
  drop,
  onMarkUnwatched,
  onCopyLink,
  onShare,
}: {
  drop?: { isDropped: boolean; onToggle: () => void } | undefined;
  /** A watched film's way back to unwatched (#1112). */
  onMarkUnwatched?: (() => void) | undefined;
  onCopyLink: () => void;
  /** Only where the Web Share API exists. */
  onShare?: (() => void) | undefined;
}) {
  const [open, setOpen] = useState(false);
  const rootRef = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const panelId = useId();

  // On the shared Escape stack, above the panel's own entry: Escape closes this
  // and leaves the panel open, with focus back on the button that opened it.
  useEscapeKey(() => {
    setOpen(false);
    triggerRef.current?.focus();
  }, open);

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (e: MouseEvent) => {
      if (rootRef.current && !rootRef.current.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener("mousedown", onPointerDown);
    return () => document.removeEventListener("mousedown", onPointerDown);
  }, [open]);

  // The chosen item is about to unmount with focus on it; hand focus back to
  // the trigger, as Escape does, rather than lose it.
  const choose = (action: () => void) => () => {
    setOpen(false);
    triggerRef.current?.focus();
    action();
  };

  return (
    <div ref={rootRef} className="relative flex-none">
      <button
        ref={triggerRef}
        type="button"
        onClick={() => setOpen((v) => !v)}
        aria-label="More actions"
        title="More actions"
        aria-expanded={open}
        aria-controls={open ? panelId : undefined}
        className="btn-secondary h-[3.125rem] w-[3.125rem] rounded-2xl px-0"
      >
        <MoreHorizontal className="h-[1.125rem] w-[1.125rem]" />
      </button>
      {open && (
        <div
          id={panelId}
          role="group"
          aria-label="More actions"
          className="absolute right-0 z-30 mt-2 w-72 max-w-[calc(100vw-2.5rem)] overflow-hidden rounded-xl shadow-e2"
          style={{ background: "var(--bg-0)", border: "1px solid var(--border)" }}
        >
          {onShare && <MenuItem icon={Share2} label="Share…" onSelect={choose(onShare)} />}
          <MenuItem icon={Link2} label="Copy link" onSelect={choose(onCopyLink)} />
          {/* No confirm on either: both are undone from the toast the panel
              raises, and dropping from this same item too. */}
          {onMarkUnwatched && (
            <div style={{ borderTop: "1px solid var(--border)" }}>
              <MenuItem
                icon={EyeOff}
                label="Mark unwatched"
                hint="Removes every play of this film from your history."
                onSelect={choose(onMarkUnwatched)}
              />
            </div>
          )}
          {drop && (
            <div style={{ borderTop: "1px solid var(--border)" }}>
              <MenuItem
                icon={drop.isDropped ? Undo2 : X}
                label={drop.isDropped ? "Undrop this show" : "Drop this show"}
                hint={
                  drop.isDropped
                    ? "Puts it back in Continue Watching and up-next suggestions."
                    : "Stops it appearing in Continue Watching and up-next suggestions."
                }
                onSelect={choose(drop.onToggle)}
              />
            </div>
          )}
        </div>
      )}
    </div>
  );
}
