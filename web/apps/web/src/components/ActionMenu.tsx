import { useEffect, useId, useRef, useState, type ReactNode } from "react";

/**
 * A small disclosure of buttons: a list's overflow, and a select mode's
 * "Move to…" and "Add to list…".
 */
export function ActionMenu({
  label,
  trigger,
  triggerClassName,
  placement = "below",
  children,
}: {
  label: string;
  trigger: ReactNode;
  triggerClassName: string;
  placement?: "below" | "above";
  children: (close: () => void) => ReactNode;
}) {
  const [open, setOpen] = useState(false);
  const wrapperRef = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const panelId = useId();

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (event: MouseEvent) => {
      if (!wrapperRef.current?.contains(event.target as Node)) setOpen(false);
    };
    document.addEventListener("mousedown", onPointerDown);
    return () => document.removeEventListener("mousedown", onPointerDown);
  }, [open]);

  const close = () => {
    setOpen(false);
    triggerRef.current?.focus();
  };

  return (
    <div
      ref={wrapperRef}
      className="relative"
      onKeyDown={(event) => {
        if (event.key === "Escape" && open) {
          event.stopPropagation();
          close();
        }
      }}
    >
      <button
        ref={triggerRef}
        type="button"
        aria-label={label}
        aria-expanded={open}
        aria-controls={open ? panelId : undefined}
        onClick={() => setOpen((value) => !value)}
        className={triggerClassName}
      >
        {trigger}
      </button>
      {open && (
        <div
          id={panelId}
          role="group"
          aria-label={label}
          className={`absolute right-0 z-40 max-h-72 w-56 overflow-y-auto rounded-2xl py-1 shadow-e2 ${
            placement === "above" ? "bottom-full mb-2" : "top-full mt-1"
          }`}
          style={{ background: "var(--bg-0)", borderWidth: 1, borderStyle: "solid", borderColor: "var(--border)" }}
        >
          {children(close)}
        </div>
      )}
    </div>
  );
}

/** One button in an `ActionMenu`. */
export const ACTION_MENU_ITEM =
  "flex w-full items-center gap-2 px-3 py-2.5 text-left text-sm transition-colors hover:bg-[var(--surface)] disabled:opacity-50";
