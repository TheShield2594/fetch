import { prisma } from "./prisma.js";
import type { JobStreak } from "./admin-alerts.js";

// Persists the outcome of each scheduled background job's last run to the KV
// table so a self-hoster without Sentry configured (the default — no error data
// leaves the server unless opted in) can still notice a silently-broken sync
// from the Settings page, instead of it only ever showing up in server logs.
const JOB_STATUS_KEY_PREFIX = "job-status:";

export type JobName =
  | "trakt-history-poll"
  | "trakt-watchlist-sync"
  | "trakt-playback-sync"
  | "trakt-list-sync"
  | "simkl-sync"
  | "mdblist-sync"
  | "mdblist-list-sync"
  | "tmdb-list-sync"
  | "media-server-sync"
  | "scrobble-cleanup"
  | "auth-cleanup"
  | "episode-notifications"
  | "ai-recommendations";

const MAX_MESSAGE_LENGTH = 2000;

/** How long the run took, and the interval it is scheduled on. */
export type JobTiming = { durationMs: number; intervalMs?: number };

type StoredRun = {
  status: "ok" | "failed";
  message?: string;
  durationMs?: number;
  overran?: boolean;
  /** How many runs in a row have failed, this one included. Absent on a row from before it was counted. */
  failures?: number;
};

// A run that outlasts its own interval is the shape of the overlap bug the
// scheduler's in-flight guard now prevents: the tick it collided with was
// dropped, so the job is effectively running less often than configured. Worth
// surfacing rather than leaving in a log line nobody reads.
const didOverrun = (timing: JobTiming | undefined): boolean =>
  timing?.intervalMs !== undefined && timing.durationMs > timing.intervalMs;

/**
 * Stores the run and returns the failing streak it leaves and the one it
 * found, which is what decides whether the admin is told (lib/admin-alerts.ts).
 * A failed row from before streaks were counted reads as a streak of one.
 */
const write = async (job: JobName, run: Omit<StoredRun, "failures">): Promise<JobStreak> => {
  const key = JOB_STATUS_KEY_PREFIX + job;
  const previous = await prisma.kV.findUnique({ where: { key }, select: { value: true } });
  const before = previous ? parseRun(previous.value) : null;
  const previousFailures = before?.status === "failed" ? (before.failures ?? 1) : 0;
  const failures = run.status === "failed" ? previousFailures + 1 : 0;

  const value = JSON.stringify(run.status === "failed" ? { ...run, failures } : run);
  const now = new Date();
  await prisma.kV.upsert({
    where: { key },
    create: { key, value, updatedAt: now },
    update: { value, updatedAt: now },
  });
  return { job, failures, previousFailures, message: run.message ?? null };
};

export async function recordJobFailure(job: JobName, error: unknown, timing?: JobTiming): Promise<JobStreak> {
  const message = (error instanceof Error ? error.message : String(error)).slice(0, MAX_MESSAGE_LENGTH);
  return write(job, {
    status: "failed",
    message,
    ...(timing ? { durationMs: timing.durationMs, overran: didOverrun(timing) } : {}),
  });
}

export async function recordJobSuccess(job: JobName, timing?: JobTiming): Promise<JobStreak> {
  return write(job, {
    status: "ok",
    ...(timing ? { durationMs: timing.durationMs, overran: didOverrun(timing) } : {}),
  });
}

export type JobRun = {
  job: JobName;
  status: "ok" | "failed";
  /** The error, for a failed run; null for a successful one. */
  message: string | null;
  /** Wall-clock duration, or null for a run recorded before durations were. */
  durationMs: number | null;
  /** The run outlasted its own interval, so the tick that followed was dropped. */
  overran: boolean;
  at: string;
};

export type JobFailure = { job: JobName; message: string; failedAt: string };

// Rows written before this file stored JSON hold the bare failure message, and
// upgrading shouldn't lose the failure a self-hoster is currently looking at.
// Anything that isn't one of our own records reads as the failure it used to be.
const parseRun = (value: string): StoredRun => {
  try {
    const parsed: unknown = JSON.parse(value);
    if (
      typeof parsed === "object" &&
      parsed !== null &&
      ((parsed as StoredRun).status === "ok" || (parsed as StoredRun).status === "failed")
    ) {
      return parsed as StoredRun;
    }
  } catch {
    // Not JSON at all — a legacy message.
  }
  return { status: "failed", message: value };
};

/** The last run of every job that has run since the process last started fresh. */
export async function getJobRuns(): Promise<JobRun[]> {
  const rows = await prisma.kV.findMany({
    where: { key: { startsWith: JOB_STATUS_KEY_PREFIX } },
    orderBy: { updatedAt: "desc" },
  });

  return rows.map((row) => {
    const run = parseRun(row.value);
    return {
      job: row.key.slice(JOB_STATUS_KEY_PREFIX.length) as JobName,
      status: run.status,
      message: run.message ?? null,
      durationMs: run.durationMs ?? null,
      overran: run.overran ?? false,
      at: row.updatedAt.toISOString(),
    };
  });
}

/** The failures among a set of runs, in the shape the Settings page reads. */
export function failuresFrom(runs: JobRun[]): JobFailure[] {
  return runs
    .filter((run) => run.status === "failed")
    .map((run) => ({ job: run.job, message: run.message ?? "", failedAt: run.at }));
}
