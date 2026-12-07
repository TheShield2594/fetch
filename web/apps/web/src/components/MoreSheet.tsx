import { useEffect, useRef } from "react";
import { Link } from "react-router";
import { useIsKidsProfile } from "../hooks/useProfile";
import { useExitAnimation } from "../hooks/useExitAnimation";
import { useEscapeKey } from "../hooks/useEscapeKey";
import { useFocusTrap } from "../hooks/useFocusTrap";
import { useScrollLock } from "../hooks/useScrollLock";
import { useDragToDismiss } from "../hooks/useDragToDismiss";
import { isNavItemActive as isItemActive, MORE_NAV_ITEMS } from "./navDestinations";

/**
 * The tab bar's More sheet: every destination past its four tabs.
 *
 * `prefetch` is routePrefetch's prefetchRoute, handed down by the tab bar
 * rather than imported: imported here, it split utils/calendarDate out of the
 * entry into a chunk of its own on the cold-start path.
 */
export function MoreSheet({
  open,
  pathname,
  onClose,
  prefetch,
}: {
  open: boolean;
  pathname: string;
  onClose: () => void;
  prefetch: (path: string) => void;
}) {
  // No Settings row for a kids profile: see KidsGate.
  const isKids = useIsKidsProfile();
  const firstLinkRef = useRef<HTMLAnchorElement>(null);
  const { exiting, requestClose, onExitAnimationEnd } = useExitAnimation(onClose);

  // This sheet declared `aria-modal="true"` while trapping nothing — alone among
  // the app's overlays, all of which share these three hooks. Tab walked straight
  // out into the page the attribute had just declared inert, and on touch the page
  // scrolled behind it. It is the nav surface for five of the app's mobile
  // destinations, so it is also the overlay that got out of a keyboard user's way
  // least willingly.
  const sheetRef = useFocusTrap<HTMLDivElement>();
  useScrollLock();
  // Was a bare `window` keydown listener, which fires for every open overlay at
  // once. useEscapeKey is the modal stack: only the topmost handler runs.
  useEscapeKey(requestClose);
  // Dragged down from anywhere on it, the handle included, it goes (#1077).
  useDragToDismiss(sheetRef, requestClose);

  useEffect(() => {
    firstLinkRef.current?.focus();
  }, []);

  // Its history entry went (Back, or a row's page replacing it): play the exit.
  useEffect(() => {
    if (!open) requestClose();
  }, [open, requestClose]);

  return (
    <div className="fixed inset-0 z-overlay sm:hidden" role="dialog" aria-modal="true" aria-label="More destinations">
      <button
        type="button"
        aria-label="Close menu"
        onClick={requestClose}
        className={`overlay-scrim overlay-fade absolute inset-0 h-full w-full ${exiting ? "overlay-exit" : ""}`}
      />
      {/*
       * A card of its own, inset from the edges, rather than a panel welded to
       * the bottom of the screen — the same move the tab bar makes, and for the
       * same reason: the sheet is over the page, not part of its frame. The
       * grab handle is what the platform puts at the top of one.
       */}
      <div
        ref={sheetRef}
        className={`overlay-sheet absolute inset-x-3 bottom-0 rounded-3xl p-2 pt-2.5 shadow-e3 ${exiting ? "overlay-exit" : ""}`}
        onAnimationEnd={onExitAnimationEnd}
        style={{
          background: "var(--bg-1)",
          border: "0.5px solid var(--border)",
          marginBottom: "calc(0.75rem + env(safe-area-inset-bottom))",
        }}
      >
        <span
          aria-hidden="true"
          className="mx-auto mb-2 block h-1 w-9 rounded-full"
          style={{ background: "var(--border-strong)" }}
        />
        <ul>
          {(isKids ? MORE_NAV_ITEMS.filter((item) => !item.adultOnly) : MORE_NAV_ITEMS).map((item, index) => {
            const Icon = item.icon;
            const isActive = isItemActive(item, pathname);
            return (
              // The rows are one list, hairline-separated and inset past the
              // icon column, rather than five floating pills — see `.list-row`.
              <li key={item.to} className="list-row" style={{ "--list-inset": "3.25rem" } as React.CSSProperties}>
                <Link
                  ref={index === 0 ? firstLinkRef : undefined}
                  to={item.to}
                  // In place of the sheet's history entry, so Back from the
                  // page returns to where the sheet was opened, not to it.
                  replace
                  // Navigation happens on the click; the sheet slides out over
                  // the destination page.
                  onClick={requestClose}
                  onTouchStart={() => prefetch(item.to)}
                  onPointerEnter={() => prefetch(item.to)}
                  aria-current={isActive ? "page" : undefined}
                  className="flex min-h-[3.25rem] items-center gap-3 rounded-2xl px-3 text-headline transition-colors focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
                  style={{ color: isActive ? "var(--accent-text)" : "var(--text)" }}
                >
                  <Icon
                    className="h-[1.375rem] w-[1.375rem] flex-none"
                    strokeWidth={1.9}
                    // Neutral glyphs, like the rows' words: red is "you are
                    // here", so only the current page's icon takes it.
                    style={{ color: isActive ? "var(--accent-text)" : "var(--text-dim)" }}
                  />
                  {item.label}
                </Link>
              </li>
            );
          })}
        </ul>
      </div>
    </div>
  );
}
