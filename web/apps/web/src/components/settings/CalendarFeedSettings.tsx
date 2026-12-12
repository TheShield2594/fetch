import { userMessage } from "../../utils/userMessage";
import { useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, CalendarPlus, RefreshCw, X } from "lucide-react";
import { api } from "../../api";
import { apiUrl } from "../../utils/shareLinks";
import { CopyLinkField } from "../CopyLinkField";
import { LoadErrorBanner } from "../LoadErrorBanner";
import { loadErrorMessage } from "../../utils/loadError";
import { ConfirmReview } from "../ConfirmReview";
import { useResource } from "../../hooks/useResource";

async function loadFeedPath(): Promise<string | null> {
  const feed = await api.getCalendarFeed();
  // `path` is a string or null; anything else would read as still loading.
  if (typeof feed?.path !== "string" && feed?.path !== null) throw new TypeError("Unexpected answer");
  return feed.path;
}

const feedLoadMessage = (err: unknown) => loadErrorMessage(err, "the calendar feed");

/**
 * This profile's calendar as a feed a phone or desktop calendar can subscribe
 * to. A calendar app can't sign in, so the feed's address is its own key: it
 * is off until turned on here, and replacing or turning it off stops the old
 * address working.
 */
export function CalendarFeedSettings() {
  const feed = useResource(loadFeedPath, feedLoadMessage);
  // What turning the feed on or off left, over what the load said.
  const [changed, setChanged] = useState<{ path: string | null } | null>(null);
  const path = changed ? changed.path : feed.data;
  const setPath = (next: string | null) => setChanged({ path: next });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // A failed load is not "the feed is off": offering "Turn on" then would
  // issue a new address and break every calendar subscribed to the old one.
  const loadError = feed.error;
  // Replacing the address or turning the feed off, confirmed first (#1168):
  // every calendar subscribed to the address stops updating.
  const [confirming, setConfirming] = useState<"replace" | "off" | null>(null);

  const run = async (action: () => Promise<string | null>) => {
    setConfirming(null);
    setBusy(true);
    setError(null);
    try {
      setPath(await action());
    } catch (err) {
      setError(userMessage(err, "Couldn't change the calendar feed."));
    } finally {
      setBusy(false);
    }
  };
  const enable = () => run(async () => (await api.enableCalendarFeed()).path);
  const disable = () => run(async () => {
    await api.disableCalendarFeed();
    return null;
  });

  if (path === undefined && loadError) {
    return <LoadErrorBanner message={loadError} onRetry={feed.reload} className="" />;
  }

  if (path === undefined) {
    return (
      <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-mute)" }}>
        <DotSpinner size={16} /> Loading…
      </div>
    );
  }

  return (
    <div className="space-y-4 text-sm" style={{ color: "var(--text-dim)" }}>
      <p className="leading-relaxed">
        Subscribe to this profile's calendar from your phone or computer: upcoming episodes of what you're watching
        and what's on your Watchlist, and your Watchlist films' release dates.
      </p>

      {path ? (
        <>
          <CopyLinkField label="Calendar feed address" url={apiUrl(path)} />
          <p className="text-xs" style={{ color: "var(--text-mute)" }}>
            In your calendar app, add a calendar by URL (Apple: Add Subscription Calendar; Google: From URL) and paste
            this. Anyone with the address can read the feed, so replace it if it gets out.
          </p>
          {confirming ? (
            <ConfirmReview
              label={confirming === "replace" ? "Replace the calendar feed address?" : "Turn off the calendar feed?"}
              message={
                confirming === "replace"
                  ? "Replace the address? Every calendar subscribed to this one stops updating, until it is given the new one."
                  : "Turn off the feed? Every calendar subscribed to it stops updating. Turning it back on makes a new address."
              }
              confirmLabel={confirming === "replace" ? "Replace address" : "Turn off"}
              icon={confirming === "replace" ? <RefreshCw size={14} /> : <X size={14} />}
              onConfirm={() => void (confirming === "replace" ? enable() : disable())}
              onCancel={() => setConfirming(null)}
              busy={busy}
            />
          ) : (
            <div className="flex flex-wrap gap-2">
              <button type="button" onClick={() => setConfirming("replace")} disabled={busy} className="btn-secondary">
                {busy ? <DotSpinner size={16} /> : <RefreshCw size={16} />} Replace address
              </button>
              <button type="button" onClick={() => setConfirming("off")} disabled={busy} className="btn-secondary">
                <X size={16} /> Turn off
              </button>
            </div>
          )}
        </>
      ) : (
        <button type="button" onClick={() => void enable()} disabled={busy} className="btn-secondary">
          {busy ? <DotSpinner size={16} /> : <CalendarPlus size={16} />} Turn on the calendar feed
        </button>
      )}

      {error && (
        <p role="alert" className="flex items-center gap-2 text-danger"><AlertCircle size={16} /> {error}</p>
      )}
    </div>
  );
}
