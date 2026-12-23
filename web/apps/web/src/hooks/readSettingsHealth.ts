import { api } from "../api";
import {
  combineHealth,
  jobsHealth,
  mediaServersHealth,
  optionalKeyHealth,
  tmdbHealth,
  trackerHealth,
  traktHealth,
  webhookHealth,
  type JobStatus,
  type SectionHealth,
} from "../components/settings/health";
import { timeAgo } from "../utils/timeAgo";

/**
 * Asks every integration for its state (see useSettingsHealth.tsx, which loads
 * this once the page has settled). The install-wide ones, whose status requests
 * would fail for anyone else, are asked only for the admin.
 */
export async function readSettingsHealth(isAdmin: boolean): Promise<Record<string, SectionHealth>> {
  // A request that throws — or a client method that isn't there — is the
  // same "could not ask", and becomes `null` rather than failing the rest.
  const ask = <T,>(read: () => Promise<T>): Promise<T | null> => Promise.resolve().then(read).catch(() => null);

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
  return next;
}
