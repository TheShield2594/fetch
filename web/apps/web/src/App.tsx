import { lazy, Suspense, type ComponentType, useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { clearBootLanding } from "./utils/bootLanding";
import { Link, Navigate, Route, Routes, useLocation, useNavigate } from "react-router";
import { Search } from "lucide-react";
import { api, inviteCodeFromPath, type Profile, runtimeConfig } from "./api";
import { useCommandPalette } from "./hooks/useCommandPalette";
import { useGlobalShortcuts } from "./hooks/useGlobalShortcuts";
import { ErrorBoundary } from "./components/ErrorBoundary";
import { FetchLoader } from "./components/FetchLoader";
import { BrandMark } from "./components/BrandMark";
import { CardFocusRing } from "./components/CardFocusRing";
import { ShortcutsSheet } from "./components/ShortcutsSheet";
import { MobileTabBar } from "./components/MobileTabBar";
import { OfflineBanner } from "./components/OfflineBanner";
import { PhoneSettingsButton } from "./components/PhoneSettingsButton";
import { Sidebar, initialPinned } from "./components/Sidebar";
import { ProfileMenu } from "./components/ProfileMenu";
import { KidsGate } from "./components/KidsGate";
import { useRouteScroll } from "./hooks/useRouteScroll";
import { focusWhenUncovered } from "./hooks/useFocusTrap";
import { useOfflineWriteQueue } from "./hooks/useOfflineWriteQueue";
import { useScrolled } from "./hooks/useScrolled";
import { SettingsHealthProvider } from "./hooks/useSettingsHealth";
import { DEFAULT_THEME, type ThemeChoiceId, ThemeContext, toTheme, useTheme } from "./hooks/useTheme";
import { ToastProvider } from "./hooks/useToast";
import { TitlePanelProvider } from "./components/media-detail/titlePanel";
import { useMediaQuery } from "./hooks/useMediaQuery";
import { lockActiveProfile, ProfileProvider, useProfile } from "./hooks/useProfile";
import { useIdleLock } from "./hooks/useIdleLock";
import { AccountProvider } from "./hooks/useAccount";
import { useTranslation } from "react-i18next";
import { i18n } from "./i18n";
import {
  loadCalendarPage,
  loadDiscoverPage,
  loadHistoryPage,
  loadListsPage,
  loadNotFoundPage,
  loadProfileSwitcher,
  loadSearchPage,
  loadSettingsPage,
  loadShelfPage,
  loadProfilePage,
  loadSetupWizard,
  loadLandingPage,
  loadStatsPage,
  loadCommandPalette,
  loadPairPage,
  loadHelpPage,
  loadHelpSessionPage,
  loadShareSetupPage,
  loadImportSetupPage,
  loadSharedSetupPage,
  loadLinkPage,
  loadTvPage,
  loadTvSetupPage,
  schedulePrefetchOnIdle,
} from "./utils/routePrefetch";
import { isStandalone } from "./utils/displayMode";
import { lazyWithRetry } from "./utils/lazyWithRetry";
import { paletteShortcutHint, singleKeyShortcutsOn } from "./utils/shortcut";
import { RESUME_SETUP_EVENT, shouldResumeSetup } from "./utils/setupProgress";

/** Read once: the platform doesn't change under a running page. */
const SHORTCUT_HINT = paletteShortcutHint();

// Every page is its own chunk, the Shelf included: in the entry bundle it was
// downloaded by every other page. index.html starts the opened page's chunk
// during HTML parse (vite.config.ts's PAGE_MODULES), so it doesn't wait for the
// entry. The profile switcher and the setup wizard ride in their own chunks too.
//
// The loaders come from routePrefetch so a nav link can warm the very same chunk
// on hover, before the click that renders it.
// Shows only until the app is installed or the offer dismissed: off the cold start.
// An extra: with its chunk missing, the app goes on without the gesture
// rather than hand the whole shell to the error page.
const PullToRefresh = lazy((): Promise<{ default: ComponentType }> =>
  import("./components/PullToRefresh").then(
    (m) => ({ default: m.PullToRefresh }),
    () => ({ default: () => null })
  )
);
const InstallBanner = lazyWithRetry(() => import("./components/InstallBanner").then((m) => ({ default: m.InstallBanner })));
const ProfileSwitcher = lazyWithRetry(() => loadProfileSwitcher().then((m) => ({ default: m.ProfileSwitcher })));
const SetupWizard = lazyWithRetry(() => loadSetupWizard().then((m) => ({ default: m.SetupWizard })));
// The signed-out front page: only strangers and signed-out friends load it.
const LandingPage = lazyWithRetry(() => loadLandingPage().then((m) => ({ default: m.LandingPage })));

/** The plain sign-in card, for anyone the front page is in the way of. */
const SIGN_IN_PATH = "/signin";

// Closed on every cold start, and plenty of sessions never open it — but once
// it has been opened it stays mounted, so it keeps its query and results across
// a title opened from one of them.
const CommandPalette = lazyWithRetry(() => loadCommandPalette().then((m) => ({ default: m.CommandPalette })));

const ShelfPage = lazyWithRetry(() => loadShelfPage().then((m) => ({ default: m.ShelfPage })));
const CalendarPage = lazyWithRetry(() => loadCalendarPage().then((m) => ({ default: m.CalendarPage })));
// Discovery — trending, recommendations, the poster rails. This was the landing
// route until the Shelf took that job; it is now the second destination rather
// than the first, so it is code-split like every other one.
const DiscoverPage = lazyWithRetry(() => loadDiscoverPage().then((m) => ({ default: m.DiscoverPage })));
const HistoryPage = lazyWithRetry(() => loadHistoryPage().then((m) => ({ default: m.HistoryPage })));
const ListsPage = lazyWithRetry(() => loadListsPage().then((m) => ({ default: m.ListsPage })));
const NotFoundPage = lazyWithRetry(() => loadNotFoundPage().then((m) => ({ default: m.NotFoundPage })));
const SearchPage = lazyWithRetry(() => loadSearchPage().then((m) => ({ default: m.SearchPage })));
const SettingsPage = lazyWithRetry(() => loadSettingsPage().then((m) => ({ default: m.SettingsPage })));
const StatsPage = lazyWithRetry(() => loadStatsPage().then((m) => ({ default: m.StatsPage })));
const ProfilePage = lazyWithRetry(() => loadProfilePage().then((m) => ({ default: m.ProfilePage })));
const PairPage = lazyWithRetry(() => loadPairPage().then((m) => ({ default: m.PairPage })));
// Ask a helper: someone else's TV, opened by the code it shows.
const HelpPage = lazyWithRetry(() => loadHelpPage().then((m) => ({ default: m.HelpPage })));
const HelpSessionPage = lazyWithRetry(() => loadHelpSessionPage().then((m) => ({ default: m.HelpSessionPage })));
// Share my setup: a profile's addons and settings as a link, and the other end of it.
const ShareSetupPage = lazyWithRetry(() => loadShareSetupPage().then((m) => ({ default: m.ShareSetupPage })));
const ImportSetupPage = lazyWithRetry(() => loadImportSetupPage().then((m) => ({ default: m.ImportSetupPage })));
const SharedSetupPage = lazyWithRetry(() => loadSharedSetupPage().then((m) => ({ default: m.SharedSetupPage })));
const LinkPage = lazyWithRetry(() => loadLinkPage().then((m) => ({ default: m.LinkPage })));
const TvPage = lazyWithRetry(() => loadTvPage().then((m) => ({ default: m.TvPage })));
const TvSetupPage = lazyWithRetry(() => loadTvSetupPage().then((m) => ({ default: m.TvSetupPage })));
// Opened from a cast member in the title panel (#1301); names the tab itself.
const PersonPage = lazyWithRetry(() => import("./pages/PersonPage").then((m) => ({ default: m.PersonPage })));

const LoadingFallback = ({ label }: { label?: string }) => (
  <FetchLoader label={label ?? i18n.t("shell.app.loading")} className="items-center py-24" />
);

/**
 * What each route calls itself in the tab strip and the history menu.
 *
 * `index.html` ships one <title> for the whole app, which is right for the
 * document the server sends and wrong for every screen after it: a router that
 * never touches document.title leaves nine destinations all announcing
 * "Fetch", so the tab strip, the back-button menu and a screen reader's
 * page-title announcement carry no information at all.
 *
 * Kept beside the <Routes> below rather than on each page, so a new route can't
 * be added without the omission being visible here.
 */
// Keys in the shell catalogue (src/i18n/en.json), resolved when the title is written.
const ROUTE_TITLES: Record<string, string> = {
  "/": "shell.nav.shelf",
  "/search": "shell.nav.search",
  "/discover": "shell.nav.discover",
  "/lists": "shell.nav.lists",
  "/calendar": "shell.nav.calendar",
  "/history": "shell.nav.history",
  "/stats": "shell.nav.stats",
  "/settings": "shell.nav.settings",
  "/profile": "shell.app.title.profile",
  "/tv": "shell.nav.tv",
  "/tv/setup": "shell.app.title.tvSetup",
  "/pair": "shell.app.title.pair",
  "/help": "shell.app.title.help",
  "/share-setup": "shell.app.title.shareSetup",
  "/import-setup": "shell.app.title.importSetup",
};

const APP_NAME = "Fetch";

function routeName(pathname: string): string {
  // React Router matches "/lists/" to the Lists route as readily as "/lists",
  // so an exact lookup below would title it "Page not found" — a real
  // destination announcing itself as a dead link in the tab strip (#1067).
  // Normalised by dropping the trailing slashes; "/" itself is a destination,
  // not padding, and stays.
  const normalised = pathname.length > 1 ? pathname.replace(/\/+$/, "") : pathname;
  const key =
    ROUTE_TITLES[normalised] ??
    (normalised.startsWith("/person/")
      ? "shell.app.title.person"
      : isHelpPath(normalised)
        ? "shell.app.title.help"
        : "shell.app.title.notFound");
  return i18n.t(key);
}

/** The route's tab title: its name and the app's. */
const routeTitle = (pathname: string): string => documentTitle(routeName(pathname));

/** `/help` and `/help/<session>`: Ask a helper, which needs no profile of the helper's own. */
function isHelpPath(pathname: string): boolean {
  return pathname === "/help" || pathname.startsWith("/help/");
}

/** `/shared/setup/<code>`: a shared setup's public page, for anyone with the link. */
function isSharedSetupPath(pathname: string): boolean {
  return /^\/shared\/setup\/[^/]+\/?$/.test(pathname);
}

/** "Shelf · Fetch": a page's name, then the app's. */
function documentTitle(page: string): string {
  return i18n.t("shell.app.documentTitle", { page, app: APP_NAME });
}

/**
 * #1067: screens in the shell get their tab title from TitlePanelProvider,
 * which writes `routeTitle`'s answer — but the pre-shell branches below
 * return before that provider exists, so the setup wizard, the profile
 * picker, `/link` and the standalone `/pair` all sat under a tab that said
 * "Fetch" (or carried over whatever screen the person last had up). Each
 * branch names itself here instead. The landing page is the one exception:
 * it titles itself (LandingPage), and a child's effect runs before App's,
 * so `null` here is what leaves its own title standing.
 */
function preShellTitleFor(
  pathname: string,
  needsSetup: boolean,
  needsProfile: boolean,
  showsLanding: boolean
): string | null {
  if (pathname === "/link") return i18n.t("shell.app.title.pair");
  if (isSharedSetupPath(pathname)) return i18n.t("shell.app.title.sharedSetup");
  if (needsSetup) return showsLanding ? null : i18n.t("shell.app.title.signIn");
  if (needsProfile) {
    if (pathname === "/pair") return i18n.t("shell.app.title.pair");
    if (isHelpPath(pathname.replace(/\/+$/, ""))) return i18n.t("shell.app.title.help");
    return i18n.t("shell.app.title.whosWatching");
  }
  return null;
}

// The switcher is a full-screen modal, so suspending it to nothing would blank the
// screen between the click and the chunk arriving. Hold the overlay instead.
const ProfileSwitcherFallback = () => (
  <div
    className="overlay-scrim overlay-fade fixed inset-0 z-overlay flex items-center justify-center"
    aria-busy="true"
  >
    <LoadingFallback label={i18n.t("shell.app.loadingProfiles")} />
  </div>
);

export function App() {
  // Subscribed so the pre-shell tab titles below follow a language change.
  useTranslation();
  const location = useLocation();
  const navigate = useNavigate();
  // Signed in means a session (an HttpOnly cookie, recorded here by its id).
  // A browser from before accounts existed stored the API token instead: it
  // goes back through the wizard, which offers that token for creating the
  // admin. An invite link opens the wizard too, for whoever it was sent to.
  // A first run left part-way (a reload in the middle of the wizard) opens it
  // again at that step, unless it was put off with "Finish later" (#979).
  const [needsSetup, setNeedsSetup] = useState(
    () => !runtimeConfig.hasSession() || inviteCodeFromPath(location.pathname) !== null || shouldResumeSetup()
  );
  const [needsProfile, setNeedsProfile] = useState(() => !runtimeConfig.getProfileId());
  // Why the wizard opened, when a 401 ended a live session rather than the
  // browser simply having no session yet (#1142); the wizard says it.
  const [unauthorizedReason, setUnauthorizedReason] = useState<"expired" | null>(null);
  // index.html paints the front page's first screen for a signed-out visitor
  // at `/` before this runs; anything other than the front page clears it.
  const showsLanding =
    needsSetup &&
    location.pathname === "/" &&
    !runtimeConfig.hasSession() &&
    !runtimeConfig.getLegacyApiToken() &&
    !shouldResumeSetup();
  useLayoutEffect(() => {
    if (!showsLanding) clearBootLanding();
  }, [showsLanding]);
  const { theme, setTheme } = useTheme();
  const { open: paletteOpen, setOpen: setPaletteOpen } = useCommandPalette();
  // Open from `lg` up until someone unpins it; see `initialPinned`.
  const [sidebarPinned, setSidebarPinned] = useState(initialPinned);
  // The rail bleeds under the left notch and insets its own contents (see
  // Sidebar.tsx), so the space the shell reserves for it has to grow by the
  // same inset or the header and the page slide back under the housing.
  //
  // The header and the page ease that padding on the rail's own duration and
  // curve (`ease-settle`), so on pin and unpin the rail's edge and the page's
  // move together (#1094). Padding rather than a transform on the page: a
  // transform would make <main> the containing block for every `fixed` and
  // `sticky` thing inside it (the Search bar, the Shelf's filter bar).
  const sidebarPad = sidebarPinned
    ? "sm:pl-[calc(15rem_+_env(safe-area-inset-left))]"
    : "sm:pl-[calc(4rem_+_env(safe-area-inset-left))]";

  useEffect(() => {
    // Only the session's own death says why (#1142); the wizard's other
    // openings — a first run, the Shelf's "Finish setting up", a password to
    // change — are self-explanatory.
    const handleUnauthorized = (event?: Event) => {
      if (event instanceof CustomEvent && event.detail?.reason === "expired") setUnauthorizedReason("expired");
      setNeedsSetup(true);
    };
    window.addEventListener("fetch:unauthorized", handleUnauthorized);
    // The Shelf's "Finish setting up" card.
    window.addEventListener(RESUME_SETUP_EVENT, handleUnauthorized);
    // Signed in with a temporary password and not yet past choosing a new one
    // (a reload in the middle, say): the server refuses everything else, so
    // the wizard takes over again at its new-password step.
    window.addEventListener("fetch:password-change-required", handleUnauthorized);
    // A page that makes no protected request on load (`/pair`, say) would
    // otherwise never hear the 403, so the account is asked once at start.
    if (runtimeConfig.hasSession()) {
      api.getMe().then(
        (me) => {
          if (me.account?.mustChangePassword) handleUnauthorized();
        },
        () => {}
      );
    }
    return () => {
      window.removeEventListener("fetch:unauthorized", handleUnauthorized);
      window.removeEventListener(RESUME_SETUP_EVENT, handleUnauthorized);
      window.removeEventListener("fetch:password-change-required", handleUnauthorized);
    };
  }, []);

  useEffect(() => {
    // A PIN-protected profile's access token expired or was cleared — send the
    // user back to the profile picker to re-verify.
    const handleProfileLocked = () => setNeedsProfile(true);
    // Locked in another tab: the profile id is shared through localStorage
    // (and its token is one cookie for the whole browser), so its removal
    // there means this tab is locked too, and
    // should stop showing the profile now rather than at its next request.
    const handleStorage = (event: StorageEvent) => {
      if (event.key !== runtimeConfig.profileIdKey || event.newValue !== null) return;
      runtimeConfig.clearProfileId();
      setNeedsProfile(true);
    };
    window.addEventListener("fetch:profile-locked", handleProfileLocked);
    window.addEventListener("storage", handleStorage);
    return () => {
      window.removeEventListener("fetch:profile-locked", handleProfileLocked);
      window.removeEventListener("storage", handleStorage);
    };
  }, []);

  // #1067: whichever pre-shell branch is about to render names its tab here —
  // computed above the returns, because a hook under an early return is not
  // guaranteed to run — and the effect writes it once per branch. The shell
  // needs no such line: TitlePanelProvider titles it on every route, and
  // `null` here is what keeps this effect from overwriting that.
  const preShellTitle = preShellTitleFor(location.pathname, needsSetup, needsProfile, showsLanding);

  useEffect(() => {
    if (preShellTitle !== null) {
      document.title = documentTitle(preShellTitle);
    }
  }, [preShellTitle]);

  // Where a TV's QR code lands when the TV got its code from the pairing hub.
  // Whoever scans it is usually not signed in to this site (it is the hub, not
  // their website), so it comes before the setup wizard; signed in, the page
  // goes straight on to `/pair`.
  if (location.pathname === "/link") {
    return (
      <Suspense fallback={<LoadingFallback />}>
        <LinkPage />
      </Suspense>
    );
  }

  // A shared setup's link is for someone who may have no account here (or
  // use another Fetch website altogether), so it comes before the sign-in
  // screen and stands alone, like `/link` above. Signed in here, it also
  // offers to add the setup on this website.
  if (isSharedSetupPath(location.pathname)) {
    return (
      <Suspense fallback={<LoadingFallback />}>
        <Routes>
          <Route path="/shared/setup/:code" element={<SharedSetupPage />} />
        </Routes>
      </Suspense>
    );
  }

  if (needsSetup) {
    const setupDone = (next?: unknown) => {
      // An invite link, or the plain sign-in card, has done its job; the
      // app's own routes take over. Through the router: a bare
      // history.replaceState leaves it on `/invite/<code>`, which no route
      // matches (#978). The wizard's TV step can instead hand on to the
      // guided TV setup (#1045); anything else passed in (a click event) isn't
      // a destination.
      if (typeof next === "string" && next.startsWith("/")) {
        navigate(next, { replace: true });
      } else if (inviteCodeFromPath(location.pathname) !== null || location.pathname === SIGN_IN_PATH) {
        navigate("/", { replace: true });
      }
      setNeedsSetup(false);
      setUnauthorizedReason(null);
      setNeedsProfile(!runtimeConfig.getProfileId());
    };

    // Signed out at `/`: the front page, which signs a friend in from its
    // first row. Not for a first run on this browser (a token from before
    // accounts, or a run left part-way), and it hands off to the setup card
    // for anything only that handles (no admin yet, a temporary password).
    if (
      location.pathname === "/" &&
      !runtimeConfig.hasSession() &&
      !runtimeConfig.getLegacyApiToken() &&
      !shouldResumeSetup()
    ) {
      return (
        <Suspense fallback={<LoadingFallback />}>
          <LandingPage onSignedIn={setupDone} onNeedsWizard={() => navigate(SIGN_IN_PATH, { replace: true })} />
        </Suspense>
      );
    }

    return (
      <Suspense fallback={<LoadingFallback />}>
        <SetupWizard onComplete={setupDone} reason={unauthorizedReason} />
      </Suspense>
    );
  }

  // Signing a TV in is the account's business: `/devices/pair/confirm` takes no
  // profile, so a TV's QR code shouldn't first demand one (and its PIN). The
  // page stands alone here, without the shell, whose rail and status board are
  // all profile-scoped; leaving it for anywhere else brings the picker back.
  // (An invite link needs no such exception: it opens the setup wizard, which
  // is checked first.)
  if (needsProfile && location.pathname === "/pair") {
    return (
      <Suspense fallback={<LoadingFallback />}>
        <main className="mx-auto max-w-4xl px-6 py-6">
          <PairPage />
        </main>
      </Suspense>
    );
  }

  // Helping someone else's TV is the account's business too: the profile it
  // changes is the TV's, by its id, so the helper isn't first asked to pick
  // (and unlock) one of their own. Standalone, as `/pair` is above.
  if (needsProfile && isHelpPath(location.pathname.replace(/\/+$/, ""))) {
    return (
      <Suspense fallback={<LoadingFallback />}>
        <main className="mx-auto max-w-4xl px-6 py-6">
          <Routes>
            <Route path="/help" element={<HelpPage />} />
            <Route path="/help/:sessionId" element={<HelpSessionPage />} />
          </Routes>
        </main>
      </Suspense>
    );
  }

  if (needsProfile) {
    return (
      <Suspense fallback={<LoadingFallback />}>
        <ProfileSwitcher
          onSelected={(profile) => {
            runtimeConfig.setProfileId(profile.id);
            setNeedsProfile(false);
          }}
        />
      </Suspense>
    );
  }

  return (
    <ToastProvider>
    <AccountProvider>
    <ProfileProvider>
      {/* One health report for the whole shell: the rail's Sources rows and the
          Settings page's status board ask the same six questions, and they are
          both mounted at once on /settings. */}
      <SettingsHealthProvider>
      <AppShell
        sidebarPinned={sidebarPinned}
        setSidebarPinned={setSidebarPinned}
        sidebarPad={sidebarPad}
        paletteOpen={paletteOpen}
        setPaletteOpen={setPaletteOpen}
        theme={theme}
        setTheme={setTheme}
        location={location}
      />
      </SettingsHealthProvider>
    </ProfileProvider>
    </AccountProvider>
    </ToastProvider>
  );
}

function AppShell({
  sidebarPinned,
  setSidebarPinned,
  sidebarPad,
  paletteOpen,
  setPaletteOpen,
  theme,
  setTheme,
  location,
}: {
  sidebarPinned: boolean;
  setSidebarPinned: (pinned: boolean) => void;
  sidebarPad: string;
  paletteOpen: boolean;
  setPaletteOpen: (open: boolean) => void;
  theme: ReturnType<typeof useTheme>["theme"];
  setTheme: ReturnType<typeof useTheme>["setTheme"];
  location: ReturnType<typeof useLocation>;
}) {
  const { t } = useTranslation();
  const { profile, setProfile, patchProfile, switcherOpen, closeSwitcher, setProfileLoadFailed, profileLoadAttempt } = useProfile();
  const mainRef = useRef<HTMLElement>(null);
  const onSearchRoute = location.pathname === "/search";
  // From `sm` up on /search the header holds nothing but a hidden spacer: the
  // page has its own field and the rail holds Settings and the profile. An
  // empty banner landmark is noise in a landmark list, so there it is no
  // landmark (#1099).
  const wideScreen = useMediaQuery("(min-width: 640px)");
  const emptyHeader = onSearchRoute && wideScreen;
  // Drives the nav bar's material — see the header below, and useScrolled.
  const scrolled = useScrolled();
  // The page's own title has gone under the bar, so the bar says it (phones).
  const titleScrolled = useScrolled(40);
  // Only the installed app pulls to refresh: a tab has the browser's reload.
  // Read once; becoming installed is a fresh document but for Chrome's
  // install-from-a-tab, which gets the gesture at its next start.
  const [pullable] = useState(isStandalone);

  // Sends anything the service worker took while the connection was down, and
  // says what came of it. Mounted at the shell rather than on the pages that
  // make those writes: the tab that logs a watch offline is rarely the surface
  // still open when the network returns.
  useOfflineWriteQueue();

  // A PIN profile locks itself after the browser's chosen spell of inactivity
  // (Settings → Profile); off unless someone picked a limit on this browser.
  // While the profile's details haven't loaded (or failed to), whether it has
  // a PIN is unknown, so the lock stays armed: locking a profile without a PIN
  // only costs a tap on the picker, while leaving a PIN profile open would
  // break the limit someone chose.
  useIdleLock(profile ? Boolean(profile.hasPin) : true, lockActiveProfile);

  // Warm the title panel and ⌘K, which open with no hover to warn us first.
  // Waits for the page to settle, so it queues behind the page's own code and requests.
  useEffect(() => { schedulePrefetchOnIdle(); }, []);

  // W, M and 1–5 on a focused card (utils/cardShortcuts). The listener is
  // fetched once the shell is up rather than shipped in the entry.
  useEffect(() => {
    let live = true;
    let uninstall: (() => void) | undefined;
    void import("./utils/cardKeys").then(({ installCardShortcuts }) => {
      if (live) uninstall = installCardShortcuts();
    });
    return () => {
      live = false;
      uninstall?.();
    };
  }, []);

  // "/" to search and "g" then a letter to go to a page.
  useGlobalShortcuts({ openPalette: () => setPaletteOpen(true) });

  // Latches on first open and never unmounts after — see the lazy import above.
  const [paletteMounted, setPaletteMounted] = useState(paletteOpen);
  useEffect(() => { if (paletteOpen) setPaletteMounted(true); }, [paletteOpen]);

  // Client-side navigation leaves focus on the nav item that was clicked, so a
  // screen reader stays parked in the sidebar while the page behind it swaps
  // out. Move focus into the new content instead — but only on an actual route
  // change, not on the first render (where it would steal focus from the page
  // the user just loaded) and not on a hash change from the skip link, which
  // already lands there.
  //
  // It also stands down when the route it just navigated to has already put
  // focus somewhere inside the new content — SearchPage's query field claims it
  // with `autoFocus`, because typing is the whole point of arriving there.
  // Without this the two raced, and which one won depended on whether the
  // `/search` chunk happened to be warm: warm, the child committed first and
  // this effect took the focus straight back off the field; suspended, the
  // fallback committed first, this effect focused `<main>`, and the field then
  // mounted and won. Navigating to Search therefore sometimes landed you typing
  // and sometimes didn't, with no rule a user could learn — and a hover
  // warms that chunk, so the losing case was the common one. Yielding here makes the field win both ways, and needs no second
  // per-route list to stay in sync with: any page that focuses its own content
  // gets the same deference.
  //
  // "Inside" excludes `<main>` itself: arriving with focus still parked on it
  // from the previous navigation is not a page claiming anything, and skipping
  // the move there would leave a screen reader with nothing to announce.
  const previousPathname = useRef(location.pathname);
  useEffect(() => {
    if (previousPathname.current === location.pathname) return;
    previousPathname.current = location.pathname;
    const main = mainRef.current;
    const active = document.activeElement;
    if (main && active && active !== main && main.contains(active)) return;
    // The offset is useRouteScroll's: the top for a new page, the old one on Back.
    // Navigating from the More sheet or the palette, the page is still inert
    // under the closing overlay: focus waits for it to go (#1061).
    if (main) focusWhenUncovered(main);
  }, [location.pathname]);

  // Top of the page on a new route, back where it was on Back (#1055).
  useRouteScroll();

  useEffect(() => {
    let cancelled = false;
    const currentId = runtimeConfig.getProfileId();
    if (!currentId) return;
    void (async () => {
      try {
        const { profiles } = await api.getProfiles();
        if (cancelled) return;
        const current = profiles.find((p) => p.id === currentId);
        if (current) setProfile(current);
        else setProfileLoadFailed(true);
      } catch {
        // The indicator goes without a name, but the kids gate stays shut:
        // a profile that couldn't be read isn't known not to be a kids one.
        if (!cancelled) setProfileLoadFailed(true);
      }
    })();
    return () => { cancelled = true; };
  }, [setProfile, setProfileLoadFailed, profileLoadAttempt]);

  const handleProfileSelected = (next: Profile) => {
    setProfile(next);
  };

  /*
   * The theme belongs to the profile. When the profile arrives — on load, or
   * after a switch — its saved theme is applied; one that has never picked
   * keeps whatever this browser has. A pick is applied at once, cached in
   * localStorage for the next first paint, and saved to the profile. A save
   * that fails leaves the theme on in this browser, which is what the person
   * sees either way.
   */
  // A saved id this build does not know (one from a newer version, say) is Fetch.
  const syncedTheme = profile?.webTheme ? (toTheme(profile.webTheme) ?? DEFAULT_THEME) : null;
  useEffect(() => {
    if (syncedTheme) setTheme(syncedTheme);
  }, [profile?.id, syncedTheme, setTheme]);

  const chooseTheme = useCallback(
    (next: ThemeChoiceId) => {
      setTheme(next);
      if (!profile) return;
      patchProfile({ webTheme: next });
      void api.updateProfile(profile.id, { webTheme: next }).catch(() => undefined);
    },
    [profile, patchProfile, setTheme]
  );
  const themeChoice = useMemo(() => ({ theme, chooseTheme }), [theme, chooseTheme]);

  return (
    // Owns the one title panel and `?title=`, and names the tab: the route's
    // own title, or the open title's while there is one.
    <ThemeContext.Provider value={themeChoice}>
    <TitlePanelProvider pageTitle={routeTitle(location.pathname)} appName={APP_NAME}>
    <div className="min-h-screen w-full">
      {/* First focusable element in the shell: without it, reaching content
          means tabbing the whole sidebar and top bar on every route. */}
      <a
        href="#main-content"
        // `not-sr-only` zeroes the padding it restores, so the box has to be
        // rebuilt under the same variant rather than set unconditionally.
        // `focus-visible`, so it shows for the keyboard only (#1099).
        className="sr-only rounded-xl text-sm font-semibold shadow-e2 focus-visible:not-sr-only focus-visible:fixed focus-visible:left-4 focus-visible:top-4 focus-visible:z-blocking focus-visible:px-4 focus-visible:py-2.5 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-focus bg-page-1 text-ink border border-line-strong"
      >
        {t("shell.app.skipToContent")}
      </a>
      {/* One focus ring for every card, travelling between them. */}
      <CardFocusRing />
      {/*
       * Keyed on the profile, exactly as <Routes> below is, and for the same
       * reason — which only became a reason when the rail started holding data.
       *
       * `useCachedState` pins the cache scope each mount reads and writes
       * under, and deliberately never refreshes it: an answer that lands after
       * a profile switch belongs to whoever asked for it, and writing it under
       * the new scope is how one profile paints another's rows. Its note says
       * every consumer is a route page and route pages remount on a switch.
       * The rail is the first consumer that is chrome, and chrome does not
       * remount — so without this it would hold the previous profile's lists
       * for the life of the tab, and lose its own on the first load too (the
       * scope moves from empty to the real one the moment the profile lands).
       */}
      <Sidebar
        key={profile?.id ?? runtimeConfig.getProfileId() ?? "default"}
        pinned={sidebarPinned}
        onPinnedChange={setSidebarPinned}
        profileMenu={(expanded) => <ProfileMenu variant="rail" expanded={expanded} />}
      />
      {/* "?": the keyboard shortcuts. */}
      <ShortcutsSheet />
      {paletteMounted && (
        <Suspense fallback={null}>
          <CommandPalette open={paletteOpen} onClose={() => setPaletteOpen(false)} />
        </Suspense>
      )}
      {switcherOpen && (
        <Suspense fallback={<ProfileSwitcherFallback />}>
          <ProfileSwitcher onSelected={handleProfileSelected} onClose={closeSwitcher} />
        </Suspense>
      )}

      {/*
       * The nav bar.
       *
       * Transparent while the page is at the top and materialising once
       * anything has scrolled under it — tint, blur, and a hairline — which is
       * what a large-title bar does on the platform. At rest the page's own
       * title is the top of the screen and there is no chrome above it at all;
       * the bar exists to separate the controls from content only once there is
       * content to separate them from.
       *
       * `backdrop-filter` is declared unconditionally rather than toggled with
       * the tint: switching it on and off promotes and demotes a compositor
       * layer mid-scroll, which is a visible hitch on a phone. It is a blur of
       * nothing while the bar is transparent.
       */}
      <header
        className={`app-header fixed top-0 left-0 right-0 z-header backdrop-blur-xl transition-[padding,background-color,border-color] duration-base ease-settle border-b-[0.5px] ${scrolled ? "border-line [background-color:var(--bar-tint)]" : "border-transparent bg-transparent"} ${sidebarPad}`}
        // The glass theme tints the bar from a rule in index.css keyed to
        // this attribute rather than joining the inline style: its tint has
        // to win over the transparent-at-rest value below, which an inline
        // `!important` can't express, and the rule is scoped to the scrolled
        // state the attribute carries so the bar still rests transparent in
        // every theme (#1056).
        data-scrolled={scrolled ? "" : undefined}
        role={emptyHeader ? "none" : undefined}
      >
        <div className="safe-pr mx-auto flex max-w-[1400px] items-center justify-between gap-4 pl-4 py-2 [--gutter-r:1rem] sm:pl-6 sm:py-2.5 sm:[--gutter-r:1.5rem]">
          {/* The toolbar's search field opens the command palette, and is
              desktop only (`sm` up). On a phone the Search tab in the tab bar
              opens the Search page instead; the palette is a keyboard feature
              (⌘K / Ctrl K) with no phone entry point, by design (#1294), and a
              field up here as well would be a second search box that quietly
              does something else.

              Stood down on the search route itself, where the page puts its own
              field at the top of the content, with a spacer in its place so the
              controls on the right sit still between routes. ⌘K still reaches
              the palette from anywhere. */}
          {/* On a phone the rail and its wordmark are gone, so the mark sits
              here: Fetch on every screen, and the way back to the Shelf. */}
          <Link
            to="/"
            aria-label={t("shell.app.brandHome")}
            className="tap-target -ml-0.5 flex flex-none rounded-xl focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset sm:hidden"
          >
            <BrandMark className="h-8 w-8" />
          </Link>
          {/* Where you are, once the large title has scrolled away: the bar was
              an empty strip there. Decoration to assistive tech, which has the
              page's own h1. */}
          <span
            aria-hidden="true"
            className={`min-w-0 truncate text-headline font-semibold text-ink transition-[opacity,transform] duration-base ease-settle sm:hidden ${titleScrolled ? "" : "translate-y-1.5 opacity-0"}`}
          >
            {routeName(location.pathname)}
          </span>
          <div className="flex-1" aria-hidden={onSearchRoute ? "true" : undefined}>
            {!onSearchRoute && (
              <button
                type="button"
                onClick={() => setPaletteOpen(true)}
                // The name is "Search" and the shortcut its own property, so
                // a screen reader doesn't read the glyph out as "command K".
                aria-label={t("shell.app.search")}
                aria-keyshortcuts={singleKeyShortcutsOn() ? "Meta+K Control+K /" : "Meta+K Control+K"}
                // 44px tall under a finger on a touch tablet, and a ring for
                // the keyboard (#1099).
                className="hidden h-7 w-full max-w-[13.75rem] items-center gap-2 rounded-lg px-2.5 text-footnote transition-colors hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset sm:flex [@media(pointer:coarse)]:min-h-11 border-[0.5px] border-line text-ink-mute bg-surface"
              >
                <Search className="h-3.5 w-3.5 flex-none" />
                <span>{t("shell.app.search")}</span>
                <kbd className="ml-auto text-2xs font-medium text-ink-mute" aria-hidden="true">
                  {SHORTCUT_HINT}
                </kbd>
              </button>
            )}
          </div>

          {/* Two controls on a phone and none from `sm` up, where the rail
              holds both. Settings carries the status board's worst state as a
              dot; the avatar is the profile menu — switching profile, the
              theme, installing the app and signing out. The theme picker and
              the install offer used to be round buttons of their own here,
              four in a row on every page. */}
          <div className="flex min-w-0 items-center gap-3 sm:hidden">
            <PhoneSettingsButton />
            <ProfileMenu variant="header" />
          </div>
        </div>
      </header>

      {/* Main content */}
      <main
        id="main-content"
        ref={mainRef}
        // Not reachable by Tab — `-1` only makes it a valid target for the skip
        // link and for the focus move on route change.
        tabIndex={-1}
        aria-label={t("shell.app.mainContent")}
        // Bottom padding clears the floating tab bar (64px) and the gap it sits
        // in, so the last row of a grid isn't parked behind glass.
        //
        // Top padding follows the bar's own height rather than its own
        // number: `--header-h` in index.css is the one place the height
        // lives, and from `sm` up the content gets its usual 16px of air on
        // top of it (#1058).
        //
        // Built like the header: the rail's width is reserved on this outer
        // element, and the 1400px column, with its own gutter, sits inside it.
        // The offset used to replace the gutter outright, so from `sm` up the
        // page sat flush against the rail and 24px left of the header's search
        // box, and above ~1640px the two centred differently (#1054).
        className={`safe-pl pb-[calc(7rem+env(safe-area-inset-bottom))] pt-[var(--header-h)] focus:outline-none [--gutter-l:1.25rem] sm:pb-10 sm:pt-[calc(var(--header-h)_+_1rem)] transition-[padding] duration-base ease-settle ${sidebarPad}`}
      >
        <div className="safe-pr mx-auto max-w-[1400px] [--gutter-r:1.25rem] sm:pl-6 sm:[--gutter-r:1.5rem]">
          <OfflineBanner />
          <Suspense fallback={null}>
            <InstallBanner />
          </Suspense>
          {/* Keyed on the pathname so the entrance replays once per navigation.
              The key also remounts the outgoing page, which `<Routes>` does on a
              route change anyway — this only extends it to a same-element route
              (Discover's own link), where a replay is still what's wanted. */}
          <div key={location.pathname} className="route-enter">
            {/* The second boundary, inside the shell. main.tsx's wraps the whole
                tree, so before this one a render error on any page took the
                header, sidebar and tab bar down with it and left the user with no
                way to reach a page that still worked. This one contains the
                damage to the content column.

                Keyed on the pathname so the fallback belongs to the route that
                threw: without it, navigating away would carry the error state to
                the next page. It wraps <Suspense> rather than sitting inside it,
                so a lazy chunk that fails to load is caught here too. */}
            <ErrorBoundary key={location.pathname} variant="page">
              <Suspense fallback={<LoadingFallback />}>
                <Routes key={profile?.id ?? runtimeConfig.getProfileId() ?? "default"}>
                  <Route path="/" element={<ShelfPage />} />
                  <Route path="/search" element={<SearchPage />} />
                  <Route path="/discover" element={<DiscoverPage />} />
                  <Route path="/lists" element={<ListsPage />} />
                  <Route path="/calendar" element={<CalendarPage />} />
                  <Route path="/history" element={<HistoryPage />} />
                  <Route path="/stats" element={<StatsPage />} />
                  {/* A kids profile is kept out of the account's settings, its
                      data and device pairing; see KidsGate. */}
                  <Route path="/settings" element={<KidsGate title={t("shell.nav.settings")} reason={t("shell.app.kidsGate.settings")}><SettingsPage /></KidsGate>} />
                  <Route path="/profile" element={<ProfilePage />} />
                  {/* Everything about the TV: the TVs signed in, and what each
                      profile has on them. Pairing and the account's TVs are kept
                      from a kids profile as Settings is. */}
                  <Route path="/tv" element={<KidsGate title={t("shell.nav.tv")} reason={t("shell.app.kidsGate.tv")}><TvPage /></KidsGate>} />
                  {/* The guided setup, step by step as the device's own first run (#1045). */}
                  <Route path="/tv/setup" element={<KidsGate title={t("shell.nav.tv")} reason={t("shell.app.kidsGate.tv")}><TvSetupPage /></KidsGate>} />
                  {/* Home folders live on the TV page beside Home rows. This is
                      their short address. The old /collections one is retired:
                      it opened TV folders while sounding like the "Collection"
                      list, and now finds nothing rather than the wrong thing. */}
                  <Route path="/home-folders" element={<Navigate to="/tv?section=home-folders" replace />} />
                  {/* One place to manage profiles: Settings → Profile. */}
                  <Route path="/profiles" element={<Navigate to="/settings?section=profile" replace />} />
                  {/* Signed in already: the sign-in card has nothing to do. */}
                  <Route path={SIGN_IN_PATH} element={<Navigate to="/" replace />} />
                  <Route path="/person/:tmdbId" element={<PersonPage />} />
                  <Route path="/pair" element={<KidsGate title={t("shell.app.title.pair")} reason={t("shell.app.kidsGate.pair")}><PairPage /></KidsGate>} />
                  <Route path="/help" element={<KidsGate title={t("shell.app.title.help")} reason={t("shell.app.kidsGate.help")}><HelpPage /></KidsGate>} />
                  <Route path="/help/:sessionId" element={<KidsGate title={t("shell.app.title.help")} reason={t("shell.app.kidsGate.help")}><HelpSessionPage /></KidsGate>} />
                  <Route path="/share-setup" element={<KidsGate title={t("shell.app.title.shareSetup")} reason={t("shell.app.kidsGate.shareSetup")}><ShareSetupPage /></KidsGate>} />
                  <Route path="/import-setup" element={<KidsGate title={t("shell.app.title.importSetup")} reason={t("shell.app.kidsGate.tv")}><ImportSetupPage /></KidsGate>} />
                  <Route path="*" element={<NotFoundPage />} />
                </Routes>
              </Suspense>
            </ErrorBoundary>
          </div>
        </div>
      </main>

      {pullable && (
        <Suspense fallback={null}>
          <PullToRefresh />
        </Suspense>
      )}

      {/* Mobile bottom tab bar */}
      <MobileTabBar pathname={location.pathname} />
    </div>
    </TitlePanelProvider>
    </ThemeContext.Provider>
  );
}
