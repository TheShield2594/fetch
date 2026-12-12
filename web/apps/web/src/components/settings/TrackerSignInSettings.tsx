import { userMessage } from "../../utils/userMessage";
import { useResource } from "../../hooks/useResource";
import { useCallback, useEffect, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, ExternalLink, RefreshCw, Unplug } from "lucide-react";
import { api, type TrackerSyncSummary } from "../../api";
import { StatusBadge } from "./StatusBadge";
import { SyncFailure } from "./SyncFailure";
import { ConfirmReview } from "../ConfirmReview";
import { plural } from "../../utils/plural";

export const trackerSummaryText = (name: string, summary: TrackerSyncSummary): string => {
  const parts = [
    summary.movies > 0 ? plural(summary.movies, "film") : null,
    summary.episodes > 0 ? plural(summary.episodes, "episode") : null,
    summary.watchlist > 0 ? `${summary.watchlist} on the Watchlist` : null,
  ].filter(Boolean);
  return parts.length > 0 ? `Brought in ${parts.join(", ")}.` : `Nothing new on ${name}.`;
};

export type TrackerPending = { userCode: string; verificationUrl: string; verificationUrlComplete?: string; interval: number };

export type TrackerStatus = {
  configured: boolean;
  connected: boolean;
  username: string | null;
  lastSyncedAt: string | null;
  pending: TrackerPending | null;
};

export type TrackerSignInApi = {
  status: () => Promise<TrackerStatus>;
  start: () => Promise<TrackerPending>;
  poll: () => Promise<{ result: string; status: TrackerStatus }>;
  sync: (full: boolean) => Promise<TrackerSyncSummary>;
  disconnect: () => Promise<unknown>;
};

/**
 * A profile's own account on a tracking service that signs in the way the TV
 * does it, with a code entered on the service's site (Simkl, MDBList). Once
 * connected, plays, watchlist adds and scrobbles go to it, and its history and
 * watchlist come in on a schedule.
 */
export function TrackerSignInSettings({
  name,
  envVar,
  intro,
  client,
}: {
  name: string;
  envVar: string;
  intro: string;
  client: TrackerSignInApi;
}) {
  const loadStatus = useCallback(() => client.status(), [client]);
  const loadMessage = useCallback((err: unknown) => userMessage(err, `Couldn't load ${name}.`), [name]);
  const loaded = useResource(loadStatus, loadMessage);
  // What a check, a sign-in, a sync or a disconnect returned, over what the load said.
  const [changed, setChanged] = useState<TrackerStatus | null>(null);
  const status = changed ?? loaded.data ?? null;
  const setStatus = (next: TrackerStatus | ((current: TrackerStatus | null) => TrackerStatus | null)) =>
    setChanged((current) => (typeof next === "function" ? next(current ?? loaded.data ?? null) : next));
  const [busy, setBusy] = useState<"connect" | "sync" | "disconnect" | null>(null);
  // An action's own failure; until one is tried (undefined), the load's.
  const [actionError, setError] = useState<string | null | undefined>(undefined);
  const error = actionError === undefined ? loaded.error : actionError;
  const [result, setResult] = useState<string | null>(null);
  /** Which of Sync now and Import everything again failed, and why. */
  const [syncFailure, setSyncFailure] = useState<{ full: boolean; reason: string } | null>(null);

  // While a code is waiting to be entered, check every `interval` seconds.
  // Each answer replaces `status`, which schedules the next check, or stops
  // once it is connected or the code has expired.
  //
  // A failed check counts in `failedPolls`, which schedules the next one too,
  // further apart each time (up to 8×). Without it one dropped request stopped
  // the checks for good, and a code approved afterwards was never noticed (#1153).
  const pending = status && !status.connected ? status.pending : null;
  const [failedPolls, setFailedPolls] = useState(0);
  useEffect(() => {
    if (!pending) return;
    const backoff = 2 ** Math.min(failedPolls, 3);
    const timer = window.setTimeout(() => {
      void (async () => {
        try {
          const { result: outcome, status: next } = await client.poll();
          setFailedPolls(0);
          if (outcome === "expired") setError("The code expired before it was entered. Start again.");
          else if (outcome === "denied") setError(`The sign-in was declined on ${name}.`);
          else setError(null);
          setChanged(outcome === "pending" ? { ...next, pending: next.pending ?? pending } : next);
        } catch (err) {
          setError(userMessage(err, `Couldn't check the ${name} sign-in.`));
          setFailedPolls((n) => n + 1);
        }
      })();
    }, pending.interval * 1000 * backoff);
    return () => window.clearTimeout(timer);
  }, [client, name, pending, status, failedPolls]);

  const connect = async () => {
    setBusy("connect");
    setError(null);
    try {
      const pin = await client.start();
      setStatus((current) => (current ? { ...current, pending: pin } : current));
    } catch (err) {
      setError(userMessage(err, `Couldn't start the ${name} sign-in.`));
    } finally {
      setBusy(null);
    }
  };

  // Disconnect and Import everything again ask first (#1168), as Trakt's do.
  const [confirming, setConfirming] = useState<"import" | "disconnect" | null>(null);

  const sync = async (full: boolean) => {
    setConfirming(null);
    setBusy("sync");
    setError(null);
    setResult(null);
    setSyncFailure(null);
    let summary;
    try {
      summary = await client.sync(full);
    } catch (err) {
      setSyncFailure({ full, reason: userMessage(err, `${name} didn't answer. Check your connection, then retry.`) });
      setBusy(null);
      return;
    }
    setResult(trackerSummaryText(name, summary));
    // Only the "Last synced" line: the sync itself went through, so a failure
    // here is no reason to offer it again.
    try {
      setStatus(await client.status());
    } catch {
      /* the next load shows it */
    } finally {
      setBusy(null);
    }
  };

  const disconnect = async () => {
    setConfirming(null);
    setBusy("disconnect");
    setError(null);
    try {
      await client.disconnect();
      setResult(null);
      setSyncFailure(null);
      setStatus(await client.status());
    } catch (err) {
      setError(userMessage(err, `Couldn't disconnect ${name}.`));
    } finally {
      setBusy(null);
    }
  };

  if (!status && !error) {
    return (
      <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-mute)" }}>
        <DotSpinner size={16} /> Loading…
      </div>
    );
  }

  return (
    <div className="space-y-4 text-sm" style={{ color: "var(--text-dim)" }}>
      <p className="leading-relaxed">{intro}</p>

      {status && (
        <StatusBadge
          ok={status.connected}
          label={status.connected ? `Connected${status.username ? ` as ${status.username}` : ""}` : "Not connected"}
        />
      )}

      {status && !status.configured && (
        <p role="alert" className="flex items-center gap-2 text-warning">
          <AlertCircle size={16} /> {name} isn't set up on this server yet: the admin needs to set {envVar}.
        </p>
      )}

      {status?.pending && !status.connected && (
        <div className="space-y-2 rounded-xl p-3" style={{ border: "1px solid var(--border)", background: "var(--bg-1)" }}>
          <p>
            Go to{" "}
            <a href={status.pending.verificationUrlComplete ?? status.pending.verificationUrl} target="_blank" rel="noopener noreferrer" className="underline">
              {status.pending.verificationUrl} <ExternalLink size={12} className="inline" />
            </a>{" "}
            and enter this code:
          </p>
          <p className="font-mono text-2xl tracking-widest" style={{ color: "var(--text)" }} aria-label={`${name} code`}>
            {status.pending.userCode}
          </p>
          <p className="flex items-center gap-2 text-xs" style={{ color: "var(--text-mute)" }}>
            <DotSpinner size={12} /> Waiting for you to enter it…
          </p>
        </div>
      )}

      {result && <p role="status">{result}</p>}
      {syncFailure && status?.connected && (
        <SyncFailure
          service={name}
          action={syncFailure.full ? "import" : "sync"}
          reason={syncFailure.reason}
          busy={busy !== null}
          onRetry={() => void sync(syncFailure.full)}
        />
      )}
      {error && (
        <p role="alert" className="flex items-center gap-2 text-danger">
          <AlertCircle size={16} /> {error}
        </p>
      )}

      {status?.connected && confirming && (
        <ConfirmReview
          label={confirming === "import" ? `Import everything again from ${name}?` : `Disconnect ${name}?`}
          message={
            confirming === "import"
              ? `Import everything again from ${name}? Fetch reads all of it again, not just what is new since the last sync. On a large library that takes several minutes.`
              : `Disconnect ${name}? Fetch stops syncing with it. Nothing already imported is removed, and you can connect again at any time.`
          }
          confirmLabel={confirming === "import" ? "Import everything again" : "Disconnect"}
          icon={confirming === "import" ? <RefreshCw size={14} /> : <Unplug size={14} />}
          tone={confirming === "import" ? "primary" : "danger"}
          onConfirm={() => void (confirming === "import" ? sync(true) : disconnect())}
          onCancel={() => setConfirming(null)}
          busy={busy !== null}
        />
      )}

      <div className="flex flex-wrap gap-2">
        {status?.connected ? (
          confirming ? null : (
          <>
            <button type="button" className="btn-secondary" disabled={busy !== null} onClick={() => void sync(false)}>
              {busy === "sync" ? <DotSpinner size={16} /> : <RefreshCw size={16} />} Sync now
            </button>
            <button type="button" className="btn-secondary" disabled={busy !== null} onClick={() => setConfirming("import")}>
              Import everything again
            </button>
            <button type="button" className="btn-secondary" disabled={busy !== null} onClick={() => setConfirming("disconnect")}>
              <Unplug size={16} /> Disconnect
            </button>
          </>
          )
        ) : (
          <button
            type="button"
            className="btn-primary"
            disabled={busy !== null || !status?.configured}
            onClick={() => void connect()}
          >
            {busy === "connect" ? <DotSpinner size={16} /> : null}
            {status?.pending ? "Get a new code" : `Connect ${name}`}
          </button>
        )}
      </div>
      {status?.lastSyncedAt && (
        <p className="text-xs" style={{ color: "var(--text-mute)" }}>
          Last synced {new Date(status.lastSyncedAt).toLocaleString()}.
        </p>
      )}
    </div>
  );
}

const simklClient: TrackerSignInApi = {
  status: () => api.getSimklStatus(),
  start: () => api.startSimklPin(),
  poll: () => api.pollSimklPin(),
  sync: (full) => api.syncSimkl(full),
  disconnect: () => api.disconnectSimkl(),
};

const mdbListClient: TrackerSignInApi = {
  status: () => api.getMdbListStatus(),
  start: () => api.startMdbListDevice(),
  poll: () => api.pollMdbListDevice(),
  sync: (full) => api.syncMdbList(full),
  disconnect: () => api.disconnectMdbList(),
};

export function SimklSettings() {
  return (
    <TrackerSignInSettings
      name="Simkl"
      envVar="SIMKL_CLIENT_ID"
      client={simklClient}
      intro="Connect this profile's Simkl account. What you watch here goes to Simkl, and your Simkl history and plan-to-watch list come into Fetch. This is separate from the TV's Simkl sign-in."
    />
  );
}

export function MdbListSettings() {
  return (
    <TrackerSignInSettings
      name="MDBList"
      envVar="MDBLIST_CLIENT_ID"
      client={mdbListClient}
      intro="Connect this profile's MDBList account. What you watch here goes to MDBList, and your MDBList watched history and watchlist come into Fetch. This is separate from the TV's MDBList sign-in."
    />
  );
}
