import { useId, useRef } from "react";
import { X, type LucideIcon } from "lucide-react";
import { useDragToDismiss } from "../hooks/useDragToDismiss";
import { useEscapeKey } from "../hooks/useEscapeKey";
import { useExitAnimation } from "../hooks/useExitAnimation";
import { useFocusTrap } from "../hooks/useFocusTrap";
import { useScrollLock } from "../hooks/useScrollLock";

export type SheetAction = {
  icon: LucideIcon;
  label: string;
  onSelect: () => void;
  danger?: boolean | undefined;
};

/**
 * What can be done to one row, as a phone's bottom sheet: the More sheet's
 * card, handle and hairline-separated rows, headed by what it acts on.
 *
 * For a list row whose actions would crowd out its own title at phone width.
 * The chosen action runs once the sheet has gone and handed focus back, so one
 * that opens a field can keep it.
 */
export function ActionSheet({
  title,
  detail,
  actions,
  onClose,
}: {
  title: string;
  detail?: string | undefined;
  actions: readonly SheetAction[];
  onClose: () => void;
}) {
  const chosen = useRef<(() => void) | null>(null);
  const { exiting, requestClose, onExitAnimationEnd } = useExitAnimation(() => {
    onClose();
    // After the commit that removes the sheet, whose focus trap returns focus
    // to the row's button on the way out.
    if (chosen.current) setTimeout(chosen.current, 0);
  });
  const sheetRef = useFocusTrap<HTMLDivElement>();
  useScrollLock();
  useEscapeKey(requestClose);
  useDragToDismiss(sheetRef, requestClose);
  const headingId = useId();

  return (
    // The scrim is the dialog's parent, as CardActionSheet's is: the focus trap
    // inerts the dialog's siblings, and an inert scrim can't be tapped.
    // eslint-disable-next-line jsx-a11y/click-events-have-key-events, jsx-a11y/no-static-element-interactions
    <div
      className={`overlay-scrim overlay-fade fixed inset-0 z-overlay ${exiting ? "overlay-exit" : ""}`}
      onClick={(event) => {
        if (event.target === event.currentTarget) requestClose();
      }}
    >
      <div
        ref={sheetRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby={headingId}
        onAnimationEnd={onExitAnimationEnd}
        className={`overlay-sheet absolute inset-x-3 bottom-0 rounded-3xl border-[0.5px] border-line bg-page-1 p-2 pt-2.5 shadow-e3 ${exiting ? "overlay-exit" : ""}`}
        style={{ marginBottom: "calc(0.75rem + env(safe-area-inset-bottom))" }}
      >
        <span aria-hidden="true" className="mx-auto mb-2 block h-1 w-9 rounded-full [background:var(--border-strong)]" />
        <div className="flex items-start justify-between gap-3 px-3 pb-2">
          <div className="min-w-0">
            <h2 id={headingId} className="truncate text-base font-semibold text-ink">
              {title}
            </h2>
            {detail && <p className="meta text-ink-mute">{detail}</p>}
          </div>
          <button
            type="button"
            onClick={requestClose}
            aria-label="Close"
            className="tap-target flex h-8 w-8 flex-none items-center justify-center rounded-full text-ink-mute focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
          >
            <X aria-hidden="true" className="h-4 w-4" />
          </button>
        </div>
        <ul>
          {actions.map(({ icon: Icon, label, onSelect, danger }, index) => (
            <li key={label} className="list-row" style={{ "--list-inset": "3.25rem" } as React.CSSProperties}>
              <button
                type="button"
                data-autofocus={index === 0 ? "" : undefined}
                onClick={() => {
                  chosen.current = onSelect;
                  requestClose();
                }}
                className={`flex min-h-[3.25rem] w-full items-center gap-3 rounded-2xl px-3 text-left text-headline transition-colors duration-fast hover:bg-[var(--surface)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus ${danger ? "text-danger" : "text-ink"}`}
              >
                <Icon aria-hidden="true" className={`h-[1.375rem] w-[1.375rem] flex-none ${danger ? "" : "text-ink-dim"}`} strokeWidth={1.9} />
                {label}
              </button>
            </li>
          ))}
        </ul>
      </div>
    </div>
  );
}
