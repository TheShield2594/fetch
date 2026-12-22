import { lazy, Suspense, useRef, useState, type MouseEvent } from "react";
import { Link, useNavigate } from "react-router";
import { crossfadeLinkClick, prefersReducedMotion } from "../utils/viewTransition";
import { MoreHorizontal } from "lucide-react";
import { isNavItemActive as isItemActive, MORE_NAV_ITEMS, PRIMARY_NAV_ITEMS } from "./navDestinations";
import { prefetchRoute } from "../utils/routePrefetch";
import { hasPendingFocus } from "../hooks/useFocusTrap";
import { useHistoryOverlay } from "../hooks/useHistoryOverlay";
import { useTranslation } from "react-i18next";

export { MORE_NAV_ITEMS, PRIMARY_NAV_ITEMS };

// The sheet is fetched the first time More is approached (a touch, a hover, a
// focus) rather than on every cold start: most visits never open it.
const loadMoreSheet = () => import("./MoreSheet");
const MoreSheet = lazy(() => loadMoreSheet().then((m) => ({ default: m.MoreSheet })));

/**
 * A tap on the tab you are already on goes back to the top of the page, as it
 * does in every app with a tab bar. Already there, the link does what it always
 * did: it opens the tab's own root (out of a list, or a filtered Shelf).
 */
function scrollToTopInstead(event: MouseEvent<HTMLAnchorElement>, to: string, pathname: string): boolean {
  const plain = event.button === 0 && !event.metaKey && !event.ctrlKey && !event.shiftKey && !event.altKey;
  if (!plain || to !== pathname || window.scrollY <= 0) return false;
  event.preventDefault();
  window.scrollTo({ top: 0, behavior: prefersReducedMotion() ? "auto" : "smooth" });
  return true;
}

// `px-1` on each tab is the gap between two labels: without it, a label as wide
// as its slot sat flush against its neighbour's. Half that under 360px, where
// the whole gap cost "Discover" its last two letters.
const TAB_CLASSES =
  "relative flex min-w-0 flex-1 flex-col items-center justify-center gap-[3px] rounded-full px-0.5 py-2 text-2xs min-[360px]:px-1 leading-none transition-[color,transform] duration-fast active:scale-95 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus";

/**
 * The floating tab bar.
 *
 * It used to be a full-width band pinned to the bottom edge with a hairline
 * along the top of it — a toolbar, which is a different piece of furniture. The
 * bar the platform floats is a rounded pill inset from all three edges with the
 * page visibly running underneath it, and the difference is not decoration: an
 * edge-to-edge band cuts the screen off at a line, and a floating one says the
 * content continues and this is on top of it.
 *
 * Two things carry that:
 *
 *   The glass. `.bar-glass` (see index.css) — a translucent tint over a blur
 *   with saturation, so the colour of whatever is scrolling behind it comes
 *   through. This is the surface the effect was invented for.
 *
 *   The fade. A gradient from transparent to the page colour, tall enough to
 *   cover the bar and the gap under it, so content dissolves as it passes
 *   behind rather than sliding out from under a hard edge.
 *
 * The sliding marker is gone with the band. There is no underline under a
 * selected tab on the platform: the accent tint on the icon and the label *is*
 * the selection, and a marker that slid between five slots was a second answer
 * to a question the colour had already answered.
 */
export function MobileTabBar({ pathname }: { pathname: string }) {
  const { t } = useTranslation();
  // Open is a history entry, so Back closes the sheet (#1075). Mounted from
  // the moment it opens until its exit has played, which can outlast the entry.
  const more = useHistoryOverlay("more");
  const [moreMounted, setMoreMounted] = useState(more.isOpen);
  const [wasOpen, setWasOpen] = useState(more.isOpen);
  if (more.isOpen !== wasOpen) {
    setWasOpen(more.isOpen);
    if (more.isOpen) setMoreMounted(true);
  }
  const navigate = useNavigate();
  const moreButtonRef = useRef<HTMLButtonElement>(null);
  const moreActive = MORE_NAV_ITEMS.some((item) => isItemActive(item, pathname));

  const closeMore = () => {
    setMoreMounted(false);
    // Gone already if Back closed it, or a row replaced it with its page.
    more.close();
    // Send focus back to the tab that opened the sheet rather than dropping it
    // at the top of the document — unless a row was followed: then the new
    // page takes it once the sheet is gone (#1061).
    if (!hasPendingFocus()) moreButtonRef.current?.focus();
  };

  // --accent-text, not --accent: the label is text on the bar, and on the light
  // theme --accent measures 2.2:1 there against 5.5:1 for --accent-text.
  const tabColour = (isActive: boolean) => (isActive ? "text-accent-text" : "text-ink-dim");

  return (
    <>
      {moreMounted && (
        <Suspense fallback={null}>
          <MoreSheet open={more.isOpen} pathname={pathname} onClose={closeMore} prefetch={prefetchRoute} />
        </Suspense>
      )}

      {/* The fade. Purely paint — it takes no clicks, and it is a sibling of
          the bar rather than a shadow on it so it can be much taller than the
          bar without the bar growing a halo. */}
      <div
        aria-hidden="true"
        // Solid by the bar's top edge, so a poster's caption passing under
        // it is gone rather than cut in half behind the glass.
        className="pointer-events-none fixed inset-x-0 bottom-0 z-header h-36 sm:hidden [background:linear-gradient(180deg,transparent,color-mix(in_srgb,var(--bg-0)_85%,transparent)_45%,var(--bg-0)_75%)]"
      />

      <nav
        aria-label={t("shell.mobileTabBar.label")}
        className="fixed z-rail flex items-center sm:hidden"
        // 0.75rem clear of the safe area, which on a phone with a home
        // indicator is the gap the platform leaves under a floating bar and on
        // one without it is simply a margin.
        //
        // The side insets are `max()` rather than an addition: they are zero in
        // portrait, which is the only orientation this bar is shown in today,
        // so the bar keeps its 0.75rem margin and the rule only does something
        // if the breakpoint ever lets the bar meet a notch.
        style={{
          bottom: "calc(0.75rem + env(safe-area-inset-bottom))",
          left: "max(0.75rem, env(safe-area-inset-left))",
          right: "max(0.75rem, env(safe-area-inset-right))",
        }}
      >
        <div className="bar-glass flex h-16 min-w-0 flex-1 items-stretch rounded-full px-1.5">
          {PRIMARY_NAV_ITEMS.map((item) => {
            const Icon = item.icon;
            const isActive = isItemActive(item, pathname);
            return (
              <Link
                key={item.to}
                to={item.to}
                aria-current={isActive ? "page" : undefined}
                className={`${TAB_CLASSES} ${isActive ? "font-semibold" : "font-medium"} ${tabColour(isActive)}`}
                // Touch-down leads the click by ~100 ms, and on a warm
                // connection that is most of the chunk fetch. The idle pass in
                // App.tsx has usually beaten us here; this covers the taps that
                // come first.
                onTouchStart={() => prefetchRoute(item.to)}
                // A crossfade between the two pages where the browser has one
                // (#1096); a plain navigation everywhere else.
                onClick={(e) => {
                  if (!scrollToTopInstead(e, item.to, pathname)) crossfadeLinkClick(e, item.to, () => void navigate(item.to));
                }}
              >
                <Icon className="h-6 w-6 flex-none" strokeWidth={isActive ? 2.1 : 1.9} />
                {/* `min-w-0` on the tab plus `truncate` here means a label
                    gives way before the bar can outgrow the viewport. */}
                <span className="max-w-full truncate">{t(item.labelKey)}</span>
              </Link>
            );
          })}

          <button
            ref={moreButtonRef}
            type="button"
            onClick={more.open}
            onTouchStart={() => void loadMoreSheet()}
            onPointerEnter={() => void loadMoreSheet()}
            onFocus={() => void loadMoreSheet()}
            aria-haspopup="dialog"
            aria-expanded={more.isOpen}
            className={`${TAB_CLASSES} ${moreActive ? "font-semibold" : "font-medium"} ${tabColour(moreActive)}`}
          >
            <MoreHorizontal className="h-6 w-6 flex-none" strokeWidth={moreActive ? 2.1 : 1.9} />
            <span className="max-w-full truncate">{t("shell.mobileTabBar.more")}</span>
          </button>
        </div>

      </nav>
    </>
  );
}
