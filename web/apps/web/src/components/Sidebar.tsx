import { type ReactNode, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { Link, NavLink, useLocation, useNavigate } from "react-router";
import { crossfadeLinkClick } from "../utils/viewTransition";
import { List, Pin, PinOff } from "lucide-react";
import { NAV_DESTINATIONS } from "./navDestinations";
import { api, type CatalogList } from "../api";
import { BrandMark, BrandWordmark } from "./BrandMark";
import { healthDotClass, worstHealthLabel, worstHealthTone } from "./settings/health";
import { isShownList, listDisplayName, listTint, orderListsForRail } from "./sidebar-data";
import { SharedRailLists } from "./SidebarSharedLists";
import { useCachedState } from "../hooks/useCachedState";
import { isFresh } from "../utils/dataCache";
import { useMediaQuery } from "../hooks/useMediaQuery";
import { useSettingsHealth } from "../hooks/useSettingsHealth";
import { useIsKidsProfile } from "../hooks/useProfile";
import { prefetchRoute } from "../utils/routePrefetch";
import { useExitAnimation } from "../hooks/useExitAnimation";
import { RAIL_LABEL_FADE, railLabelStyle } from "../utils/railLabel";
import { useTranslation } from "react-i18next";
import { cacheKeys, storageKeys } from "../utils/cacheKeys";

/*
 * The destinations: six places to look at what you watch.
 *
 * What you have (Shelf), what you might want (Discover), what you're looking
 * for (Search), what's coming (Calendar), what you've watched (History) and
 * what it adds up to (Stats). History sits here rather than under a "manage"
 * heading because the watch record is one of the things the app is *for*, not
 * an admin screen beside Collections and Profiles.
 *
 * Read from NAV_DESTINATIONS, whose order is this rail's (#1072); Lists, which
 * comes next there, is drawn as its own row below.
 */
export const SIDEBAR_NAV_ITEMS = NAV_DESTINATIONS.slice(0, 6).map((item) => ({ ...item, end: item.end ?? false }));

/**
 * The last group: where you go to *change* things, as opposed to the six
 * above, which are places to look at them. The TV leads it — managing the TV
 * is half of what the website is for, and it was the third group inside
 * Settings — and Settings closes the column, where a source list keeps it.
 * Profiles are managed in Settings → Profiles, reached from the profile menu in
 * the footer.
 */
export const SIDEBAR_MANAGE_ITEMS = NAV_DESTINATIONS.filter((item) => item.adultOnly).map((item) => ({ ...item, end: item.end ?? false }));

/**
 * Where the rail opens pinned unless someone has said otherwise: from `lg` up,
 * and from `md` up on a touch screen (#1076). A collapsed rail names its icons
 * only in hover tooltips, which a finger never raises, so a tablet got a column
 * of unlabelled icons.
 */
const PIN_BY_DEFAULT_QUERY = "(min-width: 1024px), (min-width: 768px) and (pointer: coarse)";

/**
 * Whether the rail starts pinned: what the person last chose, or — if they have
 * never touched the pin — open from `lg` up, where there is room for labels
 * beside the page, and collapsed below it, where there isn't.
 *
 * Collapsed by default everywhere was the wrong way round on a desktop: a
 * column of icons that only says what it holds on hover, floating over the
 * first 240px of the page every time it does.
 */
export function initialPinned(): boolean {
  try {
    const stored = localStorage.getItem(PIN_KEY);
    if (stored === "1") return true;
    if (stored === "0") return false;
  } catch {
    // Storage blocked: fall through to the width.
  }
  return typeof window !== "undefined" && typeof window.matchMedia === "function"
    ? window.matchMedia(PIN_BY_DEFAULT_QUERY).matches
    : false;
}

/**
 * #1064: a browser with site storage blocked (privacy mode, or cookies turned
 * off) throws on these calls instead of silently storing nothing, and the pin
 * write sat in the click handler — so the failure reached the person as a
 * button that broke the app instead of pinning the rail. The rail is
 * navigation: it has to keep working without persistence, and a write that
 * cannot happen is dropped, not the interaction that asked for it.
 */
const safeSet = (key: string, value: string) => {
  try {
    localStorage.setItem(key, value);
  } catch {
    // Storage blocked — the write is lost, not the click.
  }
};

/**
 * Every row in the rail is the same box — 30px tall, 7px radius, 13px label,
 * a 17px leading glyph — whether it is a route, a list or a source. Written
 * once here because a source list that draws its three kinds of row at three
 * slightly different heights stops reading as one column. Under a finger the
 * rows are 44px (`.rail-row` in index.css, #1076); the footer's pin and
 * profile rows take the same class.
 */
const RAIL_ROW =
  "rail-row group relative flex items-center gap-2.5 rounded-lg px-2.5 py-[0.4375rem] text-footnote transition-colors focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset";

/** The label over a group. Sentence case, and it fades out with the labels it heads. */
function RailSectionLabel({ children, expanded }: { children: string; expanded: boolean }) {
  return (
    <p
      className={`px-2.5 pb-1 pt-4 text-2xs font-semibold ${RAIL_LABEL_FADE}`}
      // Quaternary rather than the secondary the rows take: a heading that
      // competes with the rows under it is a row.
      style={{ color: "var(--text-mute)", ...railLabelStyle(expanded) }}
      // A heading over a column of unlabelled icons names nothing, and a
      // screen reader should not read one out while the rail is a rail.
      aria-hidden={!expanded}
    >
      {children}
    </p>
  );
}

export const PIN_KEY = storageKeys.sidebarPinned;
const HINT_KEY = storageKeys.sidebarHintSeen;
const HINT_AUTO_DISMISS_MS = 15000;

/**
 * The desktop source-list rail (hidden below `sm`, where the tab bar navigates
 * instead): the primary navigation rows with a sliding selection marker,
 * tooltips on the collapsed icons, keyboard-focus-to-expand, a pin toggle
 * persisted to localStorage, and a one-time hint that points at the pin.
 */
export function Sidebar({
  pinned,
  onPinnedChange,
  profileMenu,
}: {
  pinned: boolean;
  onPinnedChange: (pinned: boolean) => void;
  /** The footer's profile control, given whether the rail is showing labels. */
  profileMenu?: ((expanded: boolean) => ReactNode) | undefined;
}) {
  /*
   * Pointer hover no longer opens the rail. It used to, after 200ms, and the
   * open rail floated over the left 240px of the page — the Shelf's title and
   * first card — every time the cursor crossed to the edge of the window. Each
   * icon names itself in a tooltip instead, and the pin is how to keep labels.
   *
   * Keyboard focus still opens it: a tooltip needs a pointer, and without the
   * labels a keyboard user tabbing through would meet a column of bare icons.
   * Only *visible* focus counts, so a mouse click on a row (which focuses it
   * too) doesn't throw the rail open over the page it is navigating to.
   */
  const { t } = useTranslation();
  const [focused, setFocused] = useState(false);
  // One-time discovery hint: that the rail can be pinned open is invisible
  // until someone finds the control, so surface it once, then never again.
  const [showHint, setShowHint] = useState(false);
  // The tip fades out as it fades in, rather than vanishing in a frame (#1094).
  const hint = useExitAnimation(() => setShowHint(false));
  const hintSeenRef = useRef(true);
  const hintTimerRef = useRef<ReturnType<typeof setTimeout>>(undefined);
  // Read once: the tip is about the state the rail was found in, and re-reading
  // `pinned` would resurrect it the first time someone unpins.
  const pinnedAtMountRef = useRef(pinned);
  // Matches the `hidden sm:flex` this component styles itself with.
  const railVisible = useMediaQuery("(min-width: 640px)");
  // A finger can't point at anything, so the tip doesn't ask it to (#1076).
  const touch = useMediaQuery("(pointer: coarse)");
  const hintText = touch
    ? t("shell.sidebar.tipTouch")
    : t("shell.sidebar.tipPointer");
  const expanded = pinned || focused;

  /*
   * The two things the rail shows that aren't routes.
   *
   * Lists share the Lists page's own cache key, so arriving there paints in the
   * first frame and a list renamed or deleted on that page updates the rail
   * without either of them knowing about the other — `useCachedState`
   * broadcasts on write. The fetch is the rail's own because the rail is on
   * screen long before anyone visits /lists.
   *
   * Health comes from the shell's provider, which the Settings page reads too;
   * see the note there for why it is one report rather than two.
   *
   * Both are gated on the rail actually being on screen. Below `sm` this
   * component is `display: none` and the tab bar navigates instead, so a phone
   * pays for neither.
   */
  const [lists, setLists] = useCachedState<CatalogList[]>(cacheKeys.listsAll, []);
  const { sections: health } = useSettingsHealth();
  // The same rule the Lists index uses (#991): a row per list, but not the
  // empty collection, which nobody made and nothing can be done with yet.
  const railLists = useMemo(() => orderListsForRail(lists.filter(isShownList)), [lists]);
  // A kids profile is kept out of Settings (see KidsGate), so the rail drops
  // the Settings row.
  const isKids = useIsKidsProfile();
  // How the household's sign-ins and keys are doing is one dot on Settings,
  // shown only when something wants a look: not a section of every page.
  const worst = worstHealthTone(health);
  // #1016: lists shared with this profile. Their rows ask for them once the
  // rail opens (see SidebarSharedLists); this reads what they wrote.
  const [sharedRailLists] = useCachedState<CatalogList[]>(cacheKeys.listsShared, []);


  useEffect(() => {
    if (!railVisible) return;
    // The Lists page or a nav-link warm-up answered this moments ago (#976).
    if (isFresh(cacheKeys.listsAll)) return;
    const controller = new AbortController();
    // Silent on failure: the rail is chrome, and a column of lists that failed
    // to load should be an absent section, not an error message parked beside
    // every page in the app. The Lists page reports its own failures.
    void api
      .getLists(controller.signal)
      // The rail asks for the light summary (no covers), but the cache entry is
      // the Lists page's too: keep the covers it already has rather than
      // blanking them until that page fetches again, and its TV badges, which
      // only come with covers.
      .then((res) =>
        setLists((previous) => {
          const before = new Map(previous.map((list) => [list.id, list]));
          return res.lists.map((list) => {
            const kept = before.get(list.id);
            // Fields the summary leaves out (the TV badges) stay as they were.
            return kept ? { ...kept, ...list, ...(kept.covers?.length && { covers: kept.covers }) } : list;
          });
        })
      )
      .catch(() => {});
    return () => controller.abort();
  }, [railVisible, setLists]);

  // One marker for the whole rail, moved to the active item — rather than one
  // per item, mounted and unmounted, which teleported the rail's only piece of
  // state from wherever it was to wherever it now belongs. Measured off the
  // active link rather than derived from the index, so it stays correct if an
  // item's height ever stops matching its neighbours'.
  //
  // The mechanism is unchanged and the shape is not: it was a 3px bar down the
  // leading edge, and a source list on the platform selects a row by filling
  // it. A rule beside a row is a margin note about it; a fill is the row being
  // the one you are on, and it is also the only treatment that still reads once
  // the rail is collapsed to icons.
  const navRef = useRef<HTMLElement>(null);
  const location = useLocation();
  const navigate = useNavigate();
  /*
   * Which row is the page you are on — computed here rather than left to
   * `NavLink`, because `NavLink` matches the pathname and nothing else.
   *
   * The list rows differ only by their query string, so every one of them
   * matched `/lists` and announced itself as the current page at once; `end`
   * did not save the "All Lists" row either, since it narrows the *path* and
   * has no opinion about `?list=`. Three rows carrying `aria-current="page"`
   * is three answers to "where am I", and the marker — which takes the first
   * one it finds — parked on the wrong row.
   */
  const onListsRoute = location.pathname === "/lists";
  const openListId = onListsRoute ? new URLSearchParams(location.search).get("list") : null;
  // The open list's own row only exists while the rail is open and the list is
  // in it; otherwise the Lists row is where you are.
  const openListRowShown =
    expanded && openListId !== null && [...railLists, ...sharedRailLists].some((list) => list.id === openListId);
  const listsRowCurrent = onListsRoute && !openListRowShown;
  const [marker, setMarker] = useState<{ top: number; height: number; instant: boolean } | null>(null);
  // The rail opening or closing moves rows (the list rows come and go); the
  // marker jumps with them rather than sliding, which read as the selection
  // changing (#1094). Only a change of page slides it.
  const lastExpandedRef = useRef(expanded);
  useLayoutEffect(() => {
    const resizing = lastExpandedRef.current !== expanded;
    lastExpandedRef.current = expanded;
    // NavLink writes aria-current on whichever link matched, which spares us
    // re-implementing its `end`/trailing-slash rules to find the same one.
    const active = navRef.current?.querySelector<HTMLElement>('a[aria-current="page"]');
    setMarker(active ? { top: active.offsetTop, height: active.offsetHeight, instant: resizing } : null);
    // The search string as well as the path: the list rows differ only by
    // `?list=`, so moving between two of them is a navigation that changes
    // which row is current without changing the pathname at all.
    //
    // `railVisible` too: below `sm` the whole rail is `display: none`, where
    // every offset measures zero. Widening the window past 640px is not a
    // navigation, so without this the rail would appear with its marker still
    // holding those zeroes until the next route change.
    //
    // `expanded` and the lists too: the list rows come and go with
    // the rail opening, which moves every row below them.
    //
    // `isKids` as well: a kids profile's rail has no Settings row, and the
    // profile lands after the rail has measured, so the marker would otherwise
    // stay where that row was.
    //
    // `touch` because the rows are 44px under a coarse pointer and 30px under
    // a fine one (#1076): a pointer change moves every row.
  }, [location.pathname, location.search, railVisible, expanded, railLists.length, sharedRailLists.length, isKids, touch]);

  useEffect(() => {
    // #1064: a read that cannot happen at all counts as seen — the alternative
    // is a discovery tip that re-appears on every load, on a device that
    // cannot record its dismissal. A key that is merely missing is the
    // ordinary first visit, and still shows the tip once.
    try {
      hintSeenRef.current = localStorage.getItem(HINT_KEY) === "1";
    } catch {
      hintSeenRef.current = true;
    }
  }, []);

  useEffect(() => {
    // Shown unprompted rather than on first hover-expand, which was the bug:
    // the tip explaining that hovering expands the rail could only be read by
    // someone who had already discovered that hovering expands the rail. It
    // renders beside the rail, so the collapsed state doesn't clip it.
    //
    // Gated on the rail being on screen at all — below `sm` this component is
    // `display: none` and the bottom tab bar navigates instead, so firing here
    // would spend a one-time tip on a viewport that never showed it. A rail
    // already pinned when the app loaded needs no tip about pinning it either.
    if (!railVisible || hintSeenRef.current || pinnedAtMountRef.current) return;
    setShowHint(true);
    hintSeenRef.current = true;
    safeSet(HINT_KEY, "1");
    // A discovery tip is not an alert — let it retire on its own if it is
    // ignored, rather than leaving a card parked over the page forever.
    hintTimerRef.current = setTimeout(hint.requestClose, HINT_AUTO_DISMISS_MS);
  }, [railVisible, hint.requestClose]);

  useEffect(() => () => {
    clearTimeout(hintTimerRef.current);
  }, []);

  const dismissHint = () => {
    clearTimeout(hintTimerRef.current);
    hint.requestClose();
    hintSeenRef.current = true;
    safeSet(HINT_KEY, "1");
  };

  const handleFocus = (event: React.FocusEvent<HTMLElement>) => {
    // `:focus-visible` is the browser's own answer to "did this come from the
    // keyboard". jsdom doesn't implement the selector, so a throw counts as yes.
    let visible: boolean;
    try {
      visible = event.target.matches(":focus-visible");
    } catch {
      visible = true;
    }
    if (visible) setFocused(true);
  };

  // React's onFocus/onBlur are focusin/focusout, so they also fire as focus
  // moves between two controls inside the rail. That is not focus leaving, and
  // collapsing on it would snap the labels shut mid-traversal.
  const handleBlur = (event: React.FocusEvent<HTMLElement>) => {
    if (event.relatedTarget instanceof Node && event.currentTarget.contains(event.relatedTarget)) return;
    setFocused(false);
  };

  const togglePin = () => {
    const next = !pinned;
    onPinnedChange(next);
    safeSet(PIN_KEY, next ? "1" : "0");
    // #1068: any pin toggle means the person already knows the pin exists —
    // not just the one made from the tip. Someone who loads with the rail
    // pinned never sees the tip (it isn't offered to a pinned rail), so
    // their unpin used to leave the one-time key unwritten, and the next
    // load explained a feature they had just used unprompted.
    hintSeenRef.current = true;
    safeSet(HINT_KEY, "1");
    // When the tip happens to be up, this still clears its timer and hides
    // its card — that part was already right.
    if (showHint) dismissHint();
  };

  return (
    <aside
      // Named because the Lists page has a complementary landmark of its own,
      // and two unnamed ones are indistinguishable in a landmark list.
      aria-label={t("shell.sidebar.label")}
      className="fixed inset-y-0 left-0 z-rail hidden sm:flex"
      onFocus={handleFocus}
      onBlur={handleBlur}
    >
      {/*
       * The expand/collapse animates `width`, a layout property, which is the
       * deliberate exception to "animate transform/opacity only". A transform
       * can't stand in here: the icons are pinned to the rail's leading edge and
       * stay visible while collapsed, so translating the panel would slide them
       * off screen, and the collapsed rail has to physically occupy 4rem or it
       * would sit over the page's content instead of beside it. The reflow is
       * bounded — one column of rows, `duration-base`, off a pin or focus — and the
       * page itself doesn't move (App.tsx's `sidebarPad` reserves the footprint
       * and the expanded rail floats over content on its shadow). Named as
       * `transition-[width]`, not `transition-all`, so nothing else eases with it.
       */}
      <div
        className="glass-surface flex h-full flex-col overflow-hidden py-3 backdrop-blur-xl transition-[width] duration-base"
        style={{
          // In landscape on a notched phone the rail's left edge is under the
          // sensor housing. The material runs all the way to the physical edge
          // — a translucent pane that stops short of it would show the page
          // through the gap — and the rows are held clear of the housing
          // instead, with the rail widened by the same inset so the visible
          // rail is the width it has always been. App.tsx's `sidebarPad`
          // reserves the same widened footprint.
          width: `calc(${expanded ? "15rem" : "4rem"} + env(safe-area-inset-left))`,
          paddingLeft: "env(safe-area-inset-left)",
          // Translucent rather than opaque: a source list on the platform is a
          // pane the window's material shows through, and the app's own content
          // scrolls past behind it.
          background: "color-mix(in srgb, var(--bg-1) 86%, transparent)",
          borderRight: "0.5px solid var(--border)",
          boxShadow: expanded && !pinned ? "var(--elevation-rail)" : "none",
          transitionTimingFunction: "var(--ease-settle)",
        }}
      >
        <div className="flex items-center gap-2.5 px-4 pb-5" style={{ color: "var(--text)" }}>
          <BrandMark className="h-8 w-8 flex-none" />
          <BrandWordmark
            className={`vt-wordmark h-4 w-auto flex-none ${RAIL_LABEL_FADE}`}
            style={railLabelStyle(expanded)}
          />
        </div>

        {/* Scrolls on a short window rather than squeezing the rows: four
            groups plus a library's worth of lists is taller than a laptop in
            landscape, and a source list is a thing you scroll. The marker
            inside is positioned against this element, which is what
            `relative` is for — it stays correct at any scroll offset. */}
        <nav
          ref={navRef}
          aria-label={t("shell.sidebar.primary")}
          // Not `scrollbar-hide`: the carousels hide theirs because a rail of
          // posters says "there is more" by showing half of the next one, and
          // a column of rows clipped at the footer says nothing at all.
          className="relative flex flex-1 flex-col gap-1 overflow-y-auto px-2.5"
        >
          {marker && (
            <span
              aria-hidden="true"
              className={`pointer-events-none absolute inset-x-2.5 top-0 rounded-lg ${marker.instant ? "" : "transition-transform duration-base"}`}
              style={{
                height: marker.height,
                transform: `translateY(${marker.top}px)`,
                background: "var(--surface-strong)",
                transitionTimingFunction: "var(--ease-settle)",
              }}
            />
          )}
          {SIDEBAR_NAV_ITEMS.map((item) => (
            <NavLink
              key={item.to}
              to={item.to}
              end={item.end}
              className={({ isActive }) => `${RAIL_ROW} ${isActive ? "font-medium" : "hover:bg-[var(--surface)]"}`}
              style={({ isActive }) => ({ color: isActive ? "var(--text)" : "var(--text-dim)" })}
              // Pointer-user fallback while the label is hidden: without it the
              // collapsed rail is a column of icons with nothing to hover for a name.
              title={expanded ? undefined : t(item.labelKey)}
              // Start the route's chunk on the approach rather than on the
              // click, so the page is usually already in memory by the time it
              // is asked for. Keyboard focus counts as an approach too.
              onPointerEnter={() => prefetchRoute(item.to)}
              onFocus={() => prefetchRoute(item.to)}
              // A crossfade between the two pages where the browser has one (#1096).
              onClick={(e) => crossfadeLinkClick(e, item.to, () => void navigate(item.to))}
            >
              {/* --nav-glyph: accent-tinted whether or not the row is selected
                  in most themes, which is how a source list draws its glyphs —
                  the fill behind the row says which one you are on. The Fetch
                  theme follows the TV sidebar instead: quiet glyphs, and the
                  accent only on the current page. See --nav-glyph in index.css. */}
              <item.icon
                className="h-[1.0625rem] w-[1.0625rem] flex-none"
                strokeWidth={2}
                style={{ color: "var(--nav-glyph)" }}
              />
              <span className={`whitespace-nowrap ${RAIL_LABEL_FADE}`} style={railLabelStyle(expanded)}>
                {t(item.labelKey)}
              </span>
            </NavLink>
          ))}

          {/*
            * The lists themselves, not a link to the page that manages them.
            *
            * This is the difference between a rail and a source list: "Lists"
            * as one row is a menu item, and it makes you open a page to find
            * out that your watchlist has 27 things in it. The dot is identity
            * (see `listTint`) and the count is the fact the page was hiding.
            *
            * Only while the rail is open. Collapsed, a list is a coloured dot
            * with no name or count — five of them in a column said nothing
            * until hovered — so the collapsed rail has the one Lists row below
            * instead, which is an icon with a tooltip like every other.
            *
            * The heading is absent until there is something under it, so a
            * fresh install gets no heading over a single row.
            */}
          {expanded && railLists.length > 0 && (
            <>
              <RailSectionLabel expanded={expanded}>{t("shell.sidebar.listsHeading")}</RailSectionLabel>
              {railLists.map((list) => {
                const isCurrent = openListId === list.id;
                return (
                  <Link
                    key={list.id}
                    to={`/lists?list=${encodeURIComponent(list.id)}`}
                    aria-current={isCurrent ? "page" : undefined}
                    className={`${RAIL_ROW} ${isCurrent ? "font-medium" : "hover:bg-[var(--surface)]"}`}
                    style={{ color: isCurrent ? "var(--text)" : "var(--text-dim)" }}
                    onPointerEnter={() => prefetchRoute("/lists")}
                    onFocus={() => prefetchRoute("/lists")}
                  >
                    {/* Sized and placed like the routes' glyphs so the two kinds
                        of row share one text column. */}
                    <span className="flex h-[1.0625rem] w-[1.0625rem] flex-none items-center justify-center">
                      <span
                        aria-hidden="true"
                        className="h-2 w-2 rounded-full"
                        style={{ background: listTint(list) }}
                      />
                    </span>
                    <span className="min-w-0 flex-1 truncate">{listDisplayName(list)}</span>
                    <span className="num flex-none" style={{ color: "var(--text-mute)" }}>
                      {list.itemCount}
                    </span>
                  </Link>
                );
              })}
            </>
          )}
          {expanded && railVisible && !isKids && (
            <SharedRailLists
              openListId={openListId}
              rowClassName={RAIL_ROW}
              heading={(text) => <RailSectionLabel expanded={expanded}>{text}</RailSectionLabel>}
            />
          )}
          {/* The page where lists are made, renamed and deleted — and, while
              the rail is collapsed, the only list row there is. Current on the
              bare /lists, and on any /lists while collapsed, when the row for
              the open list isn't drawn to carry it. */}
          <Link
            to="/lists"
            aria-current={listsRowCurrent ? "page" : undefined}
            className={`${RAIL_ROW} ${listsRowCurrent ? "font-medium" : "hover:bg-[var(--surface)]"}`}
            style={{ color: listsRowCurrent ? "var(--text)" : expanded && railLists.length > 0 ? "var(--text-mute)" : "var(--text-dim)" }}
            title={expanded ? undefined : t("shell.nav.lists")}
            onPointerEnter={() => prefetchRoute("/lists")}
            onFocus={() => prefetchRoute("/lists")}
          >
            <List
              className="h-[1.0625rem] w-[1.0625rem] flex-none"
              strokeWidth={2}
              style={{ color: "var(--nav-glyph)" }}
            />
            <span className={`whitespace-nowrap ${RAIL_LABEL_FADE}`} style={railLabelStyle(expanded)}>
              {expanded && railLists.length > 0 ? t("shell.sidebar.allLists") : t("shell.nav.lists")}
            </span>
          </Link>

          {!isKids && <RailSectionLabel expanded={expanded}>{t("shell.sidebar.manageHeading")}</RailSectionLabel>}
          {(isKids ? [] : SIDEBAR_MANAGE_ITEMS).map((item) => {
            const dot = item.to === "/settings" ? worst : null;
            return (
              <NavLink
                key={item.to}
                to={item.to}
                end={item.end}
                // Signing in a TV (/pair) belongs to the TV row, though it has its own address.
                aria-current={item.to === "/tv" && location.pathname === "/pair" ? "page" : undefined}
                className={({ isActive }) => `${RAIL_ROW} ${isActive || (item.to === "/tv" && location.pathname === "/pair") ? "font-medium" : "hover:bg-[var(--surface)]"}`}
                style={({ isActive }) => ({ color: isActive || (item.to === "/tv" && location.pathname === "/pair") ? "var(--text)" : "var(--text-dim)" })}
                title={expanded ? (dot ? t("shell.sidebar.rowWithHealth", { label: t(item.labelKey), health: worstHealthLabel(dot) }) : undefined) : t(item.labelKey)}
                onPointerEnter={() => prefetchRoute(item.to)}
                onFocus={() => prefetchRoute(item.to)}
                onClick={(e) => crossfadeLinkClick(e, item.to, () => void navigate(item.to))}
              >
                <span className="relative flex flex-none">
                  <item.icon
                    className="h-[1.0625rem] w-[1.0625rem] flex-none"
                    strokeWidth={2}
                    style={{ color: "var(--nav-glyph)" }}
                  />
                  {/* On the icon, so it shows with the rail collapsed too. The
                      words are for a screen reader: the dot is never the whole
                      message (SC 1.4.1). */}
                  {dot && <span aria-hidden="true" className={`${healthDotClass(dot)} absolute -right-1 -top-1`} />}
                </span>
                <span className={`whitespace-nowrap ${RAIL_LABEL_FADE}`} style={railLabelStyle(expanded)}>
                  {t(item.labelKey)}
                </span>
                {dot && <span className="sr-only">, {worstHealthLabel(dot)}</span>}
              </NavLink>
            );
          })}
        </nav>

        {/* A hairline and a little air, so the two controls at the bottom read
            as the pane's footer rather than as two more rows of the group above
            them — which is what they became once the nav grew tall enough to
            reach down here. */}
        <div className="mt-2 flex-none px-2.5 pt-2" style={{ borderTop: "0.5px solid var(--border)" }}>
          {profileMenu?.(expanded)}
          <button
            type="button"
            onClick={togglePin}
            className="rail-row flex w-full items-center gap-2.5 rounded-lg px-2.5 py-[0.4375rem] text-footnote transition-colors hover:bg-[var(--surface)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset"
            style={{ color: "var(--text-dim)" }}
            aria-label={pinned ? t("shell.sidebar.unpinSidebar") : t("shell.sidebar.pinSidebarOpen")}
            title={expanded ? undefined : pinned ? t("shell.sidebar.unpinSidebar") : t("shell.sidebar.pinSidebarOpen")}
          >
            {pinned ? (
              <PinOff className="h-[1.0625rem] w-[1.0625rem] flex-none" strokeWidth={2} />
            ) : (
              <Pin className="h-[1.0625rem] w-[1.0625rem] flex-none" strokeWidth={2} />
            )}
            <span className={`whitespace-nowrap ${RAIL_LABEL_FADE}`} style={railLabelStyle(expanded)}>
              {pinned ? t("shell.sidebar.unpin") : t("shell.sidebar.pinOpen")}
            </span>
          </button>
        </div>
      </div>

      {/* Outside the rail, which clips its own overflow — so the tip is legible
          while the rail is still collapsed, which is the only state it is
          actually about. Positioned rather than laid out, so it never widens
          the rail or shifts the nav. */}
      {/* #1066: a live region announces by its change, not its presence, and
          one that mounts together with its text is never a change — the tip
          was never spoken. So the region is always in the tree and the text
          arrives in it; the card below is what the tip looks like, and with
          the announcement living here, the card isn't read as a region of its
          own. The "Got it" button stays out of the region — a live region
          reads its contents out, it doesn't hand you what's inside — and
          outside it, the button is still the very next tab stop. */}
      <div role="status" className="sr-only">
        {showHint
          ? t("shell.sidebar.tipAnnouncement", { tip: hintText })
          : null}
      </div>
      {showHint && (
        <div
          // Moved by transform rather than `left`, on the rail's own curve, and
          // held clear of a landscape notch the way the rail is (#1094).
          className={`overlay-fade ${hint.exiting ? "overlay-exit" : ""} absolute bottom-4 left-0 w-56 rounded-lg p-3 text-xs shadow-e2 transition-transform duration-base`}
          onAnimationEnd={hint.onExitAnimationEnd}
          style={{
            transform: `translateX(calc(${expanded ? "15.5rem" : "4.5rem"} + env(safe-area-inset-left)))`,
            transitionTimingFunction: "var(--ease-settle)",
            background: "var(--surface-strong)",
            border: "1px solid var(--border-strong)",
          }}
        >
          <p className="font-semibold" style={{ color: "var(--text)" }}>{t("shell.sidebar.tipTitle")}</p>
          <p className="mt-1 leading-snug" style={{ color: "var(--text-dim)" }}>
            {hintText}
          </p>
          <button
            type="button"
            onClick={dismissHint}
            // "Got it" alone says nothing about what it acts on once the tip is no
            // longer being read. The visible text stays inside the accessible name,
            // which is what SC 2.5.3 asks.
            aria-label={t("shell.sidebar.tipDismissLabel")}
            className="btn-primary btn-xs mt-2"
          >
            {t("shell.sidebar.tipDismiss")}
          </button>
        </div>
      )}
    </aside>
  );
}
