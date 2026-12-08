import { userMessage } from "../../utils/userMessage";
import { useEffect, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { api } from "../../api";
import { AlertCircle, Unplug, Bell, BellOff, ArrowRightLeft, Send, Check } from "lucide-react";
import {
  getNotificationPermission,
  getPushAvailability,
  getExistingPushSubscription,
  subscribeToPush,
  unsubscribeFromPush,
} from "../../utils/push";
import { StatusBadge } from "./StatusBadge";

export function PushSettings() {
  const availability = getPushAvailability();
  const supported = availability === "available";
  const [loading, setLoading] = useState(supported);
  const [subscribed, setSubscribed] = useState(false);
  // This browser's alerts go to another profile: a push subscription is the
  // browser's, one per browser, and the server files it under one profile.
  // `name` is null for a profile this account can't see.
  const [elsewhere, setElsewhere] = useState<{ name: string | null } | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // The "Send a test notification" button's own state, apart from `busy`: a
  // test in flight shouldn't grey out turning push off, and its result is
  // worded for the test, not for the subscription.
  const [test, setTest] = useState<"idle" | "sending" | "sent" | "error">("idle");
  const [testError, setTestError] = useState<string | null>(null);
  // Read up front rather than discovered by pressing the button. A permission
  // that is already "denied" makes `requestPermission()` a no-op, so without
  // this the only feedback for a blocked site is an error message printed after
  // a click that visibly did nothing.
  const [permission, setPermission] = useState(getNotificationPermission);

  // Asks, and changes nothing. This used to re-register the browser's
  // subscription on every visit, and the server files a subscription under
  // whichever profile registered it last — so opening this page as another
  // profile silently moved this browser's alerts to it (#1152). Moving them is
  // now a button that says so.
  useEffect(() => {
    if (!supported) return;
    let cancelled = false;
    void (async () => {
      try {
        const existing = await getExistingPushSubscription();
        if (!existing) return;
        try {
          const status = await api.pushStatus(existing.endpoint);
          if (cancelled) return;
          // Not on the server at all (a failed send cleaned it up, say): off,
          // and Enable puts it back — under this profile, which is then the
          // one asking.
          setSubscribed(status.thisProfile);
          setElsewhere(status.registered && !status.thisProfile ? { name: status.profileName } : null);
        } catch {
          // Can't tell whose they are: say what the browser knows.
          if (!cancelled) setSubscribed(true);
        }
      } finally {
        if (!cancelled) setLoading(false);
      }
    })();
    return () => { cancelled = true; };
  }, [supported]);

  const enable = async () => {
    setBusy(true);
    setError(null);
    try {
      await subscribeToPush();
      setSubscribed(true);
      setElsewhere(null);
    } catch (err) {
      setError(userMessage(err, "Failed to enable notifications"));
    } finally {
      // The prompt this may have just shown is how permission goes from
      // "default" to "granted" or "denied" — re-read it either way, so a Block
      // turns the button into the explanation below instead of leaving it
      // inviting another press that can no longer show anything.
      setPermission(getNotificationPermission());
      setBusy(false);
    }
  };

  // Moves this browser's alerts here from the profile they go to now. Not
  // `subscribeToPush`: that unsubscribes the browser if the server says no,
  // which here would end the other profile's alerts too.
  const moveHere = async () => {
    setBusy(true);
    setError(null);
    try {
      const existing = await getExistingPushSubscription();
      const json = existing?.toJSON();
      if (!json?.endpoint || !json.keys?.p256dh || !json.keys?.auth) {
        throw new Error("This browser no longer has a push subscription. Reload the page and turn notifications on.");
      }
      await api.pushSubscribe({ endpoint: json.endpoint, keys: { p256dh: json.keys.p256dh, auth: json.keys.auth } });
      setSubscribed(true);
      setElsewhere(null);
    } catch (err) {
      setError(userMessage(err, "Couldn't move this browser's alerts"));
    } finally {
      setBusy(false);
    }
  };

  const disable = async () => {
    setBusy(true);
    setError(null);
    try {
      await unsubscribeFromPush();
      setSubscribed(false);
      setTest("idle");
    } catch (err) {
      setError(userMessage(err, "Failed to disable notifications"));
    } finally {
      setBusy(false);
    }
  };

  const sendTest = async () => {
    setTest("sending");
    setTestError(null);
    setError(null);
    try {
      const existing = await getExistingPushSubscription();
      if (!existing) {
        setSubscribed(false);
        throw new Error("This browser no longer has a push subscription. Turn notifications on again.");
      }
      const result = await api.pushTest(existing.endpoint);
      if (result.expired) {
        // The push service has forgotten this browser and the server has
        // dropped its row; the browser's copy is dead too, so let it go and
        // Enable makes a fresh one.
        await existing.unsubscribe().catch(() => {});
        setSubscribed(false);
        setTest("idle");
        setError("This browser's push subscription had expired and has been removed. Turn notifications on again.");
        return;
      }
      setTest("sent");
    } catch (err) {
      setTest("error");
      setTestError(userMessage(err, "Couldn't send a test notification"));
    }
  };

  const elsewhereName = elsewhere ? (elsewhere.name ?? "a profile of another account") : null;

  // The APIs go missing for three very different reasons, and blaming the
  // browser for all of them sends people to try another one — which fixes
  // exactly one of the three.
  if (availability === "insecure-context") {
    // On a plain `http://192.168.x.x` install — the address the README's LAN
    // quickstart hands out — `navigator.serviceWorker` is absent no matter how
    // modern the browser is, because the origin isn't secure.
    return (
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        Push needs Fetch on an <strong>https://</strong> address (or localhost) — browsers
        switch off service workers and notifications on a plain http one, so this has nothing to
        do with your browser. Put Fetch behind a reverse proxy with a certificate to enable
        it, or add a notification channel below — ntfy, Gotify, Discord or a webhook all deliver
        the same alerts over plain http.
      </p>
    );
  }

  if (availability === "ios-needs-home-screen") {
    // Safari has had Web Push since iOS 16.4, but only for apps added to the
    // Home Screen: in a tab the APIs simply aren't there. That is a two-tap fix
    // and nothing about the browser, so it must not read as one.
    return (
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        On iPhone and iPad, notifications need Fetch on your Home Screen — Safari doesn&apos;t
        offer them to a tab. Tap <strong>Share</strong>, then <strong>Add to Home Screen</strong>,
        open Fetch from there and come back to this page to turn them on. (Needs iOS 16.4 or
        later; on anything older, use a notification channel below instead.)
      </p>
    );
  }

  if (!supported) {
    return <p className="text-sm" style={{ color: "var(--text-dim)" }}>Push notifications aren&apos;t supported in this browser.</p>;
  }

  if (loading) {
    return <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}><DotSpinner size={16} /> Checking notification status…</div>;
  }

  // Blocked at the browser level. Enabling cannot work and pressing the button
  // cannot even ask — but a subscription made before the block was applied still
  // exists, and turning *that* off is a request to the server this app can still
  // make, so the button only goes away when there is nothing left for it to do.
  const blocked = permission === "denied" && !subscribed;

  return (
    <div className="space-y-4">
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        Get a push notification when the next episode of a series you're tracking airs.
      </p>

      <div className="flex items-center gap-3">
        <StatusBadge
          ok={subscribed}
          label={subscribed ? "Enabled" : elsewhere ? "Another profile" : blocked ? "Blocked" : "Disabled"}
        />
      </div>

      <p className="text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>
        {elsewhereName
          ? `This browser's alerts go to ${elsewhereName}. A browser gets one profile's alerts at a time.`
          : "These alerts belong to this browser: it gets one profile's at a time, and turning them on here sends them to this one."}
      </p>

      {blocked ? (
        <p className="flex items-start gap-2 text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
          <BellOff size={16} className="mt-0.5 flex-none" aria-hidden="true" />
          <span>
            Your browser is blocking notifications for this site, so Fetch can&apos;t ask for
            them — the permission prompt never appears once it&apos;s been denied. Allow
            notifications in the site settings behind the padlock or ⓘ in the address bar (on
            Android Chrome: the ⋮ menu, then Settings &rsaquo; Site settings), then reload this
            page.
          </span>
        </p>
      ) : elsewhere ? (
        <button type="button" onClick={() => void moveHere()} disabled={busy} className="btn-secondary">
          {busy ? (
            <><DotSpinner size={16} /> Moving…</>
          ) : (
            <><ArrowRightLeft size={16} /> Send them to this profile instead</>
          )}
        </button>
      ) : (
        <button
          type="button"
          onClick={subscribed ? disable : enable}
          disabled={busy}
          // Utilities outrank the .btn-secondary hover, so the destructive hover
          // lands without needing !important.
          className={subscribed ? "btn-secondary hover:bg-danger/15 hover:text-danger" : "btn-primary"}
        >
          {busy ? (
            <><DotSpinner size={16} /> {subscribed ? "Disabling…" : "Enabling…"}</>
          ) : subscribed ? (
            <><Unplug size={16} /> Disable Notifications</>
          ) : (
            <><Bell size={16} /> Enable Notifications</>
          )}
        </button>
      )}

      {subscribed && !elsewhere && (
        <div className="space-y-2">
          <button type="button" onClick={() => void sendTest()} disabled={busy || test === "sending"} className="btn-secondary">
            {test === "sending" ? (
              <><DotSpinner size={16} /> Sending…</>
            ) : (
              <><Send size={16} /> Send a test notification</>
            )}
          </button>
          {test === "sent" && (
            <p role="status" className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
              <Check size={16} aria-hidden="true" /> Sent. It should appear on this device in a moment.
            </p>
          )}
          {test === "error" && testError && (
            <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {testError}</p>
          )}
        </div>
      )}

      {error && <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>}
    </div>
  );
}
