import { userMessage } from "../../utils/userMessage";
import { useEffect, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { SectionError } from "../SectionError";
import { type AccountEvent, api } from "../../api";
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
};

/** Events worth a second look: someone else tried, or did, something to the account. */
const NOTABLE = new Set([
  "sign_in_failed",
  "password_reset",
  "pin_cleared",
  "totp_failed",
  "totp_disabled",
  "recovery_code_used",
  // A new way into the account.
  "sso_linked",
]);

const describeEvent = (event: AccountEvent): string => EVENT_LABELS[event.kind] ?? event.kind;

const SHOWN_AT_FIRST = 8;

/**
 * Settings → Account → "Recent activity": the last 50 sign-ins, failed
 * attempts, TV pairings and password and PIN changes, from the last 90 days.
 */
export function ActivitySettings({ epoch = 0 }: { epoch?: number }) {
  const [events, setEvents] = useState<AccountEvent[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [showAll, setShowAll] = useState(false);
  // A failed load can be tried again (#1161): each attempt re-runs the effect.
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let cancelled = false;
    api.getActivity().then(
      (result) => {
        if (cancelled) return;
        // An answer without the list is a failure, not a load that never ends.
        if (!Array.isArray(result?.events)) {
          setError("Couldn't load recent activity.");
          setEvents([]);
          return;
        }
        setEvents(result.events);
        setError(null);
      },
      (err: unknown) => {
        if (!cancelled) setError(userMessage(err, "Could not load recent activity."));
      }
    );
    return () => {
      cancelled = true;
    };
  }, [epoch, attempt]);

  // Back to the loading state, then a fresh attempt (#1161).
  const retry = () => {
    setEvents(null);
    setError(null);
    setAttempt((n) => n + 1);
  };

  if (error) {
    // #1161: the shared retry card, as Stats and History already use — a
    // bare error leaves a dead section behind.
    return <SectionError message={error} onRetry={retry} />;
  }
  if (!events) {
    return (
      <p className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
        <DotSpinner size={16} /> Loading…
      </p>
    );
  }
  if (events.length === 0) {
    return <p className="text-sm" style={{ color: "var(--text-mute)" }}>Nothing recorded yet.</p>;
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
                <span className={NOTABLE.has(event.kind) ? "font-medium text-danger" : ""} style={NOTABLE.has(event.kind) ? undefined : { color: "var(--text)" }}>
                  {describeEvent(event)}
                </span>
                {event.detail && <span style={{ color: "var(--text-dim)" }}> · {event.detail}</span>}
                {where && <span className="block text-xs" style={{ color: "var(--text-mute)" }}>{where}</span>}
              </span>
              <time
                dateTime={event.createdAt}
                title={new Date(event.createdAt).toLocaleString()}
                className="flex-none text-xs"
                style={{ color: "var(--text-mute)" }}
              >
                {timeAgo(event.createdAt)}
              </time>
            </li>
          );
        })}
      </ul>
      {events.length > SHOWN_AT_FIRST && (
        <button type="button" onClick={() => setShowAll((v) => !v)} className="text-sm font-medium text-accent-text">
          {showAll ? "Show less" : `Show all ${events.length}`}
        </button>
      )}
      <p className="text-xs" style={{ color: "var(--text-mute)" }}>Kept for 90 days.</p>
    </div>
  );
}
