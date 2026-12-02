import { AlertCircle, RotateCcw } from "lucide-react";
import { useContext } from "react";
import { UNSAFE_LocationContext, Link } from "react-router";
import { useAccount } from "../../hooks/useAccount";

/**
 * What a tracker's Sync now or Import everything again says when it fails:
 * which of the two failed, the reason the server gave, a Retry, and — for an
 * admin, who can open it — a way to the Sync status page, where the scheduled
 * syncs' failures are listed too.
 */
export function SyncFailure({
  service,
  action,
  reason,
  busy,
  onRetry,
}: {
  /** "Trakt", "Simkl"… */
  service: string;
  action: "sync" | "import";
  reason: string;
  busy?: boolean;
  onRetry: () => void;
}) {
  const { isAdmin } = useAccount();
  // A Link needs a router; a panel rendered on its own (a test) just leaves it out.
  const inRouter = useContext(UNSAFE_LocationContext) !== null;
  const what = action === "sync" ? `Couldn't sync with ${service}` : `Couldn't import everything from ${service}`;

  return (
    <div role="alert" className="space-y-2 rounded-xl border px-3 py-2 text-sm" style={{ borderColor: "var(--border-strong)" }}>
      <p className="flex items-start gap-2 text-danger">
        <AlertCircle size={16} className="mt-0.5 flex-none" />
        <span>
          {what}: {reason}
        </span>
      </p>
      <div className="flex flex-wrap items-center gap-3">
        <button type="button" onClick={onRetry} disabled={busy} className="btn-secondary btn-sm">
          <RotateCcw size={14} /> Retry
        </button>
        {isAdmin && inRouter && (
          <Link to="/settings?section=job-status" className="text-xs text-accent-text underline underline-offset-2">
            See Sync status
          </Link>
        )}
      </div>
    </div>
  );
}
