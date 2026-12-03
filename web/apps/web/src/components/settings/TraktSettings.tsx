import { userMessage } from "../../utils/userMessage";
import { useCallback, useEffect, useRef, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { api } from "../../api";
import { Link, Check, AlertCircle, RefreshCw, Unplug } from "lucide-react";
import { SyncFailure } from "./SyncFailure";
import { trackerSummaryText } from "./TrackerSignInSettings";
import { StatusBadge } from "./StatusBadge";
import { ConfirmReview } from "../ConfirmReview";
import { useSettingsHealth } from "../../hooks/useSettingsHealth";

// The server's counters, in the order they read best as a summary. Anything the
// server adds later still shows, under its raw key, rather than disappearing.
const IMPORT_LABELS: Record<string, string> = {
  historyMovies: "film plays",
  historyEpisodes: "episode plays",
  movies: "films watched (no play history)",
  episodes: "episodes watched (no play history)",
  ratings: "ratings",
  watchlistMovies: "watchlist films",
  watchlistShows: "watchlist shows",
  collectionMovies: "collection films",
  collectionShows: "collection shows",
  lists: "lists",
  listItems: "list items",
};

const summarizeImport = (imported: Record<string, number>): string => {
  const order = Object.keys(IMPORT_LABELS);
  const parts = Object.entries(imported)
    .filter(([key, count]) => count > 0 && key !== "skipped")
    .sort(([a], [b]) => {
      const rank = (key: string) => (order.indexOf(key) === -1 ? order.length : order.indexOf(key));
      return rank(a) - rank(b);
    })
    .map(([key, count]) => `${count.toLocaleString()} ${IMPORT_LABELS[key] ?? key}`);

  const imports =
    parts.length > 0 ? `Imported ${parts.join(", ")}.` : "Already up to date — nothing new to import.";

  // Its own sentence: what was skipped was not imported, and reading "…, 12
  // skipped" at the end of the list makes it sound as though it was.
  const skipped = imported.skipped ?? 0;
  return skipped > 0
    ? `${imports} Skipped ${skipped.toLocaleString()} ${skipped === 1 ? "entry" : "entries"} Fetch could not match.`
    : imports;
};

/** How often, and for how long, the panel asks again while a sign-in is open on trakt.tv. */
export const SIGN_IN_POLL_MS = 3000;
export const SIGN_IN_POLL_LIMIT_MS = 10 * 60 * 1000;

type TraktStatus = {
  connected: boolean;
  configured: boolean;
  expiresAt?: string | null;
  needsReconnect?: boolean;
  redirectUri?: string;
};

/**
 * A linked account Trakt no longer accepts: it refused the refresh token, so
 * syncing has stopped until it is signed in again. A stored expiry in the past
 * is not this; the server renews the token on its next request.
 */
export const traktTokenExpired = (status: TraktStatus | null): boolean => !!status?.connected && !!status.needsReconnect;

export function TraktSettings() {
  const [status, setStatus] = useState<TraktStatus | null>(null);
  // Set while a sign-in is open in another tab. The callback page there has
  // no way to tell this one (it is opened without an opener), so the panel
  // asks again every few seconds until the account shows up (#1156).
  const [awaitingSignIn, setAwaitingSignIn] = useState(false);
  // Each Connect click starts its own polling window, even while one that ran
  // out is still awaiting; `pollStopped` says the window has closed.
  const [signInAttempt, setSignInAttempt] = useState(0);
  const [pollStopped, setPollStopped] = useState(false);
  const [loading, setLoading] = useState(true);
  // The same two actions, in the same words, as Simkl and MDBList: Sync now
  // (what a scheduled sync does) and Import everything again (#1212).
  const [running, setRunning] = useState<"sync" | "import" | null>(null);
  const [importResult, setImportResult] = useState<string | null>(null);
  /** Which of the two failed and why, with a Retry. */
  const [runFailure, setRunFailure] = useState<{ action: "sync" | "import"; reason: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  // A failed status check is kept apart from a failed import or connection
  // action, so a refresh that succeeds only clears its own message.
  const [statusError, setStatusError] = useState<string | null>(null);
  // Numbers each status request. Mount and every return to the tab both ask,
  // and a slow earlier answer must not overwrite a newer one; disconnecting
  // also bumps it, so a check that read "connected" before the disconnect
  // cannot put the panel back to Connected.
  const statusRequestRef = useRef(0);
  /** Advanced by Disconnect, so a run that started before it writes no result. */
  const connectionRef = useRef(0);
  // Disconnecting stops every sync, so it asks first, as Clear history does.
  const [confirmingDisconnect, setConfirmingDisconnect] = useState(false);
  const [disconnecting, setDisconnecting] = useState(false);
  // The page header's pill and the sidebar's dot read the shared report, so
  // a change made here is told to it rather than left for the next visit.
  const { refresh: refreshHealth } = useSettingsHealth();

  const awaitingSignInRef = useRef(false);
  const fetchStatus = useCallback(async () => {
    const request = ++statusRequestRef.current;
    try {
      const s = await api.getTraktStatus();
      if (request !== statusRequestRef.current) return;
      setStatus(s);
      setStatusError(null);
      // A sign-in that was open has landed: stop asking, and tell the
      // header's pill and the rail's dot.
      if (awaitingSignInRef.current && s.connected && !traktTokenExpired(s)) {
        awaitingSignInRef.current = false;
        setAwaitingSignIn(false);
        refreshHealth();
      }
    } catch (err) {
      if (request !== statusRequestRef.current) return;
      setStatusError(userMessage(err, "Failed to fetch Trakt status"));
    } finally {
      setLoading(false);
    }
  }, [refreshHealth]);

  useEffect(() => { fetchStatus(); }, [fetchStatus]);

  const expired = traktTokenExpired(status);
  const linked = !!status?.connected && !expired;

  // While a sign-in is open, ask again until it lands, then stop. Capped, so
  // a tab abandoned on trakt.tv doesn't keep this one asking forever; the
  // visibility check below and "Check again" still work after that.
  useEffect(() => {
    if (!awaitingSignIn || linked) return;
    const started = Date.now();
    const timer = window.setInterval(() => {
      if (Date.now() - started >= SIGN_IN_POLL_LIMIT_MS) {
        window.clearInterval(timer);
        setPollStopped(true);
        return;
      }
      void fetchStatus();
    }, SIGN_IN_POLL_MS);
    return () => window.clearInterval(timer);
  }, [awaitingSignIn, signInAttempt, linked, fetchStatus]);

  // Sign-in happens on trakt.tv in another tab. Coming back to this one asks
  // again, so the panel says "Connected" without a reload (which, mid-setup,
  // used to cost the rest of the wizard: #979).
  useEffect(() => {
    const onVisible = () => {
      if (document.visibilityState === "visible") void fetchStatus();
    };
    document.addEventListener("visibilitychange", onVisible);
    return () => document.removeEventListener("visibilitychange", onVisible);
  }, [fetchStatus]);

  const connect = async () => {
    try {
      const { url } = await api.getTraktOAuthUrl();
      // `window.open` — unlike `<a target="_blank">` — does not imply
      // `noopener`, so without it trakt.tv keeps a `window.opener` handle on
      // this tab and could navigate it.
      window.open(url, "_blank", "noopener");
      setError(null);
      awaitingSignInRef.current = true;
      setAwaitingSignIn(true);
      setPollStopped(false);
      setSignInAttempt((attempt) => attempt + 1);
    } catch (err) {
      setError(userMessage(err, "Failed to get OAuth URL"));
    }
  };

  const disconnect = async () => {
    setDisconnecting(true);
    try {
      await api.traktDisconnect();
      statusRequestRef.current += 1;
      connectionRef.current += 1;
      setStatus((prev) => prev ? { ...prev, connected: false, expiresAt: null } : prev);
      setAwaitingSignIn(false);
      setImportResult(null);
      setRunFailure(null);
      setConfirmingDisconnect(false);
      refreshHealth();
    } catch (err) {
      setError(userMessage(err, "Disconnect failed"));
    } finally {
      setDisconnecting(false);
    }
  };

  const run = async (action: "sync" | "import") => {
    // A run that outlives its connection (Disconnect while it ran) reports nothing.
    const connection = connectionRef.current;
    const current = () => connectionRef.current === connection;
    setRunning(action);
    setImportResult(null);
    setRunFailure(null);
    setError(null);
    try {
      if (action === "sync") {
        const result = await api.traktSync();
        if (!current()) return;
        setImportResult(
          trackerSummaryText("Trakt", {
            movies: result.importedWatchEvents?.movies ?? 0,
            episodes: result.importedWatchEvents?.episodes ?? 0,
            watchlist: result.watchlist?.addedLocally ?? 0,
            skipped: 0,
            full: false,
          })
        );
        // History and watchlist went through; resume points are reported apart (the server answers 200).
        if (result.playback?.error) {
          setRunFailure({ action: "sync", reason: "resume points didn't come in from Trakt. Your history and watchlist did." });
        }
      } else {
        const result = await api.traktImport();
        if (!current()) return;
        setImportResult(summarizeImport(result.imported));
      }
    } catch (err) {
      if (!current()) return;
      setRunFailure({ action, reason: userMessage(err, "Trakt didn't answer. Check your connection, then retry.") });
    } finally {
      setRunning(null);
    }
  };

  if (loading) {
    return <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}><DotSpinner size={16} /> Checking Trakt status…</div>;
  }

  return (
    <div className="space-y-4">
      <div className="flex items-center gap-3">
        <StatusBadge
          ok={linked}
          bad={expired}
          label={expired ? "Token expired" : linked ? "Connected" : "Not connected"}
        />
        {status && !status.configured && (
          <span className="text-xs text-warning">Trakt isn't set up on the server (TRAKT_CLIENT_ID)</span>
        )}
      </div>

      {status?.redirectUri && !status.connected && status.configured && (
        <div className="rounded-xl px-4 py-3 space-y-1" style={{ border: "1px solid var(--border)", background: "var(--surface)" }}>
          <p className="text-xs" style={{ color: "var(--text-dim)" }}>
            Your Trakt app's <strong style={{ color: "var(--text-dim)" }}>Redirect URI</strong> must be set to:
          </p>
          <code className="block text-sm text-accent-text break-all select-all">{status.redirectUri}</code>
          <p className="text-xs" style={{ color: "var(--text-dim)" }}>
            Set this at trakt.tv under Settings &gt; Your API Apps &gt; Edit. A mismatch causes an OAuth error. Only the app's Client ID is needed; no Client Secret.
          </p>
        </div>
      )}

      {expired && (
        <p role="alert" className="flex items-start gap-2 text-sm text-danger">
          <AlertCircle size={16} className="shrink-0 mt-0.5" />
          Trakt's sign-in has expired, so nothing is syncing. Reconnect to pick up where it left off; nothing
          already imported is lost.
        </p>
      )}

      <div className="flex flex-wrap gap-2">
        {(!status?.connected || expired) && (
          <button
            type="button"
            onClick={connect}
            disabled={!status?.configured}
            className="btn-primary"
          >
            <Link size={16} /> {expired ? "Reconnect Trakt" : "Connect Trakt"}
          </button>
        )}
        {awaitingSignIn && !linked && (
          <button type="button" onClick={() => void fetchStatus()} className="btn-secondary">
            <RefreshCw size={16} /> Check again
          </button>
        )}
        {status?.connected && !confirmingDisconnect && (
          <>
            {linked && <>
            <button type="button" onClick={() => void run("sync")} disabled={running !== null} className="btn-secondary">
              {running === "sync" ? <DotSpinner size={16} /> : <RefreshCw size={16} />} Sync now
            </button>
            {/* A long, rare job, not what the panel is for. */}
            <button type="button" onClick={() => void run("import")} disabled={running !== null} className="btn-secondary">
              {running === "import" ? <><DotSpinner size={16} /> Importing…</> : "Import everything again"}
            </button>
            </>}
            <button
              type="button"
              onClick={() => setConfirmingDisconnect(true)}
              className="btn-secondary hover:bg-danger/15 hover:text-danger"
            >
              <Unplug size={16} /> Disconnect
            </button>
          </>
        )}
      </div>

      {awaitingSignIn && !linked && (
        <p role="status" aria-live="polite" className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
          {pollStopped ? (
            <>Finished signing in on trakt.tv? Use Check again to see it here.</>
          ) : (
            <><DotSpinner size={16} /> Finish signing in on trakt.tv. This updates by itself when you're done.</>
          )}
        </p>
      )}

      {status?.connected && confirmingDisconnect && (
        <ConfirmReview
          label="Disconnect Trakt"
          message={
            <>
              Disconnect Trakt? Fetch stops syncing with it: new watches and ratings stay here and are not sent
              to Trakt. Nothing already imported is removed, and you can connect again at any time.
            </>
          }
          confirmLabel="Disconnect"
          icon={<Unplug size={14} />}
          onConfirm={() => void disconnect()}
          onCancel={() => setConfirmingDisconnect(false)}
          busy={disconnecting}
          error={error}
          className="space-y-3 rounded-xl border p-3"
        />
      )}

      {linked && (
        <p className="text-xs" style={{ color: "var(--text-dim)" }}>
          Sync now brings in what is new since the last sync, as the scheduled sync does. Import everything again
          pulls everything Fetch can hold from Trakt: your entire watch history (every play,
          however far back, with its own date), ratings, watchlist, collection and personal lists. It can take
          several minutes on a large library; after it finishes, scheduled syncs only fetch what is new.
        </p>
      )}

      {importResult && (
        <p role="status" aria-live="polite" className="flex items-start gap-2 text-sm text-success">
          <Check size={16} className="shrink-0 mt-0.5" /> {importResult}
        </p>
      )}
      {runFailure && status?.connected && (
        <SyncFailure
          service="Trakt"
          action={runFailure.action}
          reason={runFailure.reason}
          busy={running !== null}
          onRetry={() => void run(runFailure.action)}
        />
      )}
      {(error ?? statusError) && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {error ?? statusError}
        </p>
      )}
    </div>
  );
}
