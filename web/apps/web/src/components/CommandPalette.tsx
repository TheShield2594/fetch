import { useCallback, useContext, useEffect, useId, useMemo, useRef, useState } from "react";
import { useNavigate } from "react-router";
import { Film, FolderTree, List, Lock, LogOut, MonitorSmartphone, Palette, Search, Settings, Tv, UserRound, Users } from "lucide-react";
import { api, type CatalogList, type ListItemWithMeta, type SearchResult } from "../api";
import { readCache } from "../utils/dataCache";
import { libraryMatches, SHELF_ITEMS_CACHE_KEY } from "../utils/libraryMatches";
import { clearRecentTitles, loadRecentTitles, recentTitleResult, type RecentTitle } from "../utils/recentTitles";
import { Poster } from "./Poster";
import { useOnTitleClose, useTitlePanel } from "./media-detail/titlePanel";
import { useEscapeKey } from "../hooks/useEscapeKey";
import { useExitAnimation } from "../hooks/useExitAnimation";
import { useFocusTrap } from "../hooks/useFocusTrap";
import { useVisualViewport } from "../hooks/useVisualViewport";
import { MICRO_LABEL } from "./typography";
import { NAV_DESTINATIONS } from "./navDestinations";
import { isShownList, listDisplayName, orderListsForRail } from "./sidebar-data";
import { CARD_SHORTCUTS } from "../utils/cardKeys";
import { lockActiveProfile, ProfileContext, useIsKidsProfile } from "../hooks/useProfile";
import { THEMES, ThemeContext, type ThemeChoiceId } from "../hooks/useTheme";
import { signOut } from "../utils/signOut";
import { useAccount } from "../hooks/useAccount";
import { matchedSettings, matchesSearch, SETTINGS_INDEX, settingsHref } from "../pages/settingsIndex";
import { cacheKeys } from "../utils/cacheKeys";

type Action = {
  id: string;
  label: string;
  hint?: string;
  /** A second line under the label, for a destination whose name doesn't say what is there (#1207). */
  description?: string;
  icon: React.ElementType;
  run: () => void;
};

/** A theme as the palette matches it: its name, and words a query might use for it. */
type ThemeRow = { id: ThemeChoiceId; label: string; words: string };

/** The menu's picker's choices: the five themes, then "Match system" (#1078). */
const themeRows: ThemeRow[] = [
  ...THEMES.map((t): ThemeRow => ({ id: t.id, label: t.label, words: `${t.description} ${t.id === "light" ? "light" : "dark"}` })),
  { id: "system", label: "Match system", words: "light dark device" },
];

export function CommandPalette({ open, onClose }: { open: boolean; onClose: () => void }) {
  const navigate = useNavigate();
  const inputRef = useRef<HTMLInputElement>(null);
  const { openTitle, current: openedTitle } = useTitlePanel();
  // A title opened from a result is drawn by the shell; this stands down
  // while it is up (see the early return below).
  const openedByPalette = openedTitle?.overScrim === true;
  // The trap follows what is on screen, not `open`: while the title panel has
  // replaced the dialog there is nothing here to trap, and when the dialog
  // comes back it is a new element that needs the trap attached again — which
  // also puts focus back in the field.
  const dialogRef = useFocusTrap<HTMLDivElement>(open && !openedByPalette);
  const debounceRef = useRef<ReturnType<typeof setTimeout>>(undefined);
  // The debounce cancels the timer, which does nothing for a request already on
  // its way. `SearchPage` and `ListsPage` both pair the abort with a request id,
  // and this needs the same two: the abort stops the wasted round trip, and the
  // id decides which answer is allowed to reach the screen — a request already
  // resolved when the next keystroke lands can't be aborted, only ignored.
  const abortRef = useRef<AbortController>(undefined);
  const requestIdRef = useRef(0);
  const [query, setQuery] = useState("");
  const [results, setResults] = useState<SearchResult[]>([]);
  const [searching, setSearching] = useState(false);
  const [searchError, setSearchError] = useState(false);
  const [activeIndex, setActiveIndex] = useState(0);
  // The titles last opened in the panel, read on each open (#1295).
  const [recentTitles, setRecentTitles] = useState<RecentTitle[]>([]);
  const activeRowRef = useRef<HTMLButtonElement>(null);
  const viewportStyle = useVisualViewport(open);
  // On screen: `open`, and then for as long as the exit plays. `open` can drop
  // without asking the palette — Back pops its history entry (#1075), and a
  // destination replaces it — and the palette still animates out over that.
  const [shown, setShown] = useState(open);
  const [wasOpen, setWasOpen] = useState(open);
  if (open !== wasOpen) {
    setWasOpen(open);
    if (open) setShown(true);
  }
  const shownRef = useRef(shown);
  useEffect(() => {
    shownRef.current = shown;
  });
  const { exiting, requestClose, onExitAnimationEnd, reset } = useExitAnimation(() => {
    setShown(false);
    onClose();
  });
  // An action held until the palette is gone (closeThen): run once `open`
  // has dropped with its history entry and the focus trap has let go. Kept
  // in state, cleared on the next open; the ref only stops a second run.
  const [afterClose, setAfterClose] = useState<{ run: () => void }>();
  const ranAfterCloseRef = useRef<{ run: () => void }>(undefined);
  useEffect(() => {
    if (open || shown || !afterClose || ranAfterCloseRef.current === afterClose) return;
    ranAfterCloseRef.current = afterClose;
    afterClose.run();
  }, [open, shown, afterClose]);
  const closeThen = useCallback(
    (fn: () => void) => {
      setAfterClose({ run: fn });
      requestClose();
    },
    [requestClose]
  );

  // A DetailPanel opened from a result is drawn over a scrim this palette
  // already faded in, and hands it back on close. Holding the scrim still
  // across both swaps (staticScrim on the panel; no re-fade here on return)
  // keeps the backdrop reading as one surface. State rather than a render-time
  // ref read, so the class can't flip mid-session and replay the fade.
  const [scrimHandedBack, setScrimHandedBack] = useState(false);
  // Back from a title opened here, which is now the most recent one.
  useOnTitleClose(() => {
    if (!open) return;
    setScrimHandedBack(true);
    setRecentTitles(loadRecentTitles());
  });

  // Bottom of the stack relative to any DetailPanel opened from a result, so
  // Escape closes the panel back to the palette rather than both at once.
  useEscapeKey(requestClose, open);

  // Arrowing past the fold of the results scroller would otherwise move
  // the highlight somewhere the user can't see. "nearest" makes this a no-op
  // when the row is already visible, so mouse hover doesn't yank the list.
  useEffect(() => {
    activeRowRef.current?.scrollIntoView?.({ block: "nearest" });
  }, [activeIndex]);

  useEffect(() => {
    if (open) {
      setQuery("");
      setResults([]);
      setRecentTitles(loadRecentTitles());
      setActiveIndex(0);
      // The palette stays mounted across open/close cycles, so a fresh open
      // has to clear the previous close's exit state — and a fresh open means
      // a fresh scrim, which should fade in again.
      reset();
      setAfterClose(undefined);
      setScrimHandedBack(false);
      setTimeout(() => inputRef.current?.focus(), 10);
    } else if (shownRef.current) {
      requestClose();
    }
  }, [open, reset, requestClose]);

  useEffect(() => {
    if (!query.trim()) {
      setResults([]);
      setSearching(false);
      setSearchError(false);
      return;
    }
    setSearching(true);
    setSearchError(false);
    if (debounceRef.current) clearTimeout(debounceRef.current);
    debounceRef.current = setTimeout(() => {
      const controller = new AbortController();
      abortRef.current = controller;
      const requestId = ++requestIdRef.current;
      void (async () => {
        try {
          const [movies, series] = await Promise.all([
            api.search("movie", query, controller.signal),
            api.search("series", query, controller.signal),
          ]);
          if (requestIdRef.current !== requestId) return;
          const merged: SearchResult[] = [];
          const maxLen = Math.max(movies.length, series.length);
          for (let i = 0; i < maxLen && merged.length < 8; i++) {
            const movie = movies[i];
            const show = series[i];
            if (movie) merged.push(movie);
            if (show) merged.push(show);
          }
          setResults(merged.slice(0, 8));
        } catch (err) {
          if (requestIdRef.current !== requestId) return;
          // An abort is this component cancelling its own request; the palette
          // is mid-search, not broken, so it must not say search is unavailable.
          if (err instanceof DOMException && err.name === "AbortError") return;
          setResults([]);
          setSearchError(true);
        } finally {
          // Clearing the spinner is a staleness decision like the rest: the
          // superseded request finishing says nothing about the live one.
          if (requestIdRef.current === requestId) setSearching(false);
        }
      })();
    }, 250);
    // Every way this effect can be superseded ends here, which is why the abort
    // lives in the cleanup rather than beside the request. Clearing the timer
    // alone only covers a query replaced *during* the debounce; emptying the
    // input takes the early return above and never schedules the timer that
    // would have cancelled the request already in flight, so the results for a
    // query no longer in the box arrived and rendered under an empty one.
    return () => {
      if (debounceRef.current) clearTimeout(debounceRef.current);
      abortRef.current?.abort();
      requestIdRef.current++;
    };
  }, [query]);

  // The palette stays mounted across open/close cycles by design (App.tsx), so
  // a search left running when it closes would otherwise keep going and land in
  // state nobody is looking at. Closing is where it gets dropped; the effect
  // above owns the abort while the palette is open.
  useEffect(() => {
    if (open) return;
    abortRef.current?.abort();
    abortRef.current = undefined;
    requestIdRef.current++;
  }, [open]);

  const goToSearch = useCallback((q: string) => {
    // Navigate immediately; the palette animates out over the new page. The
    // destination takes the palette's history entry, so Back from it returns
    // to the page the palette was opened on.
    requestClose();
    navigate(`/search?q=${encodeURIComponent(q)}`, { replace: true });
  }, [navigate, requestClose]);

  const openDetail = useCallback((r: SearchResult) => {
    openTitle(r, { overScrim: true });
  }, [openTitle]);

  const isKids = useIsKidsProfile();
  const go = (to: string) => () => { requestClose(); navigate(to, { replace: true }); };
  // The destinations in the order the rail and the More sheet list them
  // (#1072), then the palette's own extras: places inside a page that have no
  // row of their own anywhere else.
  const allActions: (Action & { adultOnly?: boolean })[] = [
    ...NAV_DESTINATIONS.flatMap((item) => {
      const action = {
        id: `nav-${item.to === "/" ? "shelf" : item.to.slice(1)}`,
        label: `Go to ${item.label}`,
        icon: item.icon,
        run: go(item.to),
        ...(item.adultOnly ? { adultOnly: true } : {}),
      };
      // Signing in a TV has its own address and no row anywhere else: the
      // TV page links to it, or a QR code does (#1071). Behind KidsGate too.
      return item.to === "/tv"
        ? [action, { id: "nav-pair", label: "Sign in a TV", icon: MonitorSmartphone, run: go("/pair"), adultOnly: true }]
        : [action];
    }),
    { id: "nav-appearance", label: "Go to Appearance", icon: Palette, run: go("/settings?section=appearance"), adultOnly: true },
    { id: "nav-home-folders", label: "Go to Home folders", description: "Rows on the TV's Home screen", icon: FolderTree, run: go("/tv?section=home-folders"), adultOnly: true },
    { id: "nav-profile", label: "Go to your profile", icon: UserRound, run: go("/profile") },
    { id: "nav-profiles", label: "Go to Profiles", icon: Users, run: go("/settings?section=profile"), adultOnly: true },
  ];
  /*
   * What the profile menu does, after the destinations (#1291). A kids profile
   * keeps all of these: the menu offers it switch, lock, theme and sign out too.
   * Read from the contexts directly rather than through their hooks, which
   * throw outside the shell — the palette has no use for that strictness.
   */
  const profileContext = useContext(ProfileContext);
  const activeProfile = profileContext?.profile;
  const run = (fn: () => void) => () => { requestClose(); fn(); };
  /*
   * The switcher and the lock screen take over from the palette, so they wait
   * until it has fully closed: the switcher's own trap would otherwise open
   * while the palette still holds the page's inert attributes (and lose them
   * when the palette lets go), and locking unmounts the shell before the
   * palette's exit has popped its history entry, so it would reopen after
   * the profile is picked.
   */
  if (profileContext) {
    allActions.push({ id: "profile-switch", label: "Switch profile", icon: Users, run: () => closeThen(profileContext.openSwitcher) });
  }
  // Only a PIN profile has anything to lock, as in the menu.
  if (activeProfile?.hasPin) {
    allActions.push({ id: "profile-lock", label: `Lock ${activeProfile.name}`, icon: Lock, run: () => closeThen(lockActiveProfile) });
  }
  allActions.push({ id: "sign-out", label: "Sign out", icon: LogOut, run: run(() => void signOut()) });
  // A kids profile is kept out of Settings and the TV (see KidsGate), so none of the ways in.
  const actions = isKids ? allActions.filter((a) => !a.adultOnly) : allActions;

  /*
   * The themes, as the menu's picker offers them, only for a query that names
   * one ("theme", "dark", "midnight"): six rows on every open would bury the
   * rest. The current one says so.
   */
  const themeContext = useContext(ThemeContext);
  const q = query.trim().toLowerCase();
  const themeMatches: Action[] =
    !themeContext || !q
      ? []
      : themeRows
          .filter((t) => `theme ${t.label} ${t.words}`.toLowerCase().includes(q))
          .map((t) => ({
            id: `theme-${t.id}`,
            label: `Theme: ${t.label}`,
            ...(themeContext.theme === t.id ? { hint: "Current" } : {}),
            icon: Palette,
            run: run(() => themeContext.chooseTheme(t.id)),
          }));

  /*
   * Settings, searched by what is in them (#1165): "two-factor", "trakt" or
   * "access tokens" go straight to the section that holds it, named with the
   * setting that matched. Only with a query, since every section at once
   * would bury the rest; never for a kids profile, which Settings keeps out.
   */
  const { isAdmin } = useAccount();
  const settingsMatches: Action[] =
    isKids || !query.trim()
      ? []
      : SETTINGS_INDEX.filter((section) => section.id !== "about" && (isAdmin || !section.adminOnly) && matchesSearch(section, query))
          .slice(0, 5)
          .map((section) => {
            const found = matchedSettings(section, query)[0];
            return {
              id: `settings-${section.id}`,
              label: `Settings: ${section.title}`,
              ...(found ? { hint: found } : {}),
              icon: Settings,
              run: () => {
                requestClose();
                navigate(settingsHref(section.id), { replace: true });
              },
            };
          });

  /*
   * One list, by name (#1293): the rail's lists, in its order, from what it
   * last loaded. Only with a query, and no request of its own — with nothing
   * cached there are none.
   */
  const listMatches: Action[] = !q
    ? []
    : orderListsForRail((readCache<CatalogList[]>(cacheKeys.listsAll) ?? []).filter(isShownList))
        .map((list) => ({ id: list.id, name: listDisplayName(list) }))
        .filter((list) => list.name.toLowerCase().includes(q))
        .slice(0, 5)
        .map((list) => ({
          id: `list-${list.id}`,
          label: `Open list: ${list.name}`,
          icon: List,
          run: () => {
            requestClose();
            navigate(`/lists?list=${encodeURIComponent(list.id)}`, { replace: true });
          },
        }));

  const visibleActions = query.trim()
    ? [...actions.filter((a) => a.label.toLowerCase().includes(q)), ...themeMatches, ...listMatches, ...settingsMatches]
    : actions;

  /*
   * Library titles first, matched here as the query is typed (#1208): the
   * search service may not rank a library title for a short prefix, or answer
   * at all, and these need no round trip. Read from what the Shelf last loaded
   * this session; with nothing cached there are none, as before.
   */
  const libraryResults = useMemo(
    () => libraryMatches(readCache<ListItemWithMeta[]>(SHELF_ITEMS_CACHE_KEY), query),
    [query]
  );

  /*
   * The titles on screen. A newer search leaves the previous one's titles in
   * place, dimmed, while it runs (#1292): emptying the list on every keystroke
   * made it flicker, and made Enter mean whatever happened to be under the
   * highlight at that instant. Everything that indexes rows — the option ids,
   * the count the arrow keys clamp to, what Enter opens — reads this list, so
   * `aria-activedescendant` always names an element that is in the document.
   */
  //
  // With nothing typed, the titles are the ones opened most recently (#1295).
  const libraryIds = new Set(libraryResults.map((r) => r.imdbId));
  const shownResults = query.trim()
    ? [...libraryResults, ...results]
        .filter((r, i, all) => all.findIndex((other) => other.imdbId === r.imdbId) === i)
        .slice(0, 8)
    : recentTitles.map(recentTitleResult);
  // With a query, the last option is always the way to the full Search page.
  const hasSeeAll = query.trim() !== "";
  const quickItems = shownResults.length + visibleActions.length;
  const seeAllIndex = quickItems;
  const totalItems = quickItems + (hasSeeAll ? 1 : 0);
  // Nothing left from an earlier search to dim, so say a search is running.
  const showSearching = searching && !shownResults.some((r) => !libraryIds.has(r.imdbId));

  /*
   * The palette is a combobox over a list, and it was none of that in the
   * markup: an <input> beside a stack of <button>s, with the highlighted row
   * marked by a background colour and nothing else. Arrow keys moved
   * `activeIndex`, which changed what Enter would do — with no way for a screen
   * reader to know either the highlight had moved or what it had moved to.
   *
   * Focus stays in the input (typing has to keep working), so the highlight is
   * published with `aria-activedescendant` pointing at the active option's id
   * rather than by moving focus. That is also why every option carries
   * `tabIndex={-1}`: they are still <button>s so a pointer user can click them,
   * but a listbox's options must not be tab stops of their own.
   */
  const listId = useId();
  const optionId = (index: number) => `${listId}-option-${index}`;
  const hasList = totalItems > 0;
  // `activeIndex` is only clamped when an arrow key moves it, so a list that
  // shrinks underneath it can leave it past the end until the next keypress.
  const activeOptionId = hasList && activeIndex < totalItems ? optionId(activeIndex) : undefined;

  // Empty until a query has been typed — an announcement on open would be
  // "10 commands" before the user has asked anything.
  const listStatus = !query.trim()
    ? ""
    : searching
      ? "Searching…"
      : searchError
        ? "Search is unavailable."
        : quickItems === 0
          ? `Nothing matches “${query.trim()}”.`
          : `${quickItems} suggestion${quickItems === 1 ? "" : "s"}.`;

  const onKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === "ArrowDown") {
      e.preventDefault();
      setActiveIndex((i) => Math.min(i + 1, totalItems - 1));
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      setActiveIndex((i) => Math.max(i - 1, 0));
    } else if (e.key === "Enter") {
      e.preventDefault();
      // Mid-search the highlight sits on rows about to be replaced, so Enter
      // goes where the query does rather than to whichever row it was.
      if (hasSeeAll && (searching || activeIndex === seeAllIndex)) {
        goToSearch(query.trim());
      } else if (activeIndex < shownResults.length) {
        const r = shownResults[activeIndex];
        if (r) openDetail(r);
      } else {
        visibleActions[activeIndex - shownResults.length]?.run();
      }
    }
  };

  // The shell draws the panel; while one opened from here is up, this stands
  // down and leaves its scrim to it. `open` stays true underneath, so closing
  // the panel — the button or Back — drops back to the palette with its query
  // and results intact rather than dismissing both layers.
  if (!shown || openedByPalette) return null;

  return (
    <div
      className="fixed inset-0 z-palette flex items-start justify-center p-4 sm:pt-[12vh]"
      style={viewportStyle}
      onClick={requestClose}
      role="dialog"
      aria-modal="true"
      aria-label="Command palette"
    >
      {/* Fades on a fresh open, holds still when a closing DetailPanel hands
          the (identical) scrim back — but always fades out with the palette. */}
      <div className={`overlay-scrim absolute inset-0 ${scrimHandedBack && !exiting ? "" : "overlay-fade"} ${exiting ? "overlay-exit" : ""}`} />
      <div
        ref={dialogRef}
        tabIndex={-1}
        className={`glass-surface overlay-dialog relative flex max-h-full w-full max-w-lg flex-col overflow-hidden rounded-3xl shadow-e3 ${exiting ? "overlay-exit" : ""}`}
        style={{ background: "var(--bg-0)", border: "1px solid var(--border-strong)" }}
        onClick={(e) => e.stopPropagation()}
        onAnimationEnd={onExitAnimationEnd}
      >
        <div className="flex flex-none items-center gap-3 px-4 py-3.5" style={{ borderBottom: "1px solid var(--border)" }}>
          <Search className="h-4 w-4 flex-none" style={{ color: "var(--text-mute)" }} />
          <input
            ref={inputRef}
            value={query}
            onChange={(e) => { setQuery(e.target.value); setActiveIndex(0); }}
            onKeyDown={onKeyDown}
            placeholder="Search everything…"
            className="w-full rounded-md bg-transparent text-sm field-control"
            style={{ color: "var(--text)" }}
            aria-label="Search everything"
            role="combobox"
            aria-expanded={hasList}
            aria-controls={hasList ? listId : undefined}
            aria-activedescendant={activeOptionId}
            aria-autocomplete="list"
          />
          <kbd
            className="rounded px-1.5 py-0.5 text-2xs font-medium"
            style={{ background: "var(--surface-strong)", color: "var(--text-mute)" }}
          >
            Esc
          </kbd>
        </div>

        {/* Stays mounted across every state below, which come and go as whole
            subtrees — a live region that unmounts announces nothing. */}
        <p className="sr-only" role="status" aria-live="polite" aria-label="Palette results">
          {listStatus}
        </p>

        <div className="min-h-0 flex-auto overflow-y-auto py-2 sm:max-h-[60vh]">
          {showSearching && (
            <p className="px-4 py-3 text-xs" style={{ color: "var(--text-dim)" }}>Searching…</p>
          )}

          {!searching && searchError && (
            <p className="px-4 py-3 text-xs" style={{ color: "var(--text-dim)" }}>
              Search isn't working right now.
            </p>
          )}

          {/* The way on is the "See all results" row below. */}
          {!searching && !searchError && query.trim() && quickItems === 0 && (
            <p className="px-4 py-3 text-xs" style={{ color: "var(--text-dim)" }}>
              No quick matches for "{query}".
            </p>
          )}

          {/* Outside the listbox, whose children can only be options: the
              group's visible heading, and the one control on it. */}
          {!query.trim() && shownResults.length > 0 && (
            <div className="flex items-center justify-between px-4 pb-1">
              <p aria-hidden="true" className={MICRO_LABEL} style={{ color: "var(--text-mute)" }}>
                Recent titles
              </p>
              <button
                type="button"
                onClick={() => {
                  clearRecentTitles();
                  setRecentTitles([]);
                  setActiveIndex(0);
                  inputRef.current?.focus();
                }}
                aria-label="Clear recent titles"
                className="rounded px-1 text-xs font-medium text-accent-text underline-offset-2 hover:underline focus:outline-none focus-visible:underline"
              >
                Clear
              </button>
            </div>
          )}

          <div id={listId} role="listbox" aria-label="Suggestions" aria-busy={searching || undefined}>
            {shownResults.length > 0 && (
              <div className="px-2 pb-2" role="group" aria-label={query.trim() ? "Titles" : "Recent titles"}>
                {query.trim() && (
                  <p aria-hidden="true" className={`px-2 pb-1 ${MICRO_LABEL}`} style={{ color: "var(--text-mute)" }}>
                    Titles
                  </p>
                )}
                {shownResults.map((r, i) => (
                  <button
                    key={`${r.type}:${r.imdbId}`}
                    id={optionId(i)}
                    ref={activeIndex === i ? activeRowRef : undefined}
                    type="button"
                    role="option"
                    aria-selected={activeIndex === i}
                    tabIndex={-1}
                    onClick={() => openDetail(r)}
                    onMouseEnter={() => setActiveIndex(i)}
                    className={`flex w-full items-center gap-3 rounded-lg px-2 py-2 text-left transition-[background-color,opacity] ${searching && !libraryIds.has(r.imdbId) ? "opacity-60" : ""}`}
                    style={{ background: activeIndex === i ? "var(--surface-strong)" : "transparent" }}
                  >
                    <div aria-hidden="true" className="h-9 w-7 flex-none overflow-hidden rounded" style={{ boxShadow: "0 0 0 1px var(--border)" }}>
                      <Poster src={r.poster ?? undefined} alt="" className="h-full w-full" sizes="28px" />
                    </div>
                    <div className="min-w-0 flex-1">
                      <p className="truncate text-sm font-medium" style={{ color: "var(--text)" }}>{r.name}</p>
                      {/* The type is a bare icon on screen, so the option's name
                          would otherwise end at the year. */}
                      <p className="text-2xs" style={{ color: "var(--text-mute)" }}>
                        {r.year ?? ""}{" "}
                        {r.type === "movie"
                          ? <Film aria-hidden="true" className="inline h-3 w-3" />
                          : <Tv aria-hidden="true" className="inline h-3 w-3" />}
                        <span className="sr-only">{r.type === "movie" ? "Film" : "Show"}</span>
                      </p>
                    </div>
                  </button>
                ))}
              </div>
            )}

            <div className="px-2" role="group" aria-label="Navigate">
              {visibleActions.length > 0 && (
                <p aria-hidden="true" className={`px-2 pb-1 pt-1 ${MICRO_LABEL}`} style={{ color: "var(--text-mute)" }}>
                  Navigate
                </p>
              )}
              {visibleActions.map((action, i) => {
                const idx = shownResults.length + i;
                return (
                  <button
                    key={action.id}
                    id={optionId(idx)}
                    ref={activeIndex === idx ? activeRowRef : undefined}
                    type="button"
                    role="option"
                    aria-selected={activeIndex === idx}
                    tabIndex={-1}
                    onClick={action.run}
                    onMouseEnter={() => setActiveIndex(idx)}
                    aria-describedby={action.description ? `${optionId(idx)}-description` : undefined}
                    className="flex w-full items-center gap-3 rounded-lg px-2 py-2.5 text-left transition-colors"
                    style={{ background: activeIndex === idx ? "var(--surface-strong)" : "transparent" }}
                  >
                    <action.icon aria-hidden="true" className="h-4 w-4 flex-none" style={{ color: "var(--text-dim)" }} />
                    {action.description ? (
                      <span className="min-w-0 flex-1">
                        <span className="block truncate text-sm" style={{ color: "var(--text)" }}>{action.label}</span>
                        {/* Kept out of the option's name, which stays the label, and read as its description. */}
                        <span id={`${optionId(idx)}-description`} aria-hidden="true" className="block truncate text-xs" style={{ color: "var(--text-mute)" }}>
                          {action.description}
                        </span>
                      </span>
                    ) : (
                      <span className="min-w-0 flex-1 truncate text-sm" style={{ color: "var(--text)" }}>{action.label}</span>
                    )}
                    {action.hint && (
                      <span className="min-w-0 truncate text-xs" style={{ color: "var(--text-mute)" }}>{action.hint}</span>
                    )}
                  </button>
                );
              })}
              {hasSeeAll && (
                <button
                  id={optionId(seeAllIndex)}
                  ref={activeIndex === seeAllIndex ? activeRowRef : undefined}
                  type="button"
                  role="option"
                  aria-selected={activeIndex === seeAllIndex}
                  tabIndex={-1}
                  onClick={() => goToSearch(query.trim())}
                  onMouseEnter={() => setActiveIndex(seeAllIndex)}
                  className="flex w-full items-center gap-3 rounded-lg px-2 py-2.5 text-left transition-colors"
                  style={{ background: activeIndex === seeAllIndex ? "var(--surface-strong)" : "transparent" }}
                >
                  <Search aria-hidden="true" className="h-4 w-4 flex-none" style={{ color: "var(--text-dim)" }} />
                  <span className="min-w-0 flex-1 truncate text-sm" style={{ color: "var(--text)" }}>
                    See all results for “{query.trim()}”
                  </span>
                </button>
              )}
            </div>
          </div>
        </div>

        {/* The card shortcuts, where someone looking for a quicker way already
            is. Not on a touch screen, which has no keys to press. */}
        {!query.trim() && (
          <div
            className="hidden flex-wrap items-center gap-x-4 gap-y-1.5 px-4 py-3 text-xs [@media(pointer:fine)]:flex"
            style={{ borderTop: "1px solid var(--border)", color: "var(--text-mute)" }}
          >
            <span>On a focused card:</span>
            {CARD_SHORTCUTS.map((shortcut) => (
              <span key={shortcut.keys} className="inline-flex items-center gap-1.5">
                <kbd
                  className="rounded px-1.5 py-0.5 text-2xs font-medium"
                  style={{ background: "var(--surface-strong)", color: "var(--text-dim)" }}
                >
                  {shortcut.keys}
                </kbd>
                {shortcut.does}
              </span>
            ))}
            <span className="inline-flex items-center gap-1.5">
              <kbd className="rounded px-1.5 py-0.5 text-2xs font-medium" style={{ background: "var(--surface-strong)", color: "var(--text-dim)" }}>?</kbd>
              All shortcuts
            </span>
          </div>
        )}
      </div>
    </div>
  );
}
