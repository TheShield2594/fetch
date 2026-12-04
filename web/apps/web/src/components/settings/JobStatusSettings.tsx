import { userMessage } from "../../utils/userMessage";
import { useEffect, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { SectionError } from "../SectionError";
import { AlertTriangle, Timer } from "lucide-react";
import { api, type JobFailure, type JobRun } from "../../api";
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
  "media-server-sync": "Plex, Jellyfin & Emby sync",
  "scrobble-cleanup": "Scrobble session cleanup",
  "auth-cleanup": "Sign-in record cleanup",
  "episode-notifications": "Upcoming episode notifications",
  "ai-recommendations": "AI recommendations refresh",
};

const jobLabel = (job: string) => JOB_LABELS[job] ?? job;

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

  useEffect(() => {
    void (async () => {
      try {
        const result = await api.getJobStatus();
        setFailures(result.failures);
        setRuns(result.runs ?? []);
      } catch (err) {
        setError(userMessage(err, "Failed to load job status"));
      } finally {
        setLoading(false);
      }
    })();
  }, [attempt]);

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
  const timed = runs.filter((run) => run.durationMs !== null);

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
          {timed.map((run) => (
            <div key={`run-${run.job}`} className="flex items-baseline gap-2">
              <dt className="truncate">{jobLabel(run.job)}</dt>
              <dd className="ml-auto flex-none">
                {run.durationMs !== null && formatDuration(run.durationMs)} · {timeAgo(run.at)}
              </dd>
            </div>
          ))}
        </dl>
      )}
    </div>
  );
}
