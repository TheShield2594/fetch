import { userMessage } from "../../utils/userMessage";
import { useCallback, useEffect, useRef, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { SectionError } from "../SectionError";
import { AlertTriangle, Play, Timer } from "lucide-react";
import { api, ApiError, type JobFailure, type JobRun } from "../../api";
import { StatusBadge } from "./StatusBadge";
import { timeAgo } from "../../utils/timeAgo";

const JOB_LABELS: Record<string, string> = {
  "trakt-history-poll": "Trakt history sync",
  "trakt-watchlist-sync": "Trakt watchlist sync",
  "trakt-playback-sync": "Trakt resume points",
  "trakt-list-sync": "Trakt linked lists sync",
  "simkl-sync": "Simkl sync",
  "mdblist-sync": "MDBList sync",
  "mdblist-list-sync": "MDBList linked lists sync",
  "tmdb-list-sync": "TMDB linked lists sync",
  "media-server-sync": "Plex, Jellyfin & Emby sync",
  "scrobble-cleanup": "Scrobble session cleanup",
  "auth-cleanup": "Sign-in record cleanup",
  "episode-notifications": "Upcoming episode notifications",
  "ai-recommendations": "AI recommendations refresh",
};

const jobLabel = (job: string) => JOB_LABELS[job] ?? job;

// Long enough for most ticks to finish and record their run; a slow one shows
// its new time on the next visit.
const REFRESH_AFTER_RUN_MS = 5000;

type RunState = { kind: "starting" } | { kind: "started" | "running" | "error"; text: string };

const formatDuration = (ms: number): string => {
  if (ms < 1000) return `${ms} ms`;
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)}s`;
  const minutes = Math.floor(ms / 60_000);
  const seconds = Math.round((ms % 60_000) / 1000);
  return seconds ? `${minutes}m ${seconds}s` : `${minutes}m`;
};

// These scheduled jobs run on a timer with no user in the loop, so a failure
// is otherwise silent unless Sentry is configured (opt-in, off by default —
// see README's Security section). This surfaces the last failure of each so
// it's visible without needing Sentry.
export function JobStatusSettings() {
  const [loading, setLoading] = useState(true);
  const [failures, setFailures] = useState<JobFailure[]>([]);
  const [runs, setRuns] = useState<JobRun[]>([]);
  const [error, setError] = useState<string | null>(null);
  // A failed load can be tried again (#1161): each attempt re-runs the effect.
  const [attempt, setAttempt] = useState(0);

  const load = useCallback(async () => {
    const result = await api.getJobStatus();
    setFailures(result.failures);
    setRuns(result.runs ?? []);
  }, []);

  useEffect(() => {
    void (async () => {
      try {
        await load();
      } catch (err) {
        setError(userMessage(err, "Failed to load job status"));
      } finally {
        setLoading(false);
      }
    })();
  }, [attempt, load]);

  // "Run now" (#1322): what each press did, by job, and the timer that
  // re-reads the status once the run has had time to record itself.
  const [runStates, setRunStates] = useState<Record<string, RunState>>({});
  const refreshTimer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  useEffect(() => () => clearTimeout(refreshTimer.current), []);

  const runNow = async (job: string) => {
    setRunStates((prev) => ({ ...prev, [job]: { kind: "starting" } }));
    let next: RunState;
    try {
      await api.runJobNow(job);
      next = { kind: "started", text: "Started. It runs with the others in its group." };
      clearTimeout(refreshTimer.current);
      // A failed re-read leaves the times as they were; the next visit catches up.
      refreshTimer.current = setTimeout(() => void load().catch(() => {}), REFRESH_AFTER_RUN_MS);
    } catch (err) {
      next = err instanceof ApiError && err.status === 409
        ? { kind: "running", text: "Already running." }
        : { kind: "error", text: userMessage(err, "Couldn't start this job") };
    }
    setRunStates((prev) => ({ ...prev, [job]: next }));
  };

  // Back to the checking state, then a fresh attempt (#1161).
  const retry = () => {
    setLoading(true);
    setError(null);
    setAttempt((n) => n + 1);
  };

  if (loading) {
    return (
      <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
        <DotSpinner size={16} /> Checking background job status…
      </div>
    );
  }

  if (error) {
    // #1161: the shared retry card, as Stats and History already use — a
    // bare error leaves a dead section behind.
    return <SectionError message={error} onRetry={retry} />;
  }

  // A job that takes longer than the interval it is scheduled on has the next
  // tick dropped — it is quietly running less often than configured, which a
  // list of failures can't show because nothing failed. A first-run Trakt
  // backfill against a large account is the case this exists for.
  const overrunning = runs.filter((run) => run.overran);
  // Runnable jobs are listed even without a duration (a run recorded before
  // durations were), so each has its "Run now".
  const timed = runs.filter((run) => run.durationMs !== null || run.runnable);

  return (
    <div className="space-y-3">
      {failures.length === 0 && (
        <div className="flex items-center gap-3">
          <StatusBadge ok label="All scheduled jobs healthy" />
        </div>
      )}

      {failures.length > 0 && (
        <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
          These background jobs failed on their most recent run. They'll clear automatically once a run succeeds again.
        </p>
      )}

      {failures.map((failure) => (
        <div
          key={failure.job}
          className="flex flex-col gap-1 rounded-xl border px-4 py-3 text-sm"
          style={{ borderColor: "var(--border)", background: "var(--bg-1)" }}
        >
          <div className="flex items-center gap-2 font-semibold" style={{ color: "var(--text)" }}>
            <AlertTriangle size={16} className="flex-none text-warning" />
            {jobLabel(failure.job)}
            <span className="ml-auto text-xs font-normal" style={{ color: "var(--text-mute)" }}>
              {timeAgo(failure.failedAt)}
            </span>
          </div>
          <p className="font-mono text-xs break-words" style={{ color: "var(--text-dim)" }}>{failure.message}</p>
        </div>
      ))}

      {overrunning.map((run) => (
        <div
          key={`overran-${run.job}`}
          className="flex flex-col gap-1 rounded-xl border px-4 py-3 text-sm"
          style={{ borderColor: "var(--border)", background: "var(--bg-1)" }}
        >
          <div className="flex items-center gap-2 font-semibold" style={{ color: "var(--text)" }}>
            <Timer size={16} className="flex-none text-warning" />
            {jobLabel(run.job)}
            <span className="ml-auto text-xs font-normal" style={{ color: "var(--text-mute)" }}>
              {run.durationMs !== null && formatDuration(run.durationMs)}
            </span>
          </div>
          <p className="text-xs leading-relaxed" style={{ color: "var(--text-dim)" }}>
            Took longer than its scheduled interval, so the next run was skipped. Harmless for a one-off backfill;
            if it keeps happening, give this job a longer interval.
          </p>
        </div>
      ))}

      {timed.length > 0 && (
        <dl className="space-y-1 text-xs" style={{ color: "var(--text-mute)" }}>
          {timed.map((run) => {
            const state = runStates[run.job];
            return (
              <div key={`run-${run.job}`} className="flex flex-wrap items-center gap-x-2 gap-y-1">
                <dt className="min-w-0 truncate">{jobLabel(run.job)}</dt>
                <dd className="ml-auto flex flex-none items-center gap-2">
                  <span>
                    {run.durationMs !== null && <>{formatDuration(run.durationMs)} · </>}
                    {timeAgo(run.at)}
                  </span>
                  {run.runnable && (
                    <button
                      type="button"
                      onClick={() => void runNow(run.job)}
                      disabled={state?.kind === "starting"}
                      aria-label={`Run ${jobLabel(run.job)} now`}
                      className="btn-secondary px-2 py-1 text-xs"
                    >
                      {state?.kind === "starting" ? <DotSpinner size={12} /> : <Play size={12} aria-hidden="true" />}
                      Run now
                    </button>
                  )}
                </dd>
                {state && state.kind !== "starting" && (
                  <dd
                    role={state.kind === "error" ? "alert" : "status"}
                    className={`basis-full${state.kind === "error" ? " text-danger" : ""}`}
                  >
                    {state.text}
                  </dd>
                )}
              </div>
            );
          })}
        </dl>
      )}
    </div>
  );
}
