import { userMessage } from "../../utils/userMessage";
import { useRef, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, Check, Copy, KeyRound, RefreshCw, Trash2 } from "lucide-react";
import { api, runtimeConfig } from "../../api";
import { timeAgo } from "../../utils/timeAgo";
import { useTransientFlag } from "../../hooks/useTransientFlag";
import { useSettingsHealth } from "../../hooks/useSettingsHealth";
import { copyText } from "../../utils/copyText";
import { loadErrorMessage } from "../../utils/loadError";
import { LoadErrorBanner } from "../LoadErrorBanner";
import { ConfirmReview } from "../ConfirmReview";
import { PasswordField } from "../PasswordField";
import { useResource } from "../../hooks/useResource";

type WebhookStatus = { configured: boolean; createdAt: string | null; lastUsedAt?: string | null };

const webhookLoadMessage = (err: unknown) => loadErrorMessage(err, "your webhook link");

const SERVERS = [
  { id: "plex", label: "Plex" },
  { id: "jellyfin", label: "Jellyfin" },
  { id: "emby", label: "Emby" },
] as const;

const formatDate = (iso: string) => new Date(iso).toLocaleDateString(undefined, { dateStyle: "medium" });

/**
 * The API's address as a media server has to be given it: absolute, even when
 * the website reaches the API by a path on its own origin (`/api`).
 */
export const webhookUrl = (server: string, key: string): string => {
  const base = new URL(runtimeConfig.getApiBase().replace(/\/+$/, "") + "/", window.location.origin);
  const url = new URL(`webhooks/${server}`, base);
  url.searchParams.set("token", key);
  return url.toString();
};

function WebhookUrl({ label, url }: { label: string; url: string }) {
  const [copied, setCopied] = useTransientFlag();
  const [copyError, setCopyError] = useTransientFlag(3000);

  const copy = () => {
    copyText(url).then(() => setCopied(true)).catch(() => setCopyError(true));
  };

  return (
    <div className="space-y-1">
      <p className="text-xs font-medium text-ink-dim">{label}</p>
      <div className="flex items-center gap-2">
        <input
          readOnly
          value={url}
          aria-label={`${label} webhook URL`}
          onFocus={(e) => e.currentTarget.select()}
          className="w-full min-w-0 rounded-lg border px-2.5 py-1.5 font-mono text-xs field-control border-line-field text-ink bg-page-0"
        />
        <button type="button" onClick={copy} className="btn-secondary flex-none" aria-label={`Copy ${label} webhook URL`}>
          {copied ? <Check size={16} /> : <Copy size={16} />}
        </button>
      </div>
      {copyError && <p role="alert" className="text-xs text-danger">Couldn't copy. Select the URL and copy it by hand.</p>}
    </div>
  );
}

/**
 * This account's link for Plex, Jellyfin and Emby to report plays to. The key
 * in it puts plays in this account's profiles only, and is shown once, when it
 * is made: making another replaces it.
 */
export function WebhookSettings() {
  const loaded = useResource(api.getWebhookKey, webhookLoadMessage);
  // What a check, a new link or a removal left, over what the load said.
  const [changed, setChanged] = useState<WebhookStatus | null>(null);
  // The webhook shares the Media servers section's pill and sidebar dot with
  // the sign-ins: a link made or removed here is told to the shared report.
  const { refresh: refreshHealth } = useSettingsHealth();
  const status = changed ?? loaded.data;
  const setStatus = setChanged;
  const [newKey, setNewKey] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // Kept apart from `error`: until the load succeeds we don't know whether a
  // link exists, and "Make a webhook link" would silently replace a live one,
  // so Plex/Jellyfin/Emby would stop reporting plays.
  const loadError = loaded.error;

  // Replacing or removing a link that exists is confirmed first (#1168): the
  // old link stops working at once, and the media server pointed at it with it.
  // Making one, the first included, takes the password: the link goes on
  // working after this browser is signed out.
  const [confirming, setConfirming] = useState<"create" | "replace" | "remove" | null>(null);
  const [password, setPassword] = useState("");
  const [confirmError, setConfirmError] = useState<string | null>(null);

  const closeConfirm = () => {
    setConfirming(null);
    setPassword("");
    setConfirmError(null);
  };

  // "Check now" (#1323): after pointing a media server at the link and playing
  // something, re-read the last delivery without reloading the page. Only
  // `GET /auth/webhook-key` again; nothing is sent to the webhook itself.
  const [checking, setChecking] = useState(false);
  // Set when a check found nothing new, so the click still visibly did something.
  const [unchanged, setUnchanged] = useState(false);

  // Bumped when a link is made or removed, so a check still in flight from
  // before can't write back the old link's status over the new answer.
  const generation = useRef(0);

  const check = async () => {
    const started = generation.current;
    setChecking(true);
    setError(null);
    setUnchanged(false);
    try {
      const loaded = await api.getWebhookKey();
      if (generation.current !== started) return;
      setUnchanged(loaded.lastUsedAt === status?.lastUsedAt);
      setStatus(loaded);
    } catch {
      if (generation.current === started) setError("Couldn't check for deliveries.");
    } finally {
      setChecking(false);
    }
  };

  const create = async () => {
    if (!password || busy) return;
    generation.current += 1;
    setBusy(true);
    setError(null);
    setConfirmError(null);
    setUnchanged(false);
    try {
      const made = await api.createWebhookKey(password);
      closeConfirm();
      setNewKey(made.key);
      setStatus({ configured: true, createdAt: made.createdAt, lastUsedAt: null });
      refreshHealth();
    } catch (err) {
      setConfirmError(userMessage(err, "Couldn't make a webhook link."));
    } finally {
      setBusy(false);
    }
  };

  const remove = async () => {
    generation.current += 1;
    closeConfirm();
    setBusy(true);
    setError(null);
    try {
      await api.removeWebhookKey();
      setNewKey(null);
      setStatus({ configured: false, createdAt: null });
      refreshHealth();
    } catch (err) {
      setError(userMessage(err, "Couldn't remove the webhook link."));
    } finally {
      setBusy(false);
    }
  };

  if (!status && loadError) {
    return <LoadErrorBanner message={loadError} onRetry={loaded.reload} className="" />;
  }

  if (!status) {
    return (
      <div className="flex items-center gap-2 text-sm text-ink-mute">
        <DotSpinner size={16} /> Loading…
      </div>
    );
  }

  return (
    <div className="space-y-4 text-sm text-ink-dim">
      <p className="leading-relaxed">
        Point your media server's webhook at this link and Fetch marks what you finish as watched. Plays go to the
        profile named like the media-server user, or else your first profile, and only ever to your own profiles.
      </p>

      {newKey ? (
        <div className="space-y-3 rounded-xl p-3 border border-line bg-page-1">
          <p>Copy the one for your server now. The link won't be shown again; make a new one if you lose it.</p>
          {SERVERS.map((server) => (
            <WebhookUrl key={server.id} label={server.label} url={webhookUrl(server.id, newKey)} />
          ))}
          <p className="text-xs text-ink-mute">
            The key is part of this address, so anything that logs URLs (a reverse proxy, for example) records it.
            Regenerate the key if it leaks.
          </p>
        </div>
      ) : status.configured ? (
        <p role="status" className="flex items-center gap-2">
          <Check size={16} className="text-success" /> You have a webhook link
          {status.createdAt ? `, made ${formatDate(status.createdAt)}` : ""}.
          {/* Whether anything has used it — the difference between a link
              that exists and one that works. */}
          {" "}
          {status.lastUsedAt ? `Last delivery ${timeAgo(status.lastUsedAt)}.` : "Nothing has arrived through it yet."}
          {unchanged && " Checked just now."}
        </p>
      ) : null}

      {error && (
        <p role="alert" className="flex items-center gap-2 text-danger"><AlertCircle size={16} /> {error}</p>
      )}

      {confirming ? (
        <ConfirmReview
          label={
            confirming === "create"
              ? "Make a webhook link?"
              : confirming === "replace"
                ? "Make a new webhook link?"
                : "Remove the webhook link?"
          }
          message={
            confirming === "create"
              ? "Anyone with the link can add plays to your profiles, so it takes your password."
              : confirming === "replace"
              ? "Make a new link? The one you have stops working at once: until your media server has the new one, nothing you watch there reaches Fetch."
              : "Remove the webhook link? It stops working at once, and nothing you watch on a media server pointed at it reaches Fetch any more."
          }
          confirmLabel={confirming === "create" ? "Make link" : confirming === "replace" ? "Make a new link" : "Remove link"}
          icon={confirming === "create" ? <KeyRound size={14} /> : confirming === "replace" ? <RefreshCw size={14} /> : undefined}
          tone={confirming === "create" ? "primary" : "danger"}
          onConfirm={() => void (confirming === "remove" ? remove() : create())}
          onCancel={closeConfirm}
          busy={busy}
          disabled={confirming !== "remove" && !password}
          error={confirmError}
        >
          {confirming !== "remove" && (
            <PasswordField
              label="Current password"
              value={password}
              onChange={setPassword}
              autoComplete="current-password"
            />
          )}
        </ConfirmReview>
      ) : (
        <div className="flex flex-wrap gap-2">
          <button
            type="button"
            onClick={() => setConfirming(status.configured ? "replace" : "create")}
            disabled={busy}
            className="btn-secondary"
          >
            {busy ? <DotSpinner size={16} /> : <KeyRound size={16} />}
            {status.configured ? " Make a new link" : " Make a webhook link"}
          </button>
          {status.configured && !newKey && (
            <button type="button" onClick={() => void check()} disabled={busy || checking} className="btn-secondary">
              {checking ? <DotSpinner size={16} /> : <RefreshCw size={16} />} Check now
            </button>
          )}
          {status.configured && (
            <button type="button" onClick={() => setConfirming("remove")} disabled={busy} className="btn-secondary">
              <Trash2 size={16} /> Remove link
            </button>
          )}
        </div>
      )}
      {status.configured && !newKey && (
        <p className="text-xs text-ink-mute">
          Making a new link stops the old one working, so update your media server with it.
        </p>
      )}
    </div>
  );
}
