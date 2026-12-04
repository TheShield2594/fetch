import type { JobFailure, JobRun, TmdbStatus } from "../../api";

/*
 * Settings, leading with health.
 *
 * Everything below is already in the app — the Sync Status section knows which
 * jobs failed, and each integration's own panel knows whether it has a key.
 * The problem was where it was: one level inside a collapsed accordion, so the
 * question that actually brings someone to this page — "why isn't my history
 * showing up?" — had to be answered by opening sections one at a time until
 * one of them looked wrong.
 *
 * So the state moves onto the row. A dot and a handful of words per section,
 * and a line at the top that counts them, which between them turn a list of
 * twenty-one sections into a status board that happens to be editable.
 *
 * The colour is never the whole message: `label` says which state a row is in,
 * because "connected" and "not set up" differ only in hue otherwise (SC 1.4.1),
 * and because "Token expired" is the actual answer to the question.
 */

/**
 * Four states, not three. The trio the app's --status-* tokens describe is
 * about things that are *working or not*; a source nobody has set up is doing
 * exactly what it was asked to and must not borrow the colour of a fault. That
 * distinction is also what makes the summary count meaningful — 5 of 6 healthy
 * says something; 5 of 18 would just be a list of features not in use.
 */
export type HealthTone = "ok" | "warn" | "bad" | "idle";

export type SectionHealth = {
  tone: HealthTone;
  /** Short enough for a row: "4m ago", "Token expired", "Not set up". */
  label: string;
  /**
   * The deployment's environment already supplies this, so there is nothing to
   * set here: Settings leaves the section out, and with it the board's tile and
   * its place in the summary count. The rail's worst-state dot still reads it.
   */
  setByServer?: true;
};

/*
 * Every mapper below takes its own status as a *non-null* value, on purpose.
 *
 * "We asked, and there is no key" and "we could not ask" are different answers,
 * and only the first belongs on a row: reporting `No key — artwork is off`
 * because a request timed out is worse than reporting nothing. The caller drops
 * a failed request instead of passing null down (see `useSettingsHealth`), and
 * these signatures are what stop that from quietly regressing.
 *
 * `jobs` is the exception and stays nullable: the sync rows read it only for a
 * timestamp, and a row that says "Connected" without a "synced 4m ago" is still
 * true.
 */

/** The status-dot modifier for a tone. `idle` takes the unmodified dot. */
/**
 * The worst state any section is in, if it is one someone should act on: what
 * the single dot on Settings says (the rail's row and the phone's gear). Each
 * reader only has the sections they can fix, so a friend never gets a dot for
 * the admin's keys.
 */
export function worstHealthTone(sections: Record<string, SectionHealth>): "bad" | "warn" | null {
  const tones = Object.values(sections).map((section) => section.tone);
  return tones.includes("bad") ? "bad" : tones.includes("warn") ? "warn" : null;
}

/** What the dot means, for a screen reader and a tooltip. */
export const worstHealthLabel = (tone: "bad" | "warn"): string =>
  tone === "bad" ? "something isn't working" : "something needs a look";

export const healthDotClass = (tone: HealthTone): string =>
  tone === "ok" ? "status-dot status-dot--ok"
    : tone === "warn" ? "status-dot status-dot--warn"
      : tone === "bad" ? "status-dot status-dot--bad"
        : "status-dot";

export type JobStatus = { failures: JobFailure[]; runs?: JobRun[] | undefined };

/**
 * When a named job last completed, as words, or null if it has never been seen.
 *
 * A source that is connected but has never actually run is not the same as one
 * that ran four minutes ago, and saying "Connected" for both is how a silently
 * broken webhook goes unnoticed for a week.
 */
export function lastRunLabel(
  jobs: JobStatus | null,
  job: string,
  timeAgo: (iso: string) => string
): string | null {
  const run = jobs?.runs?.find((r) => r.job === job);
  return run ? timeAgo(run.at) : null;
}

/** The recorded failure for a named job, if its last run was one. */
const failed = (jobs: JobStatus | null, job: string): JobFailure | undefined =>
  jobs?.failures.find((failure) => failure.job === job);

/**
 * Trakt.
 *
 * The three states that matter are genuinely different questions: no
 * credentials at all (nothing to fix), credentials but no account linked (one
 * click), and a linked account whose sign-in Trakt no longer accepts (which looks exactly
 * like "working" everywhere else in the UI, and is the single most common
 * reason history stops arriving).
 */
export function traktHealth(
  status: { connected: boolean; configured: boolean; expiresAt: string | null; needsReconnect?: boolean },
  jobs: JobStatus | null,
  timeAgo: (iso: string) => string,
  /**
   * Every profile has its own Trakt sign-in, and for anyone but the admin it
   * is a choice, as Simkl is: not connected is `idle` there, not a fault.
   */
  { optional = false }: { optional?: boolean } = {}
): SectionHealth {
  if (!status.configured) return { tone: "idle", label: "Not set up" };
  if (!status.connected) return { tone: optional ? "idle" : "warn", label: "Not connected" };

  // Only a refresh Trakt refused: a stored expiry in the past is renewed by
  // the next request, so it says nothing on its own.
  if (status.needsReconnect) {
    return { tone: "bad", label: "Token expired" };
  }

  // A failing poll outranks a recent success: the last run we recorded may
  // predate the failure, and "4m ago" beside a broken sync is a lie of omission.
  if (failed(jobs, "trakt-history-poll")) return { tone: "bad", label: "Last sync failed" };

  const last = lastRunLabel(jobs, "trakt-history-poll", timeAgo);
  return { tone: "ok", label: last ? `Synced ${last}` : "Connected" };
}

/**
 * Simkl and MDBList: a profile's own tracker sign-in.
 *
 * Unlike Trakt these are per profile and optional, so not being signed in is
 * a choice rather than a fault — `idle`, not `warn`. A server without the
 * service's client id can't offer the sign-in at all, which is the same idle
 * state with a different reason.
 */
export function trackerHealth(
  status: { configured: boolean; connected: boolean; lastSyncedAt: string | null },
  timeAgo: (iso: string) => string
): SectionHealth {
  if (!status.configured) return { tone: "idle", label: "Not set up" };
  if (!status.connected) return { tone: "idle", label: "Not connected" };
  return { tone: "ok", label: status.lastSyncedAt ? `Synced ${timeAgo(status.lastSyncedAt)}` : "Connected" };
}

/**
 * Plex, Jellyfin and Emby: how many servers are linked and when the most
 * recent of them last synced.
 */
export function mediaServersHealth(
  servers: readonly { lastSyncedAt: string | null }[],
  timeAgo: (iso: string) => string
): SectionHealth {
  if (servers.length === 0) return { tone: "idle", label: "Not set up" };
  const latest = servers
    .map((server) => server.lastSyncedAt)
    .filter((at): at is string => !!at)
    .sort()
    .at(-1);
  const count = `${servers.length} ${servers.length === 1 ? "server" : "servers"}`;
  return latest
    ? { tone: "ok", label: `${count} · synced ${timeAgo(latest)}` }
    : { tone: "ok", label: `${count} linked` };
}

/**
 * Plex, Jellyfin and Emby webhooks: whether the account has a link, and
 * whether anything has come through it.
 *
 * A link made today that has seen nothing is a setup in progress, not a
 * fault. One that has been there a day and still seen nothing is the silently
 * broken webhook — pasted into the wrong field, or the server can't reach
 * this one — which is exactly what the row is for.
 */
export function webhookHealth(
  status: { configured: boolean; createdAt: string | null; lastUsedAt?: string | null | undefined },
  timeAgo: (iso: string) => string,
  now = Date.now()
): SectionHealth {
  if (!status.configured) return { tone: "idle", label: "Not set up" };
  if (status.lastUsedAt) {
    return { tone: "ok", label: `Last delivery ${timeAgo(status.lastUsedAt)}` };
  }
  const made = status.createdAt ? Date.parse(status.createdAt) : NaN;
  const settling = Number.isFinite(made) && now - made < 24 * 60 * 60 * 1000;
  return settling
    ? { tone: "ok", label: "Waiting for the first delivery" }
    : { tone: "warn", label: "Nothing received yet" };
}

/**
 * TMDB is the one key whose absence is a fault rather than a preference —
 * without it there is no artwork, no runtime and no episode list, so the whole
 * app is visibly degraded. The optional keys below get `idle` for the same
 * state.
 */
export function tmdbHealth(status: TmdbStatus): SectionHealth {
  if (!status.configured) return { tone: "warn", label: "Not set up — no artwork" };
  if (status.source === "env") return { tone: "ok", label: "Ready (set by the server)", setByServer: true };
  return { tone: "ok", label: "Ready" };
}

/** OMDB, RPDB: extra ratings and prettier posters. Nice to have, never a fault. */
export function optionalKeyHealth(configured: boolean, whenSet = "Ready"): SectionHealth {
  return configured ? { tone: "ok", label: whenSet } : { tone: "idle", label: "Not set up" };
}

/** The scheduled jobs as a whole, which is what the Sync Status section is. */
export function jobsHealth(jobs: JobStatus): SectionHealth {
  const count = jobs.failures.length;
  if (count > 0) return { tone: "bad", label: `${count} failing` };
  const overran = (jobs.runs ?? []).filter((run) => run.overran).length;
  if (overran > 0) return { tone: "warn", label: `${overran} overrunning` };
  return { tone: "ok", label: "All healthy" };
}

/**
 * The line under the page title.
 *
 * Counts only what has been set up, because that is the number a reader can
 * act on: "5 of 6 healthy" is a status report, "5 of 18" would be a list of
 * features not in use dressed as a problem. Sources nobody has configured are
 * mentioned separately, in passing, and only when there are any.
 */
export function healthSummary(sections: Record<string, SectionHealth>): string {
  const all = Object.values(sections);
  const live = all.filter((health) => health.tone !== "idle");
  const healthy = live.filter((health) => health.tone === "ok").length;

  if (live.length === 0) {
    return all.length > 0 ? "Nothing connected yet" : "";
  }

  // Said as an answer, not a ratio to decode: "All working", or how many
  // need a look.
  const broken = live.length - healthy;
  const head = broken === 0 ? "All working" : `${broken} ${broken === 1 ? "needs" : "need"} a look`;
  const idle = all.length - live.length;
  return idle > 0 ? `${head} · ${idle} not set up` : head;
}

const TONE_RANK: Record<SectionHealth["tone"], number> = { idle: 0, ok: 1, warn: 2, bad: 3 };

/**
 * One section's state where it holds two things that each have one (#1164):
 * Media servers' sign-ins and its webhook, MDBList's sign-in and its ratings
 * key. Something set up beats nothing set up, and of two set up the one that
 * needs a look wins, so a quiet webhook isn't hidden behind a working sign-in.
 * Either may be missing (its request failed): the other stands alone.
 */
export function combineHealth(first: SectionHealth | undefined, second: SectionHealth | undefined): SectionHealth | undefined {
  if (!first) return second;
  if (!second) return first;
  return TONE_RANK[second.tone] > TONE_RANK[first.tone] ? second : first;
}

