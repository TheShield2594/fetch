import { useState } from "react";
import { AlertCircle, Check, RefreshCw } from "lucide-react";
import { api } from "../../api";
import { userMessage } from "../../utils/userMessage";
import { DotSpinner } from "../DotSpinner";
import { ConfirmReview } from "../ConfirmReview";

/**
 * Re-fetching every title's metadata from TMDB. Install-wide, and the server
 * lets only the admin do it, so it sits with the server's own jobs under Sync
 * status rather than in a profile's Data, where it used to open the section
 * for a reader who could never use it (#1164).
 */
export function MetadataSyncSettings() {
  const [confirming, setConfirming] = useState(false);
  const [syncing, setSyncing] = useState(false);
  const [result, setResult] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const refreshAll = async () => {
    setSyncing(true);
    setResult(null);
    setError(null);
    try {
      const res = await api.refreshAllMetadata();
      setResult(
        res.processed === undefined
          ? `Refreshed ${res.refreshed} of ${res.total} items` // older API: total is the batch size
          : `Refreshed ${res.refreshed} of the ${res.processed} stalest items (${res.total} in library)`
      );
    } catch (err) {
      setError(userMessage(err, "Metadata sync failed"));
    } finally {
      setSyncing(false);
    }
  };

  return (
    <div className="space-y-4">
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        Re-fetch metadata (posters, descriptions, etc.) from TMDB for the tracked titles that were refreshed longest ago, a
        batch at a time.
      </p>
      {/* Secondary and asked first: a long job against the TMDB quota, not
          something to start by brushing a button. */}
      {confirming ? (
        <ConfirmReview
          label="Refresh stalest metadata"
          message={<>Re-fetch posters and details for a batch of the stalest titles in the library? It can take a few minutes and uses TMDB requests. Each run takes the titles refreshed longest ago. Nothing you have logged changes.</>}
          confirmLabel="Refresh now"
          tone="primary"
          icon={<RefreshCw size={14} />}
          onConfirm={() => { setConfirming(false); void refreshAll(); }}
          onCancel={() => setConfirming(false)}
          className="space-y-3 rounded-xl border p-3"
        />
      ) : (
        <button type="button" onClick={() => setConfirming(true)} disabled={syncing} className="btn-secondary">
          {syncing ? <><DotSpinner size={16} /> Refreshing…</> : "Refresh stalest metadata"}
        </button>
      )}
      {result && <p className="flex items-center gap-2 text-sm text-success"><Check size={16} /> {result}</p>}
      {error && <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>}
    </div>
  );
}
