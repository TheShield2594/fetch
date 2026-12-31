import { useCallback, useEffect, useRef, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { SectionError } from "../SectionError";
import { type AccountEvent, api } from "../../api";
import { useResource } from "../../hooks/useResource";
import { timeAgo } from "../../utils/timeAgo";
import { describeUserAgent } from "../../utils/userAgent";

/** What each event the API records is called here. Unknown kinds show their code. */
const EVENT_LABELS: Record<string, string> = {
  sign_in: "Signed in",
  sign_in_failed: "Failed sign-in attempt",
  password_changed: "Password changed",
  password_reset: "Password reset",
  pin_changed: "Profile PIN changed",
  pin_removed: "Profile PIN removed",
  pin_cleared: "Forgotten PIN cleared",
  pin_locked: "Profile locked after wrong PINs",
  tv_paired: "TV signed in",
  tv_signed_out: "TV signed out",
  help_joined: "A helper joined a TV",
  setup_shared: "Shared a setup link",
  session_revoked: "A browser was signed out",
  signed_out_everywhere: "Signed out everywhere else",
  username_changed: "Username changed",
  admin_granted: "Became the admin",
  admin_transferred: "Handed admin on",
  addon_url_rotated: "Stremio addon URL replaced",
  totp_enabled: "Two-factor sign-in turned on",
  totp_disabled: "Two-factor sign-in turned off",
  totp_failed: "Wrong two-factor code",
  recovery_code_used: "Recovery code used",
  access_token_created: "Access token made",
  access_token_revoked: "Access token revoked",
  sso_linked: "Single sign-on linked",
  sso_unlinked: "Single sign-on unlinked",
  password_check_failed: "Wrong password entered while signed in",
  recovery_codes_replaced: "Recovery codes replaced",
  webhook_key_created: "Webhook link made",
  webhook_key_removed: "Webhook link removed",
  notification_channel_added: "Notification channel added",
  notification_channel_changed: "Notification channel changed",
};

/** Events worth a second look: someone else tried, or did, something to the account. */
const NOTABLE = new Set([
  "sign_in_failed",
  "password_check_failed",
  "password_reset",
  "pin_cleared",
  "pin_locked",
  "totp_failed",
  "totp_disabled",
  "recovery_code_used",
  // A new way into the account.
  "sso_linked",
]);

const describeEvent = (event: AccountEvent): string => EVENT_LABELS[event.kind] ?? event.kind;

const SHOWN_AT_FIRST = 8;

const ACTIVITY_LOAD_MESSAGE = "Couldn't load recent activity.";

type ActivityPage = { events: AccountEvent[]; more: boolean };

async function loadActivity(before?: string): Promise<ActivityPage> {
  const result = await api.getActivity(before);
  // An answer without the list is a failure, not a load that never ends.
  if (!Array.isArray(result?.events)) throw new TypeError("Unexpected answer");
  return { events: result.events, more: result.more === true };
}

/**
 * Settings → Account → "Recent activity": sign-ins, failed attempts, TV
 * pairings and password and PIN changes from the last 90 days, 50 at a time.
 */
export function ActivitySettings({ epoch = 0 }: { epoch?: number }) {
  // A new `epoch` (something on the page changed the account) asks again.
  const load = useCallback(() => loadActivity(), [epoch]); // eslint-disable-line react-hooks/exhaustive-deps
  const activity = useResource(load, ACTIVITY_LOAD_MESSAGE);
  // Pages asked for with "Show older", under the first; dropped when that reloads.
  const [older, setOlder] = useState<{ first: ActivityPage; events: AccountEvent[]; more: boolean } | null>(null);
  const [loadingOlder, setLoadingOlder] = useState(false);
  const [olderError, setOlderError] = useState<string | null>(null);
  const first = activity.data;
  const current = useRef(first);
  useEffect(() => {
    current.current = first;
  }, [first]);
  const added = older && older.first === first ? older : null;
  const events = first && [...first.events, ...(added?.events ?? [])];
  const more = added ? added.more : (first?.more ?? false);
  const error = activity.error;
  const [showAll, setShowAll] = useState(false);

  const showOlder = async () => {
    const last = events?.at(-1);
    if (!first || !last || loadingOlder) return;
    setLoadingOlder(true);
    setOlderError(null);
    try {
      const page = await loadActivity(last.id);
      // Not under a first page that has been read again since.
      if (current.current === first) {
        setOlder({ first, events: [...(added?.events ?? []), ...page.events], more: page.more });
      }
    } catch {
      setOlderError("Couldn't load older activity.");
    } finally {
      setLoadingOlder(false);
    }
  };

  if (error) {
    // #1161: the shared retry card, as Stats and History already use — a
    // bare error leaves a dead section behind.
    return <SectionError message={error} onRetry={activity.reload} />;
  }
  if (!events) {
    return (
      <p className="flex items-center gap-2 text-sm text-ink-dim">
        <DotSpinner size={16} /> Loading…
      </p>
    );
  }
  if (events.length === 0) {
    return <p className="text-sm text-ink-mute">Nothing recorded yet.</p>;
  }

  const shown = showAll ? events : events.slice(0, SHOWN_AT_FIRST);
  return (
    <div className="space-y-2">
      <ul className="space-y-1.5" aria-label="Recent activity">
        {shown.map((event) => {
          const where = [
            event.userAgent ? describeUserAgent(event.userAgent) : null,
            event.ipAddress ? event.ipAddress : null,
          ]
            .filter(Boolean)
            .join(" · ");
          return (
            <li key={event.id} className="flex items-baseline justify-between gap-3 text-sm">
              <span className="min-w-0">
                <span className={NOTABLE.has(event.kind) ? "font-medium text-danger" : "text-ink"}>
                  {describeEvent(event)}
                </span>
                {event.detail && <span className="text-ink-dim"> · {event.detail}</span>}
                {where && <span className="block text-xs text-ink-mute">{where}</span>}
              </span>
              <time
                dateTime={event.createdAt}
                title={new Date(event.createdAt).toLocaleString()}
                className="flex-none text-xs text-ink-mute"
              >
                {timeAgo(event.createdAt)}
              </time>
            </li>
          );
        })}
      </ul>
      {events.length > SHOWN_AT_FIRST && (
        <button type="button" onClick={() => setShowAll((v) => !v)} className="text-sm font-medium text-accent-text">
          {showAll ? "Show less" : `Show ${more ? "the last" : "all"} ${events.length}`}
        </button>
      )}
      {showAll && more && (
        <button
          type="button"
          onClick={() => void showOlder()}
          disabled={loadingOlder}
          className="ml-4 text-sm font-medium text-accent-text"
        >
          {loadingOlder ? "Loading…" : "Show older"}
        </button>
      )}
      {olderError && <p role="alert" className="text-xs text-danger">{olderError}</p>}
      <p className="text-xs text-ink-mute">Kept for 90 days.</p>
    </div>
  );
}
