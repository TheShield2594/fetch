import { createContext, type ReactNode, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react";
import { api } from "../api";
import { useAccount } from "./useAccount";
import { ProfileContext } from "./useProfile";
import { whenPageSettled } from "../utils/pageSettled";
import { timeAgo } from "../utils/timeAgo";
import {
  combineHealth,
  jobsHealth,
  mediaServersHealth,
  optionalKeyHealth,
  trackerHealth,
  webhookHealth,
  tmdbHealth,
  traktHealth,
  type JobStatus,
  type SectionHealth,
} from "../components/settings/health";

/**
 * The state of every integration the app can report on, keyed by the Settings
 * section id it belongs to.
 *
 * Ten requests, all of them a single row or a config read. That is more than
 * the Settings page used to make, and the trade is deliberate: only one section
 * is expanded on a first visit, so the panels that would otherwise answer these
 * questions never run — which is exactly why the answers weren't on screen.
 *
 * Each one is allowed to fail alone, and **a request that failed contributes no
 * entry at all**. This is the difference between "we asked and TMDB has no key"
 * and "we could not ask": both would otherwise render as `No key — artwork is
 * off`, and telling someone their key is missing because a request timed out is
 * worse than telling them nothing. A section with no entry shows no dot, and if
 * every request fails the summary line has nothing to count and says nothing.
 *
 * ── Why this is a provider ──
 *
 * It used to be a plain hook, called once, by the Settings page. The rail now
 * puts the same dots against its Sources rows, and two independent callers on
 * one screen would mean ten requests for five answers — on the Settings
 * route, where both are mounted at once.
 *
 * So one fetch lives above both of them, in the shell, and both read it.
 *
 * The result is still not written to the shared data cache. This is health: a
 * value from the last visit is worse than no value at all, because the whole
 * point of the row is to say what is true right now. Held in memory for the
 * life of the tab instead, and `refresh()` re-asks — which the Settings page
 * calls on mount, so the status board a reader has deliberately navigated to is
 * always current, while the rail's at-a-glance dots ride along on whatever the
 * last read said.
 *
 * ── When it asks ──
 *
 * Not until the page that was opened has settled (utils/pageSettled.ts): dots in
 * the rail are nothing anyone is waiting for, and ten requests beside a page's
 * own made it wait for them. The Settings page is the exception, whose content
 * this is: its `refresh()` on mount starts the first load at once.
 */
export type SettingsHealth = {
  sections: Record<string, SectionHealth>;
  refresh: () => void;
};

const SettingsHealthContext = createContext<SettingsHealth | null>(null);

export function SettingsHealthProvider({ children }: { children: ReactNode }) {
  const [sections, setSections] = useState<Record<string, SectionHealth>>({});
  // Bumping this re-runs the effect below. A counter rather than a callback
  // that fetches, so a refresh that arrives while one is in flight cancels it
  // through the same `cancelled` flag as an unmount.
  const [epoch, setEpoch] = useState(0);
  // Whether a load has ever landed. Gates `refresh` — see below.
  const settledRef = useRef(false);
  const [started, setStarted] = useState(false);
  useEffect(() => whenPageSettled(() => setStarted(true)), []);

  const refresh = useCallback(() => {
    /*
     * Folded into the first load rather than queued behind it.
     *
     * Opening /settings directly mounts the page *inside* this provider, and
     * React runs a child's effect before its parent's — so the page asks for a
     * refresh before the provider has started its own first load. Honouring
     * that sent ten requests, then ten more, for the same ten answers; nothing
     * aborts the first set, so both were on the wire together.
     *
     * Until a load has landed there is nothing to refresh: the one already
     * running will deliver an answer exactly as current as a re-ask would.
     * After that, every refresh is real — which is the case that matters, a
     * reader coming back to the status board later in the session.
     */
    setStarted(true);
    if (!settledRef.current) return;
    setEpoch((n) => n + 1);
  }, []);

  // The install-wide integrations only the admin can set up, whose status
  // requests would fail for anyone else, are asked only for the admin. The
  // profile's own sign-ins (Trakt, Simkl, MDBList, media servers) are everyone's, and
  // are asked again when the profile changes: they are that profile's answer.
  const { isAdmin } = useAccount();
  const profileId = useContext(ProfileContext)?.profile?.id ?? null;

  useEffect(() => {
    if (!started) return;
    let cancelled = false;

    // A request that throws — or a client method that isn't there — is the
    // same "could not ask", and becomes `null` rather than failing the rest.
    const ask = <T,>(read: () => Promise<T>): Promise<T | null> => Promise.resolve().then(read).catch(() => null);

    void (async () => {
      // `null` here means "the request failed", which is why every mapper below
      // is guarded rather than being handed the null. `undefined` never occurs.
      const [jobs, trakt, tmdb, omdb, rpdb, simkl, mdblist, mediaServers, webhook, mdblistKey] = await Promise.all([
        isAdmin ? ask(() => api.getJobStatus() as Promise<JobStatus>) : null,
        // Per profile, like Simkl: every account has its own Trakt sign-in,
        // and "Token expired" is theirs to see and fix (#1154).
        ask(() => api.getTraktStatus()),
        isAdmin ? ask(() => api.getTmdbStatus()) : null,
        isAdmin ? ask(() => api.getOmdbStatus()) : null,
        isAdmin ? ask(() => api.getRpdbStatus()) : null,
        ask(() => api.getSimklStatus()),
        ask(() => api.getMdbListStatus()),
        ask(() => api.getMediaServers()),
        ask(() => api.getWebhookKey()),
        ask(() => api.getMdbListKeyStatus()),
      ]);
      if (cancelled) return;

      const next: Record<string, SectionHealth> = {};
      if (tmdb) next.tmdb = tmdbHealth(tmdb);
      if (trakt) next.trakt = traktHealth(trakt, jobs, timeAgo, { optional: !isAdmin });
      if (omdb) next.omdb = optionalKeyHealth(omdb.configured);
      if (rpdb) next.rpdb = optionalKeyHealth(rpdb.configured);
      // The Trakt row above still reads `jobs` for its timestamp, and copes
      // with it being null — a missing "synced 4m ago" is a smaller loss
      // than a wrong one. Only the row that is *about* the jobs needs them.
      if (jobs) next["job-status"] = jobsHealth(jobs);
      if (simkl) next.simkl = trackerHealth(simkl, timeAgo);
      // MDBList's section holds the tracker sign-in and the ratings, and Media
      // servers' the sign-ins and the webhook (#1164): one state each, from
      // both halves. The ratings use the same MDBList account as the tracker,
      // by sign-in or a pasted key: either is enough.
      const mdblistHealth = combineHealth(
        mdblist ? trackerHealth(mdblist, timeAgo) : undefined,
        mdblistKey ? optionalKeyHealth(mdblistKey.hasKey || mdblistKey.signedIn) : undefined
      );
      if (mdblistHealth) next.mdblist = mdblistHealth;
      const serversHealth = combineHealth(
        mediaServers ? mediaServersHealth(mediaServers.servers, timeAgo) : undefined,
        webhook ? webhookHealth(webhook, timeAgo) : undefined
      );
      if (serversHealth) next["media-servers"] = serversHealth;

      settledRef.current = true;
      setSections(next);
    })();

    return () => { cancelled = true; };
  }, [started, epoch, isAdmin, profileId]);

  const value = useMemo(() => ({ sections, refresh }), [sections, refresh]);
  return <SettingsHealthContext.Provider value={value}>{children}</SettingsHealthContext.Provider>;
}

/**
 * Every integration's state, and a way to re-ask.
 *
 * Falls back to an empty report outside a provider rather than throwing, unlike
 * `useProfile`: a missing profile makes a component wrong, whereas a missing
 * health report makes it quiet — no dots, no summary — which is exactly what
 * this hook already renders while the first requests are in flight, and
 * what it renders forever if they all fail. A test that mounts one panel should
 * not have to stand up a provider to say nothing.
 */
export function useSettingsHealth(): SettingsHealth {
  return useContext(SettingsHealthContext) ?? EMPTY;
}

const NO_SECTIONS: Record<string, SectionHealth> = {};
const EMPTY: SettingsHealth = { sections: NO_SECTIONS, refresh: () => {} };
