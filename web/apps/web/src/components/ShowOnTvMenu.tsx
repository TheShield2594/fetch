import { lazy, Suspense, useEffect, useId, useRef, useState } from "react";
import { Tv } from "lucide-react";
import { DotSpinner } from "./DotSpinner";
import type { CatalogList } from "../api";

// The panel brings the Home folders merge and the TV settings it labels
// conflicts with, which the Lists page has no other use for: it loads on the
// first open rather than with the page.
const ShowOnTvPanel = lazy(() => import("./ShowOnTvPanel").then((m) => ({ default: m.ShowOnTvPanel })));

/**
 * "Show on TV" on a list's header: one click to a list's place on the TV's
 * Home and in Stremio, which took a trip through two settings pages before
 * (#1012). The button is lit while the list is in either.
 */
export function ShowOnTvMenu({
  list,
  fullLoads,
  className,
  onChanged,
}: {
  list: CatalogList;
  /** Moves each time the page applies a full lists answer from the server; see ShowOnTvPanel. */
  fullLoads?: number | undefined;
  className: string;
  onChanged: () => void;
}) {
  const [open, setOpen] = useState(false);
  // Mounted on the first open and kept: see ShowOnTvPanel.
  const [opened, setOpened] = useState(false);
  const wrapperRef = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const panelId = useId();
  const onTv = Boolean(list.onTvHome || list.stremioCatalog);

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (event: MouseEvent) => {
      if (!wrapperRef.current?.contains(event.target as Node)) setOpen(false);
    };
    document.addEventListener("mousedown", onPointerDown);
    return () => document.removeEventListener("mousedown", onPointerDown);
  }, [open]);

  return (
    <div
      ref={wrapperRef}
      className="relative"
      onKeyDown={(event) => {
        if (event.key === "Escape" && open) {
          event.stopPropagation();
          setOpen(false);
          triggerRef.current?.focus();
        }
      }}
    >
      <button
        ref={triggerRef}
        type="button"
        aria-expanded={open}
        aria-controls={opened ? panelId : undefined}
        onClick={() => {
          setOpened(true);
          setOpen((value) => !value);
        }}
        className={`${className} ${onTv ? "text-accent-text" : ""}`}
        // The words go below `sm`, where the header has no room for them; the name stays.
        aria-label="Show on TV"
        title={onTv ? "On your TV" : "Show on TV"}
      >
        <Tv className="h-4 w-4" aria-hidden="true" />
        <span className="hidden sm:inline">Show on TV</span>
      </button>
      {opened && (
        <div
          id={panelId}
          role="group"
          aria-label="Show on TV"
          hidden={!open}
          className="absolute right-0 top-full z-40 mt-1 w-72 max-w-[calc(100vw-2rem)] rounded-2xl shadow-e2"
          style={{ background: "var(--bg-0)", borderWidth: 1, borderStyle: "solid", borderColor: "var(--border)" }}
        >
          <Suspense
            fallback={
              <p className="flex items-center gap-2 px-4 py-3 text-sm" style={{ color: "var(--text-mute)" }}>
                <DotSpinner size={16} /> Loading…
              </p>
            }
          >
            <ShowOnTvPanel list={list} fullLoads={fullLoads} onChanged={onChanged} />
          </Suspense>
        </div>
      )}
    </div>
  );
}
