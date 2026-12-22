import { useCallback, useEffect, useId, useMemo, useRef, useState } from "react";
import { Check, Film, Radio, X } from "lucide-react";
import { Poster } from "../Poster";
import { parseSizedTmdbImage, tmdbImageAtWidth } from "../../poster-widths";
import { api, type CheckIn, type CollectionPart, markWatchStateStale, OfflineWriteQueuedError, type SearchResult, type TrendingMeta, type WatchEvent, type WatchProviders } from "../../api";
import { WatchDateModal } from "./LazyWatchDateModal";
import { CheckInModal } from "./CheckInModal";
import { ExternalRatings, StarRating } from "./RatingsSection";
import { MdbListRatings, useMdbListRatings } from "./MdbListRatings";
import { ListsSection } from "./ListsSection";
import { TagsSection } from "./TagsSection";
import { CastSection, type CastMember } from "./CastSection";
import { SeasonsSection, type SeasonInfo } from "./SeasonsSection";
import { ProvidersSection } from "./ProvidersSection";
import { CheckInBlock } from "./CheckInBlock";
import { WatchHistorySection } from "./WatchHistorySection";
import type { WatchDateChange } from "./WatchDateEditor";
import { MoreActionsMenu } from "./MoreActionsMenu";
import { ResumePointLine, usePanelResumePoint } from "./ResumePointLine";
import { TrailerButton, useTitleVideos } from "./TrailerButton";
import { RecommendationsSection } from "./RecommendationsSection";
import { CollectionSection } from "./CollectionSection";
import { SectionError } from "../SectionError";
import { buildMetaLine, formatRuntime, nextEpisodeLine, nextEpisodeUp, statusColor, type WatchLogTarget, type WatchWhen } from "./detailPanelUtils";
import { formatRating, ratingLabel, RATING_MAX } from "../../utils/rating";
import { useFocusTrap } from "../../hooks/useFocusTrap";
import { useScrollLock } from "../../hooks/useScrollLock";
import { useEscapeKey } from "../../hooks/useEscapeKey";
import { useExitAnimation } from "../../hooks/useExitAnimation";
import { useDragToDismiss } from "../../hooks/useDragToDismiss";
import { useMediaQuery } from "../../hooks/useMediaQuery";
import { prefersReducedMotion } from "../../utils/viewTransition";
import type { ShowToast } from "../../hooks/useToast";
import { endCheckinOrToast } from "../../utils/checkout";
import { useCheckoutBusy } from "../../hooks/useCheckoutBusy";
import { relogWatchEvent } from "../../utils/watchEvents";
import { userMessage } from "../../utils/userMessage";
import { loadEpisodeAirDate } from "../../utils/releaseDates";
import { invalidateDetailBundle, PANEL_HISTORY_PAGE_SIZE, type PanelDetail } from "./useDetailPanel";
import { fetchPanelHistory } from "./panelHistory";
import { DISPLAY_TITLE, KICKER, MICRO_LABEL } from "../typography";
import { copyText } from "../../utils/copyText";
import { titleHref } from "./titleAddress";
import { parseEpisodeParam } from "./episodeAddress";
import { closeWithTransition } from "../../utils/viewTransitionClose";
import { askOrLogNow } from "../../utils/watchDatePrompt";
import { CHANGE_DATE_LABEL } from "../../utils/markWatched";
import { rememberTitle } from "../../utils/recentTitles";

/**
 * The backdrop at the size a page-width header needs.
 *
 * The API stores every TMDB image at w500, which a 672px card could get away
 * with and a 1440px header cannot. TMDB serves the same picture at any of its
 * widths, so the hero asks for the one that fits: 780 on a phone or the tablet
 * card, 1280 on a desktop. Anything that isn't a sized TMDB URL (another
 * artwork provider, a data URI) is used as it came.
 */
function heroBackdropSources(src: string): { src: string; srcSet?: string; sizes?: string } {
  const image = parseSizedTmdbImage(src);
  if (!image) return { src };
  return {
    src: tmdbImageAtWidth(image, 1280),
    srcSet: `${tmdbImageAtWidth(image, 780)} 780w, ${tmdbImageAtWidth(image, 1280)} 1280w`,
    sizes: "(min-width: 1024px) 100vw, (min-width: 640px) 672px, 100vw",
  };
}

/**
 * The hero's stand-in while the full image loads: the smallest rendition TMDB
 * has of the same picture (w92 for a poster, w300 for a backdrop, the smallest
 * width of each), or null for art that isn't a sized TMDB URL.
 */
function heroPlaceholderSource(src: string, isPoster: boolean): string | null {
  const image = parseSizedTmdbImage(src);
  return image ? tmdbImageAtWidth(image, isPoster ? 92 : 300) : null;
}

/* ─── Detail Panel ────────────────────────────────────────── */

export function DetailPanel({
  item,
  history,
  historyLoading,
  detail,
  detailLoading,
  detailFailed = false,
  onRetryDetail,
  onClose,
  onShowToast,
  onHistoryChange,
  onSelectItem,
  staticScrim = false,
  episodeParam = null,
}: {
  item: SearchResult;
  history: WatchEvent[];
  historyLoading: boolean;
  /** Cast, providers, recommendations, seasons and dropped state, fetched as one bundle by `useDetailPanel`. */
  detail: PanelDetail | null;
  detailLoading: boolean;
  /** The bundle request failed — not "this title has no cast", but "we couldn't ask". */
  detailFailed?: boolean | undefined;
  onRetryDetail?: (() => void) | undefined;
  onClose: () => void;
  onShowToast: ShowToast;
  onHistoryChange: (events: WatchEvent[]) => void;
  onSelectItem: (item: SearchResult) => void;
  /**
   * The command palette opens this panel over a scrim it already has up, and
   * takes the scrim back when the panel closes. Both backdrops are the same
   * `.overlay-scrim`, so holding this one still — no fade in, no fade out —
   * is what makes the swap read as one surface replacing another rather than
   * the whole backdrop blinking.
   */
  staticScrim?: boolean;
  /**
   * The URL's `episode` parameter, raw (#1304): a series opened at an episode,
   * from History. Read here rather than by the shell, which only passes it on.
   */
  episodeParam?: string | null | undefined;
}) {
  const dialogRef = useFocusTrap<HTMLDivElement>();
  const trackingHeadingId = useId();
  const { exiting, requestClose, onExitAnimationEnd } = useExitAnimation(onClose);
  /*
   * The scrim, Escape and the close button morph the art back into the card
   * the title was opened from, where they can (#1087) — not after a hop to
   * another title, whose card that isn't. Everywhere else, and for the
   * phone's pull-down, the panel's own exit plays.
   */
  const openedAsRef = useRef(`${item.type}:${item.imdbId}`);
  const closePanel = () => {
    if (openedAsRef.current !== `${item.type}:${item.imdbId}`) requestClose();
    else closeWithTransition(onClose, requestClose);
  };

  // Undo runs from a toast that outlives the interaction that raised it: the
  // panel can have moved on to a recommendation, or the history behind it can
  // have changed. Both handlers read current values rather than the ones closed
  // over at click time.
  const currentImdbIdRef = useRef(item.imdbId);
  const checkoutBusy = useCheckoutBusy();
  currentImdbIdRef.current = item.imdbId;
  const historyRef = useRef(history);
  historyRef.current = history;

  useScrollLock();
  useEscapeKey(closePanel);

  // Following a recommendation swaps the `item` prop on this same instance, so
  // nothing about the panel resets: the scroll container keeps the offset it had,
  // and the recommendations rail is the last thing in it. Choosing a title from
  // the bottom of one panel dropped you at the bottom of the next one, past its
  // poster, its overview and every control on it.
  //
  // Handled here rather than with a `key` — at the call sites, or on the error
  // boundary around this panel (#1086): remounting would replay the entrance
  // animation over a panel that is meant to read as one surface replacing
  // another, and would cycle useScrollLock's refcount through zero, which
  // restores the body's scroll position on the way past.
  const contentRef = useRef<HTMLDivElement>(null);
  const shownTitleRef = useRef<string | null>(null);

  // Full screen on a phone, so pulled down from the top it goes (#1077) —
  // only from the top: scrolled down, the same pull scrolls it back up. No
  // edge swipe, which iOS keeps for the browser's own Back.
  const phone = useMediaQuery("(max-width: 639px)");
  useDragToDismiss(dialogRef, requestClose, {
    enabled: phone,
    canStart: () => (contentRef.current?.scrollTop ?? 0) <= 0,
  });
  useEffect(() => {
    const content = contentRef.current;
    // Assigned rather than scrollTo(): the jump should be instant, and the panel
    // underneath may be mid-`scroll-behavior: smooth`.
    if (content) content.scrollTop = 0;
    // A hop, not the first open: the new title's content fades up in place, so
    // the swap reads as one title giving way to the next rather than a cut.
    const title = `${item.type}:${item.imdbId}`;
    const hopped = shownTitleRef.current !== null && shownTitleRef.current !== title;
    shownTitleRef.current = title;
    if (
      hopped &&
      typeof content?.animate === "function" &&
      !prefersReducedMotion()
    ) {
      content.animate([{ opacity: 0.35 }, { opacity: 1 }], { duration: 180, easing: "ease-out" });
    }
    // The trap's own initial focus runs on mount, which this isn't. Without
    // this, focus stays on the recommendation tile that has just been replaced
    // by a different title's content.
    dialogRef.current?.focus();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- dialogRef is a stable ref from useFocusTrap
  }, [item.imdbId, item.type]);

  /*
   * The palette's recent titles (#1295): each title shown here, hops
   * included. Not the bare id a pasted link opens on — `useDetailPanel`'s
   * placeholder names the title by its id until the real name lands, and that
   * is when it counts. Here rather than in `TitlePanelProvider`, which is
   * shell code in the cold-start bundle; this panel only ever draws what the
   * provider opened.
   */
  const named = item.name !== item.imdbId;
  const episodeTarget = useMemo(() => parseEpisodeParam(episodeParam), [episodeParam]);
  useEffect(() => {
    if (named) rememberTitle(item);
    // eslint-disable-next-line react-hooks/exhaustive-deps -- once per title, with what it had when named
  }, [item.imdbId, item.type, named]);

  // Cast, providers, recommendations and seasons all arrive together in `detail`
  // — one request made by `useDetailPanel`, rather than the five this component
  // used to fire on mount. They are read straight from the prop; only the
  // dropped flag needs local state, because the button below can change it.
  const cast: CastMember[] = detail?.cast ?? [];
  const director = detail?.director ?? null;
  const providers: WatchProviders | null = detail?.providers ?? null;
  const recommendations: TrendingMeta[] = detail?.recommendations ?? [];
  const seasons: SeasonInfo[] = detail?.seasons ?? [];
  const sectionsLoading = detailLoading;
  const mdbList = useMdbListRatings(item.imdbId, item.type);

  // The header's hierarchy — see the note on it below, and on `buildMetaLine`.
  const hasRating = item.rating != null && item.rating > 0;
  const hasRuntime = item.runtime != null && item.runtime > 0;
  /*
   * The facts under the title, and the two values that used to be chips above
   * them.
   *
   * The runtime was a pill with a clock in it and the score a pill with a star,
   * on their own row between the title and the metadata — two more boxes on a
   * header the last redesign had already spent a paragraph cutting boxes from.
   * A runtime is the same kind of fact as a year, so it joins the run; the
   * score is a judgement rather than a fact, so it stays in the row but keeps
   * its colour and its star. Neither loses its place as the thing the panel is
   * usually opened to check — the row is directly under the title.
   */
  const factLine = [
    ...buildMetaLine(item),
    ...(hasRuntime ? [formatRuntime(item.runtime!)] : []),
  ];
  /*
   * A title opened from a feed that carries only its name (an in-progress row
   * on the Shelf, say) has no year or genres until the bundle lands. A line of
   * skeleton holds the fact row's place meanwhile, rather than the title
   * sitting on nothing and the row arriving under it a beat later (#1106).
   * Gone as soon as the bundle answers or fails.
   */
  const factsPending = detailLoading && !item.year && (item.genres ?? []).length === 0;
  /*
   * A title opened cold from its address (`?title=movie:tt…`) has nothing but
   * its id until the bundle lands, and the API answers with the id as the name
   * when TMDB has no title for it either. An id is not a title: while the
   * bundle is out the heading is a skeleton bar, and once it has answered
   * without a name, or failed, the heading says so in words (#1121).
   */
  const nameUnknown = !item.name || item.name === item.imdbId;
  const titlePending = nameUnknown && detailLoading;
  const displayName = nameUnknown ? (titlePending ? "Loading title" : "Unknown title") : item.name;
  // Logo art for the heading, unless it has failed to load (#1115). Keyed on
  // the URL, so the next title's logo gets its own try.
  const [logoFailed, setLogoFailed] = useState<string | null>(null);
  const showLogo = !nameUnknown && !!item.logo && logoFailed !== item.logo;
  const nextEpisodeText = item.type === "series" && item.nextEpisode ? nextEpisodeLine(item.nextEpisode) : null;
  // The same title in a sentence ("Watching … now").
  const spokenName = nameUnknown ? "this title" : item.name;
  const overviewPending = detailLoading && !item.description;
  // Key art if the record carries it, the poster cropped to the frame if not.
  // See the hero's own note.
  const heroArt = item.background ?? item.poster ?? null;
  /*
   * Whether the hero is showing a stand-in rather than key art.
   *
   * A still is meant to fill the frame — cropping one to 16:9 is what it was
   * shot for. A poster is not: `object-cover` on a 2:3 image in a landscape
   * frame keeps its middle third, which for most posters is an actor's torso
   * and no title. So the fallback is contained inside the frame at its own
   * ratio, with the blurred copy behind it filling the sides — while real key
   * art still goes edge to edge.
   */
  const heroArtIsPoster = !item.background && !!item.poster;

  // Dropped state (series only) — seeded from the bundle, then owned here, since
  // toggling it has to show immediately rather than wait for a refetch.
  //
  // `null` means "not known yet", which is not the same as "not dropped": a
  // bundle that failed leaves `detail` null with nothing loading, and defaulting
  // to false there would offer to drop a show that is already dropped. The
  // button stays hidden until there is an answer.
  const [isDropped, setIsDropped] = useState<boolean | null>(null);
  useEffect(() => {
    setIsDropped(detail ? detail.dropped : null);
  }, [detail, item.imdbId]);

  // Trailers, asked once the bundle has answered (#1093).
  const videos = useTitleVideos(item.type, item.imdbId, !detailLoading);
  const trailer = videos[0];

  // Where the TV or desktop app paused this title, if it did (#1119).
  const resume = usePanelResumePoint(item.imdbId, item.type);

  // Check-in. Stays a request of its own: it is about the user's current
  // session rather than about this title, and it is what tells the panel
  // whether the thing playing right now is the thing being looked at.
  const [activeCheckin, setActiveCheckin] = useState<CheckIn | null>(null);
  const [checkinLoading, setCheckinLoading] = useState(true);
  const [showCheckinModal, setShowCheckinModal] = useState(false);

  const [watchTarget, setWatchTarget] = useState<WatchLogTarget | null>(null);

  useEffect(() => {
    let cancelled = false;
    const controller = new AbortController();
    setActiveCheckin(null);
    setCheckinLoading(true);

    void api.getCheckin(controller.signal).then((r) => {
      if (cancelled) return;
      const c = r.checkin;
      const isThisItem = c && (c.imdbId === item.imdbId || c.seriesImdbId === item.imdbId);
      setActiveCheckin(isThisItem ? c : null);
      setCheckinLoading(false);
    }).catch(() => { if (!cancelled) setCheckinLoading(false); });

    return () => { cancelled = true; controller.abort(); };
  }, [item.imdbId, item.type]);

  // Whether the last page of this title's history came back full, so there
  // may be more past it (#1305). Until the panel itself has paged or
  // reloaded, the first page `useDetailPanel` loaded answers that by being
  // full. Kept here, in the lazy panel chunk, rather than in the hook, which
  // is in the entry.
  const [historyPaging, setHistoryPaging] = useState<{ imdbId: string; hasMore: boolean } | null>(null);
  const historyHasMore =
    historyPaging?.imdbId === item.imdbId ? historyPaging.hasMore : history.length >= PANEL_HISTORY_PAGE_SIZE;

  // Every reload of the history after a change to it: at least as many rows
  // as are on screen, so a list paged through with "Show more" stays open. A
  // hop to another title while it ran leaves that title's history alone.
  // Best-effort: what was saved is saved, and the list catches up the next
  // time it loads.
  const reloadHistory = async (imdbId: string) => {
    try {
      const { events, hasMore } = await fetchPanelHistory(imdbId, historyRef.current.length);
      if (currentImdbIdRef.current !== imdbId) return;
      setHistoryPaging({ imdbId, hasMore });
      onHistoryChange(events);
    } catch { /* best-effort */ }
  };

  const [loadingMoreHistory, setLoadingMoreHistory] = useState(false);
  const handleShowMoreHistory = async () => {
    const imdbId = item.imdbId;
    setLoadingMoreHistory(true);
    try {
      const page = await api.getWatchHistory(PANEL_HISTORY_PAGE_SIZE, historyRef.current.length, { imdbId });
      if (currentImdbIdRef.current !== imdbId) return;
      // A play logged since the last page moves everything down one, so the
      // new page can start with a row already listed.
      const shown = new Set(historyRef.current.map((e) => e.id));
      setHistoryPaging({ imdbId, hasMore: page.length >= PANEL_HISTORY_PAGE_SIZE });
      onHistoryChange([...historyRef.current, ...page.filter((e) => !shown.has(e.id))]);
    } catch {
      onShowToast("Couldn't load more history", "error");
    } finally {
      setLoadingMoreHistory(false);
    }
  };

  const handleNoteSaved = (eventId: string, note: string | null) => {
    onHistoryChange(historyRef.current.map((e) => (e.id === eventId ? { ...e, note } : e)));
  };

  const handleUndoDeleteEvent = async (event: WatchEvent, imdbId: string) => {
    try {
      const restored = await relogWatchEvent(event);
      // Puts an episode's tick back, wherever it is drawn — see handleLog.
      markWatchStateStale();
      // The panel may have followed a recommendation since the toast went up;
      // the re-log is what matters then, and pushing the event into a different
      // title's history would only corrupt what's on screen. A re-log can also
      // fold into an event already listed, so the insert is keyed on id.
      if (currentImdbIdRef.current !== imdbId) return;
      onHistoryChange(
        historyRef.current.some((e) => e.id === restored.id)
          ? historyRef.current
          : [...historyRef.current, restored].sort(
              (a, b) => new Date(b.watchedAt).getTime() - new Date(a.watchedAt).getTime()
            )
      );
    } catch {
      onShowToast("Could not restore watch event", "error");
    }
  };

  const handleDeleteEvent = async (event: WatchEvent) => {
    const imdbId = item.imdbId;
    try {
      await api.deleteWatchEvent(event.id);
      // Fixed before the list shortens: a full first page less one row is not
      // the end of the history.
      if (currentImdbIdRef.current === imdbId) setHistoryPaging({ imdbId, hasMore: historyHasMore });
      onHistoryChange(history.filter((e) => e.id !== event.id));
      // The last play of an episode takes its tick with it.
      markWatchStateStale();
      onShowToast("Watch removed", "info", {
        action: { label: "Undo", onAction: () => void handleUndoDeleteEvent(event, imdbId) },
      });
    } catch {
      onShowToast("Failed to remove watch event", "error");
    }
  };

  /*
   * "Edit date" on a history row (#1303). The history is read again rather
   * than patched: a moved watch can reorder it, and for a show the episode
   * ticks and Shelf order follow its latest watch, which the server has redone.
   * Rejects after its toast, so the row's form stays open for another try.
   */
  const handleEditEventDate = async (event: WatchEvent, change: WatchDateChange) => {
    const imdbId = item.imdbId;
    try {
      await api.updateWatchEvent(event.id, change);
    } catch (err) {
      onShowToast(userMessage(err, "Failed to change the date"), "error");
      throw err;
    }
    markWatchStateStale();
    onShowToast(change.dateUnknown ? "Date marked unknown" : "Date changed", "success");
    await reloadHistory(imdbId);
  };

  /*
   * A film's watched state (#1112): when it was last watched, and the way back
   * to unwatched. Read from the panel's own history, which for a film is its
   * plays.
   */
  const filmPlays = item.type === "movie" && !historyLoading ? history.filter((e) => e.type === "movie") : [];
  const lastPlay = filmPlays[0];
  const watchedLine = lastPlay
    ? `${
        lastPlay.dateUnknown
          ? "Watched, date unknown"
          : `Watched on ${new Date(lastPlay.watchedAt).toLocaleDateString(undefined, { day: "numeric", month: "short", year: "numeric" })}`
      }${filmPlays.length > 1 ? ` · ${filmPlays.length} times` : ""}`
    : null;

  const handleMarkUnwatched = async () => {
    const imdbId = item.imdbId;
    const removed = filmPlays;
    try {
      await api.unmarkMovie(imdbId);
    } catch {
      onShowToast("Couldn't mark it unwatched", "error");
      return;
    }
    if (currentImdbIdRef.current === imdbId) onHistoryChange(historyRef.current.filter((e) => e.type !== "movie"));
    markWatchStateStale();
    onShowToast("Marked unwatched", "info", {
      action: {
        label: "Undo",
        onAction: () =>
          void (async () => {
            try {
              // Oldest first, so the plays come back in the order they were made.
              for (const event of [...removed].reverse()) await relogWatchEvent(event);
              markWatchStateStale();
              await reloadHistory(imdbId);
            } catch {
              onShowToast("Could not restore the plays", "error");
            }
          })(),
      },
    });
  };

  const handleUndrop = async (imdbId: string) => {
    try {
      await api.undropShow(imdbId);
      if (currentImdbIdRef.current === imdbId) setIsDropped(false);
      invalidateDetailBundle(imdbId);
    } catch {
      onShowToast("Failed to update drop status", "error");
    }
  };

  const handleToggleDrop = async () => {
    const imdbId = item.imdbId;
    try {
      if (isDropped) {
        await api.undropShow(imdbId);
        setIsDropped(false);
        onShowToast("Removed from dropped shows", "info");
      } else {
        await api.dropShow(imdbId);
        setIsDropped(true);
        onShowToast("Marked as dropped", "info", {
          action: { label: "Undo", onAction: () => void handleUndrop(imdbId) },
        });
      }
      // The cached bundle carries the old dropped flag, and it is served for a
      // minute — long enough to reopen this title and see the state you just
      // changed still showing the previous value.
      invalidateDetailBundle(imdbId);
    } catch {
      onShowToast("Failed to update drop status", "error");
    }
  };

  /*
   * The title's own address (#1111): the page underneath, with this title open
   * over it. The current path rather than `/`, so an install served under a
   * prefix links back into itself.
   */
  const titleLink = () => `${window.location.origin}${titleHref(window.location.pathname, item)}`;

  const handleCopyLink = async () => {
    try {
      await copyText(titleLink());
      onShowToast("Link copied", "success");
    } catch {
      onShowToast("Couldn't copy the link", "error");
    }
  };

  const canShare = typeof navigator !== "undefined" && typeof navigator.share === "function";
  const handleShare = async () => {
    try {
      await navigator.share(nameUnknown ? { url: titleLink() } : { title: item.name, url: titleLink() });
    } catch (err) {
      // Closing the share sheet is not a failure.
      if (err instanceof DOMException && err.name === "AbortError") return;
      onShowToast("Couldn't share the link", "error");
    }
  };

  const handleCheckin = async (season?: number, episode?: number) => {
    const runtime = item.runtime ?? undefined;
    const payload = item.type === "movie"
      ? { type: "movie" as const, imdbId: item.imdbId, name: item.name, poster: item.poster ?? undefined, runtime }
      : { type: "episode" as const, imdbId: item.imdbId, seriesImdbId: item.imdbId, name: item.name, poster: item.poster ?? undefined, season, episode, runtime };
    const res = await api.startCheckin(payload);
    setActiveCheckin(res.checkin);
    onShowToast(`Watching ${spokenName} now`, "info");
  };

  // The buttons and the failure toast's Retry share one guard (#1107).
  const handleCheckout = (logWatch: boolean): Promise<void> =>
    checkoutBusy.guard(logWatch, async () => {
      const imdbId = item.imdbId;
      const result = await endCheckinOrToast(
        () => api.endCheckin(logWatch, activeCheckin?.startedAt),
        logWatch,
        item.name,
        onShowToast,
        () => void handleCheckout(logWatch)
      );
      if (result === "failed") return;
      // A hop to another title while this ran leaves that title's check-in and history alone.
      if (currentImdbIdRef.current !== imdbId) return;
      setActiveCheckin(null);
      if (result === "gone") {
        // Ended or replaced elsewhere: show what is open now, if it is for this title.
        try {
          const { checkin } = await api.getCheckin();
          if (currentImdbIdRef.current !== imdbId) return;
          setActiveCheckin(checkin && (checkin.imdbId === imdbId || checkin.seriesImdbId === imdbId) ? checkin : null);
        } catch { /* best-effort */ }
        return;
      }
      if (logWatch) {
        markWatchStateStale();
        onShowToast("Watch logged!", "success");
        await reloadHistory(imdbId);
      } else {
        onShowToast("Checked out", "info");
      }
    });

  /*
   * Logs a watch of `target`. From the dialog, `when` is what it was asked;
   * with the dialog skipped (#1213, `quick`) it is just now, and the toast
   * offers Undo and Change date — which takes the watch back and asks.
   */
  const logTarget = async (
    target: WatchLogTarget,
    when: WatchWhen,
    episodeInfo?: { season: number; episode: number },
    quick = false
  ) => {
    if (target.kind === "season") return;
    let loggedId: string | undefined;
    try {
      const logged =
        target.kind === "movie"
          ? await api.logWatch({ type: "movie", imdbId: target.imdbId, watchedAt: when.watchedAt, dateUnknown: when.dateUnknown })
          : await api.logWatch({
              type: "episode",
              imdbId: target.seriesImdbId,
              seriesImdbId: target.seriesImdbId,
              season: episodeInfo?.season ?? target.season,
              episode: episodeInfo?.episode ?? target.episode,
              watchedAt: when.watchedAt,
              dateUnknown: when.dateUnknown,
            });
      // Without an id (a test double, an odd answer) there is nothing to undo.
      loggedId = logged?.watchEvent?.id;
    } catch (err) {
      // The service worker has it and will send it (see sw.js). Rethrowing here
      // would leave the modal open under a red "failed" — for a watch that is
      // saved, and that the row below cannot show yet only because the event has
      // no server-minted id until it lands.
      if (!(err instanceof OfflineWriteQueuedError)) {
        if (quick) {
          onShowToast("Couldn't log that watch", "error");
          return;
        }
        throw err;
      }
      onShowToast(err.message, "info");
      return;
    }
    const imdbId = item.imdbId;
    const refreshHistory = () => reloadHistory(imdbId);
    const undo = async () => {
      if (!loggedId) return false;
      try {
        await api.deleteWatchEvent(loggedId);
      } catch {
        onShowToast("Couldn't undo that watch", "error");
        return false;
      }
      markWatchStateStale();
      void refreshHistory();
      return true;
    };
    // The season list holds its ticks in its own state, which the history
    // refresh below does not reach: without this the toast said "logged" over
    // an episode still unticked and a ruler that had not moved (#986).
    markWatchStateStale();
    onShowToast(
      "Watch logged!",
      "success",
      quick && loggedId
        ? {
            action: { label: "Undo", onAction: () => void undo() },
            secondaryAction: {
              label: CHANGE_DATE_LABEL,
              onAction: () =>
                void undo().then((undone) => {
                  if (undone && currentImdbIdRef.current === imdbId) setWatchTarget(target);
                }),
            },
          }
        : undefined
    );
    await refreshHistory();
  };

  const handleLog = (when: WatchWhen, episodeInfo?: { season: number; episode: number }) =>
    watchTarget ? logTarget(watchTarget, when, episodeInfo) : Promise.resolve();

  // An episode's air date, for the watch dialog's "Release date".
  const loadReleaseDate = useCallback(
    async (episode: { season: number; episode: number } | undefined) =>
      episode ? loadEpisodeAirDate(item.imdbId, episode.season, episode.episode) : null,
    [item.imdbId]
  );

  const handleSelectRecommendation = (rec: TrendingMeta) => {
    onSelectItem({
      imdbId: rec.id,
      type: rec.type,
      name: rec.name,
      year: rec.year ?? null,
      poster: rec.poster ?? null,
      description: rec.description ?? null,
      genres: rec.genres ?? [],
      rating: rec.rating ?? null,
      inWatchlist: false,
      lists: [],
    });
  };

  const handleSelectCollectionPart = (part: CollectionPart) => {
    onSelectItem({
      imdbId: part.imdbId,
      type: "movie",
      name: part.name,
      year: part.year,
      poster: part.poster,
      description: null,
      genres: [],
      rating: null,
      inWatchlist: false,
      lists: [],
    });
  };

  /*
   * What the primary action means, computed once so the button's label and the
   * modal it opens cannot name two different episodes. See `nextEpisodeUp`.
   *
   * Gated on both of its inputs having arrived. `history` and `seasons` are
   * empty while their requests are in flight, and `nextEpisodeUp` cannot tell
   * "this show has never been watched" from "we have not been told yet" — so
   * for the first moment of every series the button read `Continue · S1 E1`,
   * and pressing it in that moment opened the log modal on episode one of a
   * show you are forty episodes into. A default that wrong is worse than a
   * disabled button, because the modal accepts it.
   *
   * A film has nothing to wait for: its target is the film.
   */
  const progressionReady = item.type === "movie" || (!historyLoading && !detailLoading);
  const nextUp = item.type === "series" && progressionReady ? nextEpisodeUp(history, seasons) : null;

  const openWatchModal = () => {
    if (!progressionReady) return;
    const target: WatchLogTarget =
      item.type === "movie" || !nextUp
        ? { kind: "movie", imdbId: item.imdbId, releaseDate: item.releaseDate, name: item.name }
        : { kind: "episode", seriesImdbId: item.imdbId, season: nextUp.season, episode: nextUp.episode };
    askOrLogNow(
      () => setWatchTarget(target),
      (when) => void logTarget(target, when, undefined, true)
    );
  };

  /*
   * Check-in, for the callers that cannot wait on it.
   *
   * `handleCheckin` deliberately does not catch: `CheckInModal` awaits it and
   * keeps itself open with its own error when it rejects. The two callers that
   * The button beside the primary action fires and forgets, and was dropping
   * that rejection on the floor with `void`, so a failed check-in was a button
   * that did nothing at all.
   */
  const checkInAndReport = (season?: number, episode?: number) => {
    void handleCheckin(season, episode).catch(() => onShowToast("Could not check in", "error"));
  };

  // Whether the hero, and the title over it, has scrolled under the top edge.
  const [titleBar, setTitleBar] = useState(false);
  useEffect(() => {
    const content = contentRef.current;
    if (!content) return;
    const read = () => {
      const hero = content.querySelector<HTMLElement>(".vt-title-hero");
      setTitleBar(!!hero && content.scrollTop > hero.offsetHeight - 68);
    };
    read();
    content.addEventListener("scroll", read, { passive: true });
    // The hero's height follows the window's: a turned phone moves the line.
    window.addEventListener("resize", read);
    return () => {
      content.removeEventListener("scroll", read);
      window.removeEventListener("resize", read);
    };
  }, []);

  const backdrop = item.background ? heroBackdropSources(item.background) : null;
  const heroPlaceholder = heroArt ? heroPlaceholderSource(heroArt, heroArtIsPoster) : null;
  // The backdrop URL that has finished loading, so a hop's new backdrop fades
  // in again rather than inheriting the last one's "loaded".
  const [heroLoaded, setHeroLoaded] = useState<string | null>(null);

  return (
    <>
      <div
        className={`overlay-scrim fixed inset-0 z-overlay flex items-center justify-center overflow-hidden sm:p-6 lg:p-0 ${staticScrim ? "" : "overlay-fade"} ${exiting ? "overlay-exit" : ""}`}
        onClick={closePanel}
      >
        {item.background && (
          <img
            src={item.background}
            alt=""
            aria-hidden="true"
            className="absolute inset-0 hidden h-full w-full scale-110 object-cover opacity-30 blur-2xl sm:block"
          />
        )}
        <div
          ref={dialogRef}
          role="dialog"
          aria-modal="true"
          aria-label={displayName}
          tabIndex={-1}
          onClick={(e) => e.stopPropagation()}
          onAnimationEnd={onExitAnimationEnd}
          /*
           * Three sizes of one surface.
           *
           * A phone gets the full screen, and a tablet a centred card. From
           * `lg` the panel is the page: it takes the window's width and height,
           * because a 672px card on a 1440px window was the phone sheet floated
           * in the middle of a blurred copy of the page behind it, with every
           * section in one narrow scrolling column.
           */
          // Focused by script when it opens, and by nothing else: the ring drew a
          // white line down both edges of a phone screen.
          className={`glass-surface overlay-panel focus:outline-none relative flex h-full w-full max-h-screen flex-col overflow-hidden shadow-e3 sm:h-auto sm:max-h-[88vh] sm:max-w-2xl sm:rounded-3xl sm:border lg:h-full lg:max-h-none lg:max-w-[110rem] lg:rounded-none lg:border-y-0 ${exiting ? "overlay-exit" : ""} bg-page-0 border-line`}
        >
          {/* Close — the 36px glass circle the platform floats over artwork,
              rather than a chip borrowed from the page behind it. Hovers to
              --text, not white: the light theme's circle is translucent, and
              white-on-it made the X disappear under the pointer on the one
              theme where it mattered most. */}
          <button
            type="button" onClick={closePanel}
            className="tap-target bar-glass absolute right-4 top-4 z-30 flex h-9 w-9 items-center justify-center rounded-full transition-colors hover:text-[var(--text)] lg:right-6 lg:top-6 text-ink-dim"
            aria-label="Close detail panel"
          >
            <X className="h-4 w-4" />
          </button>

          {/* The title, once its own has scrolled away. Without the bar the
              close button floated over the episode list, on top of the ticks
              and menus passing under it. Below `lg` only: from there the panel
              has room to spare beside it. */}
          <div
            aria-hidden="true"
            data-testid="detail-title-bar"
            data-shown={titleBar || undefined}
            className={`pointer-events-none absolute inset-x-0 top-0 z-[25] flex h-[4.25rem] items-center border-b-[0.5px] border-line pl-5 pr-16 backdrop-blur-xl transition-opacity duration-base [background-color:var(--bar-tint)] sm:pl-8 lg:hidden ${titleBar ? "opacity-100" : "opacity-0"}`}
          >
            <span className={`truncate text-headline font-semibold text-ink transition-transform duration-base ease-settle ${titleBar ? "" : "translate-y-1.5"}`}>
              {displayName}
            </span>
          </div>

          <div ref={contentRef} className="relative z-20 min-h-0 flex-1 overflow-y-auto">
          {/* `isolate`: on a desktop the artwork sits behind the header at a
              negative z-index, and this is the stacking context that keeps it
              in front of the panel's own background. */}
          <div className="relative isolate">
          {/*
            * One set of sections, laid out twice.
            *
            * Below `lg` this is a column, and `order` puts the sections in the
            * order a phone reads them: header, the primary action, the episode
            * list, then what the title is, then your tracking, then more like
            * it. From `lg` it is a three-column grid — poster, title and
            * action, and the overview and ratings beside them — over two
            * columns of sections: content on the left, your tracking on the
            * right.
            *
            * Reordered with CSS rather than rendered twice because the sections
            * fetch for themselves: two copies of the lists control would be two
            * requests and two sets of state that disagree after the first tap.
            */}
          <div className={`flex flex-col gap-6 px-5 pb-10 sm:px-8 lg:mx-auto lg:grid lg:max-w-[86rem] lg:grid-cols-[13rem_minmax(0,1fr)_minmax(0,24rem)] lg:gap-x-10 lg:gap-y-0 lg:px-12 lg:pb-16 ${heroArt ? "lg:pt-[14rem]" : "lg:pt-24"}`}>
          {/*
            * The hero.
            *
            * A full-bleed still with the title set over the bottom of it — the
            * picture is the top of the screen rather than an illustration on
            * it. Inside the scroller, not pinned above it: a hero that stays
            * put spends 42vh of every screen on a picture you have already
            * looked at.
            *
            * On a phone this box is the picture's frame. From `lg` it is
            * `contents`: the artwork becomes a band across the top of the whole
            * panel, and the title becomes a cell of the grid above.
            */}
          <div className="relative z-0 -mx-5 flex h-[42vh] max-h-[26rem] min-h-[15rem] flex-col justify-end overflow-hidden sm:-mx-8 sm:h-[min(22rem,52vh)] sm:min-h-[12rem] lg:contents">
            {/* `vt-title-hero`: below `lg` this is where the tapped poster
                lands when the title opens — see utils/viewTransition.ts. */}
            <div
              aria-hidden="true"
              data-title-art=""
              className="vt-title-hero absolute inset-0 overflow-hidden lg:inset-x-0 lg:bottom-auto lg:-z-10 lg:h-[36rem]"
            >
              {/*
                * Key art if the record has it, the poster if not. A poster in a
                * 16:9 crop is its middle third, so it is contained at its own
                * ratio with a blurred copy filling the sides. On a desktop the
                * poster has a place of its own in the header, so there only
                * the blurred copy is drawn behind it.
                */}
              {heroArt ? (
                <>
                  {/* A small rendition, blurred: it is there within a few
                      kilobytes, so the frame has the picture's colours before
                      it has the picture (#1087). */}
                  <img
                    src={heroPlaceholder ?? heroArt}
                    alt=""
                    data-testid="detail-hero-placeholder"
                    className="absolute inset-0 h-full w-full scale-110 object-cover blur-2xl"
                  />
                  {backdrop ? (
                    <img
                      key={backdrop.src}
                      src={backdrop.src}
                      srcSet={backdrop.srcSet}
                      sizes={backdrop.sizes}
                      alt=""
                      data-testid="detail-hero-backdrop"
                      // Fades in over the placeholder rather than popping in.
                      // A memory-cached image is complete before its load
                      // event can fire, as Poster's is, and shows at once.
                      ref={(el) => {
                        if (!el) return;
                        const loaded = () => setHeroLoaded(backdrop.src);
                        if (el.complete && el.naturalWidth > 0) loaded();
                        el.addEventListener("load", loaded);
                        return () => el.removeEventListener("load", loaded);
                      }}
                      className={`title-hero-art relative h-full w-full object-cover transition-opacity duration-slow motion-reduce:transition-none lg:object-[center_20%] ${heroLoaded === backdrop.src ? "opacity-100" : "opacity-0"}`}
                    />
                  ) : (
                    heroArtIsPoster && (
                      <img
                        src={heroArt}
                        alt=""
                        className="relative mx-auto h-full w-auto max-w-full object-contain lg:hidden"
                      />
                    )
                  )}
                </>
              ) : (
                <div className="flex h-full w-full items-center justify-center [background:linear-gradient(to_bottom_right,_var(--bg-1),_var(--bg-0))]">
                  <Film className="h-20 w-20 lg:hidden [color:var(--border-strong)]" />
                </div>
              )}
              {/* Fades to --bg-0 rather than to black, so the picture dissolves
                  into the page on every theme and the title can take --text.
                  See `.title-hero-scrim` in index.css. */}
              <div className="title-hero-scrim absolute inset-0" />
            </div>

            <div className="relative px-5 sm:px-8 lg:col-start-2 lg:row-start-1 lg:self-end lg:px-0">
              {/*
                * No "MOVIE"/"SERIES" chip over the artwork: the row under the
                * title says it quietly and the rest of the panel makes it
                * obvious. The status stays, in the fact row — "Returning" and
                * "Ended" are the one thing here a reader cannot infer.
                */}
              {titlePending ? (
                <h2 className={`${DISPLAY_TITLE} text-ink`}>
                  <span className="sr-only">{displayName}</span>
                  <span aria-hidden="true" data-testid="detail-title-skeleton" className="skeleton block h-8 w-2/3 max-w-sm rounded-lg lg:h-12" />
                </h2>
              ) : showLogo ? (
                /* The logo art in place of the set title (#1115); the heading
                   stays, for a screen reader, and comes back into view if the
                   image cannot load. */
                <h2 className={`${DISPLAY_TITLE} text-ink`}>
                  <span className="sr-only">{displayName}</span>
                  <img
                    src={item.logo!}
                    alt=""
                    data-testid="detail-title-logo"
                    // A listener rather than `onError`: an image is not
                    // interactive, and the a11y lint holds handlers to that.
                    ref={(el) => {
                      if (!el) return;
                      const failed = () => setLogoFailed(el.getAttribute("src"));
                      el.addEventListener("error", failed);
                      return () => el.removeEventListener("error", failed);
                    }}
                    className="block h-auto max-h-14 w-auto max-w-[min(100%,22rem)] object-contain object-left drop-shadow-[0_1px_8px_rgb(0_0_0/0.35)] lg:max-h-20 lg:max-w-[28rem]"
                  />
                </h2>
              ) : (
                <h2 className={`${DISPLAY_TITLE} break-words text-ink`}>{displayName}</h2>
              )}

              {/* One line of facts, and the certification as a badge at the end
                  of it — see `buildMetaLine` for why that one leaves the run. */}
              {factsPending ? (
                <div aria-hidden="true" data-testid="detail-facts-skeleton" className="skeleton mt-2 h-4 w-44 rounded lg:mt-3 lg:h-5" />
              ) : (factLine.length > 0 || item.certification || hasRating || item.status) && (
                <div className="mt-1.5 flex flex-wrap items-center gap-x-2 gap-y-1 text-footnote lg:mt-2.5 lg:text-callout text-ink-dim">
                  {factLine.map((part, index) => (
                    <span key={part} className="flex items-center gap-2">
                      {index > 0 && <span aria-hidden="true" className="text-ink-mute">·</span>}
                      {part}
                    </span>
                  ))}
                  {/* The score stands out by weight, not colour: the panel
                      keeps its colours to red for the one action and gold for
                      the profile's own stars, and the warning colour here
                      read as a problem with the film. It is named for where it
                      comes from, as on the cards, not starred: stars are the
                      profile's own rating. */}
                  {hasRating && (
                    <span
                      className="inline-flex items-center gap-1 font-semibold text-ink"
                      title={ratingLabel(item.rating!)}
                    >
                      <span className="text-2xs font-bold tracking-[0.02em]">TMDB</span>
                      <span>{formatRating(item.rating!)}</span>
                      <span className="font-normal text-ink-mute">
                        /{RATING_MAX}
                      </span>
                    </span>
                  )}
                  {item.certification?.trim() && (
                    <span
                      className="rounded-[3px] px-1 text-2xs font-bold border border-line-strong text-ink-dim"
                    >
                      {item.certification.trim()}
                    </span>
                  )}
                  {/* No `ring-1` on the chip: .status-chip draws its own
                      hairline from the same token as its text, and a utility
                      ring would outrank it. */}
                  {item.status && (
                    <span className={`rounded-full px-2 py-0.5 text-2xs font-semibold ${statusColor(item.status)}`}>
                      {item.status}
                    </span>
                  )}
                </div>
              )}

              {nextEpisodeText && (
                <p className="mt-1 text-footnote font-medium lg:text-callout text-ink-dim">
                  {nextEpisodeText}
                </p>
              )}

              {/* Its own line rather than another segment of the row above: a
                  person is not the same kind of fact as a year or a genre, and
                  it is the one line here that names someone. */}
              {director && (
                <p className="mt-1 truncate text-footnote lg:text-callout text-ink-mute">
                  {item.type === "movie" ? "Directed by " : "Created by "}
                  <span className="text-ink-dim">{director}</span>
                </p>
              )}
            </div>
          </div>

          {/* The poster, on a desktop only: the phone's hero is the picture,
              and a poster beside the title there is the layout this panel was
              redesigned away from. */}
          <div className="vt-title-poster hidden overflow-hidden rounded-xl shadow-e3 lg:col-start-1 lg:row-span-2 lg:row-start-1 lg:block lg:self-end">
            <Poster src={item.poster ?? undefined} alt={displayName} className="aspect-[2/3] w-full" sizes="208px" />
          </div>

          {/*
            * One primary action, and the two that go with it.
            *
            * A wide filled button and square secondaries is how the platform
            * says what a screen is for. Each of these is the only one of its
            * kind on the panel: logging a watch is the primary button and
            * nowhere else, and so is checking in.
            */}
          <div className="order-1 -mt-2 lg:col-start-2 lg:row-start-2 lg:mt-6">
            {/* On a phone the primary has a row to itself and the rest share
                the next: beside "Watching now" and two squares, "Mark S1 E5
                watched" had 60px left and spilled out of its own button. The
                same happens in a desktop's middle column, so there the row
                wraps when it runs out. A tablet's card has room for one. */}
            <div className="flex flex-wrap items-stretch gap-2.5 sm:max-lg:flex-nowrap lg:max-w-[32.5rem]">
              <button
                type="button"
                onClick={openWatchModal}
                disabled={!progressionReady}
                className="btn-primary min-h-[3.125rem] min-w-0 flex-1 basis-full rounded-2xl px-3 text-headline sm:whitespace-nowrap sm:max-lg:basis-0 lg:basis-auto"
              >
                <Check className="h-[1.125rem] w-[1.125rem]" strokeWidth={2.5} />
                {/* One verb for one act, as on every card: the website marks
                    things watched, it never plays them, so no play triangle.
                    Named with the episode only once it is known (see
                    `progressionReady`). */}
                {item.type === "movie"
                  ? "Mark watched"
                  : nextUp
                    ? `Mark S${nextUp.season} E${nextUp.episode} watched`
                    : "Mark watched"}
              </button>
              <button
                type="button"
                onClick={() => (item.type === "series" ? setShowCheckinModal(true) : checkInAndReport())}
                // A series waits for its history and seasons as the primary
                // action does: the dialog this opens defaults to the next
                // episode, which is not known until both have arrived.
                disabled={checkinLoading || !!activeCheckin || !progressionReady}
                // Said in words: a check here meant "check in" while every
                // other check in the app means "mark watched".
                aria-label={activeCheckin ? "Already watching something" : `Watching ${spokenName} now`}
                aria-describedby="watching-now-hint"
                // What it does, for a pointer that hovers; the line under the
                // row says the same for everyone else.
                title="Pins it to the top of Discover until you stop. Mark watched when you finish."
                className="btn-secondary h-[3.125rem] flex-1 whitespace-nowrap rounded-2xl px-3 text-callout sm:flex-none sm:px-4"
              >
                <Radio aria-hidden="true" className="h-4 w-4" />
                Watching now
              </button>
              {trailer && <TrailerButton video={trailer} titleName={spokenName} />}
              {/* Every title, for its link. Dropping is series only, and only
                  once the dropped state is known — which covers both "still
                  loading" and "the bundle failed". Offering to drop a show
                  that is already dropped is worse than waiting. */}
              <MoreActionsMenu
                drop={
                  item.type === "series" && !sectionsLoading && isDropped !== null
                    ? { isDropped, onToggle: () => void handleToggleDrop() }
                    : undefined
                }
                onMarkUnwatched={filmPlays.length > 0 ? () => void handleMarkUnwatched() : undefined}
                onCopyLink={() => void handleCopyLink()}
                onShare={canShare ? () => void handleShare() : undefined}
              />
            </div>
            {watchedLine && (
              <p className="mt-2 flex items-center gap-1.5 text-footnote font-medium lg:max-w-md text-ink-dim">
                <Check aria-hidden="true" className="h-3.5 w-3.5 text-success" strokeWidth={2.5} />
                {watchedLine}
              </p>
            )}
            {/* What is playing, when it is this title. Under the button that
                started it rather than in a section of its own further down. */}
            {!activeCheckin && (
              <p id="watching-now-hint" className="mt-2 text-footnote lg:max-w-md text-ink-mute">
                Watching now pins it to the top of Discover until you stop.
              </p>
            )}
            {activeCheckin && (
              <div className="mt-3 lg:max-w-md">
                <CheckInBlock activeCheckin={activeCheckin} onCheckout={(logWatch) => void handleCheckout(logWatch)} busy={checkoutBusy.busy} />
              </div>
            )}
            {resume.point && (
              <ResumePointLine
                point={resume.point}
                onShowToast={onShowToast}
                onFinished={() => {
                  resume.clear();
                  void reloadHistory(item.imdbId);
                }}
              />
            )}
          </div>

          {/* ─── What it is ───────────────────────────────────────
              The overview and the scores. Under the episode list on a phone
              (a show you are part-way through is opened for its next episode,
              not its premise); beside the title on a desktop. */}
          {/* Sits on the backdrop's lower edge, level with the title, when
              there is a backdrop; with none, there is no edge to sit on and
              hanging it low left a hole above it, so it starts at the top. */}
          <div className={`order-3 space-y-6 empty:hidden lg:col-start-3 lg:row-start-1 ${heroArt ? "lg:self-end" : "lg:self-start"}`}>
            {item.description ? (
              <div>
                <h3 className={`mb-2 ${KICKER} text-ink-mute`}>Overview</h3>
                <p className="text-sm leading-relaxed [text-wrap:pretty] text-ink-dim">{item.description}</p>
              </div>
            ) : overviewPending ? (
              // The overview's place while the bundle that carries it is out.
              <div aria-hidden="true" data-testid="detail-overview-skeleton">
                <div className="skeleton mb-3 h-3 w-20 rounded" />
                <div className="space-y-2">
                  <div className="skeleton h-3.5 w-full rounded" />
                  <div className="skeleton h-3.5 w-full rounded" />
                  <div className="skeleton h-3.5 w-2/3 rounded" />
                </div>
              </div>
            ) : null}

            {/* External ratings: the profile's MDBList ratings when it has them
                on, else the scores that came with the title. The TMDB link is
                the last entry of whichever row is drawn. */}
            {mdbList.ratings.length > 0 ? (
              <MdbListRatings imdbId={item.imdbId} ratings={mdbList.ratings} tmdbId={item.tmdbId} type={item.type} />
            ) : (
              <ExternalRatings
                imdbId={item.imdbId}
                imdbRating={item.imdbRating}
                rtScore={item.rtScore}
                mcScore={item.mcScore}
                tmdbId={item.tmdbId}
                type={item.type}
                loading={sectionsLoading || mdbList.loading}
              />
            )}
          </div>

          {/* ─── Content: episodes, where to watch, cast, more like this ───
              A wrapper only on a desktop, where it is the wide column. Below
              that it is `contents`, and its sections take their place in the
              one column by `order`. */}
          <div className="contents lg:col-span-2 lg:row-start-3 lg:mt-12 lg:block lg:space-y-10">
            {/* Episodes, providers, cast and recommendations all come from the
                one bundle, so when it fails they fail together: one error in
                their place, rather than four sections that each quietly don't
                render and leave a short page that looks like a title with no
                data. */}
            {detailFailed && onRetryDetail && (
              <div className="order-2">
                <SectionError message="Couldn't load the details for this title." onRetry={onRetryDetail} />
              </div>
            )}
            {/* The episode list leads on a series: it is the most-used surface
                on the panel, and it used to sit below the ratings, the cast,
                the lists, the stars, the tags and the drop control. */}
            {item.type === "series" && (
              <div className="order-2 empty:hidden">
                <SeasonsSection
                  imdbId={item.imdbId}
                  showName={item.name}
                  seasons={seasons}
                  specials={detail?.specials ?? null}
                  target={episodeTarget}
                  loading={sectionsLoading}
                  onError={(msg) => onShowToast(msg, "error")}
                  onToast={onShowToast}
                  onWatched={() => void reloadHistory(item.imdbId)}
                />
              </div>
            )}

            <div className="order-4 empty:hidden">
              <ProvidersSection providers={providers} loading={sectionsLoading} />
            </div>

            <div className="order-5 empty:hidden">
              <CastSection cast={cast} loading={sectionsLoading} />
            </div>

            {/* A film's franchise (#1015), above "More like this": the
                films most like this one are the rest of its series. */}
            {item.type === "movie" && (
              <div className="order-8 empty:hidden">
                <CollectionSection
                  collection={detail?.collection ?? null}
                  pending={detail?.collectionPending === true}
                  currentImdbId={item.imdbId}
                  onSelect={handleSelectCollectionPart}
                  showToast={onShowToast}
                />
              </div>
            )}

            <div className="order-8 empty:hidden">
              <RecommendationsSection
                items={recommendations}
                loading={sectionsLoading || detail?.recommendationsPending === true}
                onSelect={handleSelectRecommendation}
              />
            </div>
          </div>

          {/* ─── Your tracking ─── the narrow column on a desktop, level with
              the primary actions: filing a title belongs beside logging it,
              not a screen below it with a hole in between. */}
          <div className="contents lg:col-start-3 lg:row-span-2 lg:row-start-2 lg:mt-6 lg:block lg:space-y-10 lg:self-start">
            {/* Lists, your rating and tags as one block: three controls that
                file the same title, where there used to be three sections
                under a divider. */}
            <section
              aria-labelledby={trackingHeadingId}
              className="order-6 space-y-4 rounded-2xl border p-4 border-line bg-surface"
            >
              <h3 id={trackingHeadingId} className={`${MICRO_LABEL} text-ink-mute`}>
                Your tracking
              </h3>
              <ListsSection
                imdbId={item.imdbId}
                type={item.type}
                name={item.name}
                initialListIds={item.lists}
                showToast={onShowToast}
              />
              <StarRating imdbId={item.imdbId} type={item.type} subject={spokenName} onToast={onShowToast} onError={(msg) => onShowToast(msg, "error")} />
              <TagsSection imdbId={item.imdbId} type={item.type} onError={(msg) => onShowToast(msg, "error")} />
            </section>

            <div className="order-7">
              <WatchHistorySection
                history={history}
                loading={historyLoading}
                onDeleteEvent={(event) => void handleDeleteEvent(event)}
                onEditDate={handleEditEventDate}
                hasMore={historyHasMore}
                loadingMore={loadingMoreHistory}
                onShowMore={() => void handleShowMoreHistory()}
                onNoteSaved={handleNoteSaved}
                onShowToast={onShowToast}
              />
            </div>
          </div>

          </div>
          </div>
          </div>
        </div>
      </div>

      {/* Watch Date Modal */}
      {watchTarget && (
        <WatchDateModal
          target={watchTarget}
          seasons={seasons}
          onLog={handleLog}
          loadReleaseDate={item.type === "series" ? loadReleaseDate : undefined}
          onClose={() => setWatchTarget(null)}
        />
      )}

      {/* Check-in Modal (series only). Opens on the same episode the primary
          action names, once that is known. */}
      {showCheckinModal && item.type === "series" && (
        <CheckInModal
          seriesName={item.name}
          seasons={seasons}
          defaultSeason={nextUp?.season ?? history.find((e) => e.season != null && e.season > 0)?.season ?? 1}
          defaultEpisode={nextUp?.episode ?? (history.find((e) => e.episode != null)?.episode ?? 0) + 1}
          onCheckIn={async (season, episode) => { await handleCheckin(season, episode); }}
          onClose={() => setShowCheckinModal(false)}
        />
      )}
    </>
  );
}
