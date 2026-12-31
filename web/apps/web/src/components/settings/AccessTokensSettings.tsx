import { userMessage } from "../../utils/userMessage";
import { type FormEvent, useId, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { SectionError } from "../SectionError";
import { AlertCircle, Check, Copy, KeyRound, Trash2 } from "lucide-react";
import { api, ApiError, type AccessToken } from "../../api";
import { PasswordField } from "../PasswordField";
import { timeAgo } from "../../utils/timeAgo";
import { ConfirmReview } from "../ConfirmReview";
import { useResource } from "../../hooks/useResource";
import { useTransientFlag } from "../../hooks/useTransientFlag";
import { copyText } from "../../utils/copyText";

const formatDate = (iso: string) => new Date(iso).toLocaleDateString(undefined, { dateStyle: "medium" });

/** How long a new token lasts. `null` is no expiry. */
const LIFETIMES: { label: string; days: number | null }[] = [
  { label: "30 days", days: 30 },
  { label: "90 days", days: 90 },
  { label: "1 year", days: 365 },
  { label: "No expiry", days: null },
];
const DEFAULT_LIFETIME = "1";

async function loadTokens(): Promise<AccessToken[]> {
  const res = await api.getAccessTokens();
  // An answer without the list is a failure, not a load that never ends.
  if (!Array.isArray(res?.tokens)) throw new TypeError("Unexpected answer");
  return res.tokens;
}

function NewToken({ name, token }: { name: string; token: string }) {
  const [copied, setCopied] = useTransientFlag();
  const [copyError, setCopyError] = useTransientFlag(3000);

  const copy = () => {
    copyText(token).then(() => setCopied(true)).catch(() => setCopyError(true));
  };

  return (
    <div className="space-y-2 rounded-xl p-3 border border-line bg-page-1">
      <p>
        Copy the token for <strong className="text-ink">{name}</strong> now. It won't be shown again; make a
        new one if you lose it.
      </p>
      <div className="flex items-center gap-2">
        <input
          readOnly
          value={token}
          aria-label="New access token"
          onFocus={(e) => e.currentTarget.select()}
          className="w-full min-w-0 rounded-lg border px-2.5 py-1.5 font-mono text-xs field-control border-line-field text-ink bg-page-0"
        />
        <button type="button" onClick={copy} className="btn-secondary flex-none" aria-label="Copy access token">
          {copied ? <Check size={16} /> : <Copy size={16} />}
        </button>
      </div>
      {copyError && <p role="alert" className="text-xs text-danger">Couldn't copy. Select the token and copy it by hand.</p>}
      <p className="text-xs text-ink-mute">
        Send it as <code>Authorization: Bearer …</code>.
      </p>
    </div>
  );
}

/**
 * Settings → Access tokens: credentials for scripts and integrations (Home
 * Assistant, a cron job) that act as this account without its password. Each
 * is named, can be limited to reading, and is revoked on its own.
 */
export function AccessTokensSettings() {
  const loaded = useResource(loadTokens, "Couldn't load your access tokens.");
  // The list as this panel changed it (a token made or revoked); until then, what was read.
  const [edited, setEdited] = useState<AccessToken[] | null>(null);
  const tokens = edited ?? loaded.data ?? null;
  const setTokens = (change: (current: AccessToken[]) => AccessToken[]) =>
    setEdited((current) => change(current ?? loaded.data ?? []));
  const [created, setCreated] = useState<{ id: string; name: string; token: string } | null>(null);
  const [name, setName] = useState("");
  const [readOnly, setReadOnly] = useState(true);
  const [lifetime, setLifetime] = useState(DEFAULT_LIFETIME);
  const [password, setPassword] = useState("");
  const [passwordError, setPasswordError] = useState<string | undefined>();
  const [busy, setBusy] = useState(false);
  // An action's error, kept apart from a failed load (#1161): that has its
  // own Retry, while create/revoke failures keep the inline alert below.
  const [error, setError] = useState<string | null>(null);
  const nameId = useId();
  const lifetimeId = useId();
  const readOnlyId = useId();


  const create = async (event: FormEvent) => {
    event.preventDefault();
    const trimmed = name.trim();
    if (!trimmed || !password || busy) return;
    setBusy(true);
    setPasswordError(undefined);
    setError(null);
    try {
      const made = await api.createAccessToken({
        currentPassword: password,
        name: trimmed,
        readOnly,
        expiresInDays: LIFETIMES[Number(lifetime)]?.days ?? null,
      });
      setCreated({ id: made.accessToken.id, name: made.accessToken.name, token: made.token });
      setTokens((current) => [...current, made.accessToken]);
      setName("");
      setPassword("");
    } catch (err) {
      if (err instanceof ApiError && err.code === "password_incorrect") {
        setPasswordError("That password is incorrect.");
        return;
      }
      setError(userMessage(err, "Couldn't make an access token."));
    } finally {
      setBusy(false);
    }
  };

  // The token whose Revoke is being confirmed (#1168).
  const [confirmingId, setConfirmingId] = useState<string | null>(null);

  const revoke = async (token: AccessToken) => {
    setBusy(true);
    setError(null);
    try {
      await api.revokeAccessToken(token.id);
      setTokens((current) => current.filter((entry) => entry.id !== token.id));
      // By id: two tokens can share a name, and revoking the older one must not
      // hide the newer one's secret, which is shown only this once.
      setCreated((current) => (current?.id === token.id ? null : current));
      setConfirmingId(null);
    } catch (err) {
      setError(userMessage(err, "Couldn't revoke the access token."));
    } finally {
      setBusy(false);
    }
  };

  if (!tokens) {
    // A failed load gets the shared retry card rather than an empty list and
    // a dead section (#1161).
    // A failed load can be tried again (#1161), going back to Loading first.
    if (loaded.error) {
      return <SectionError message={loaded.error} onRetry={loaded.reload} />;
    }
    return (
      <div className="flex items-center gap-2 text-sm text-ink-mute">
        <DotSpinner size={16} /> Loading…
      </div>
    );
  }

  return (
    <div className="space-y-4 text-sm text-ink-dim">
      <p className="leading-relaxed">
        An access token lets a script or an integration such as Home Assistant use the API as you, without your
        password. It reaches your profiles only, can't change your account or sign-ins, and stops working the moment
        you revoke it.
      </p>

      {created && <NewToken name={created.name} token={created.token} />}

      {tokens.length > 0 && (
        <ul className="divide-y rounded-xl border border-line">
          {tokens.map((token) => (
            <li key={token.id} className="flex flex-wrap items-center gap-3 px-3 py-2.5 border-line">
              <div className="min-w-0 flex-1">
                <p className="truncate font-medium text-ink">{token.name}</p>
                <p className="text-xs text-ink-mute">
                  {token.readOnly ? "Read-only" : "Read and write"}
                  {" · "}
                  {token.lastUsedAt ? `Last used ${timeAgo(token.lastUsedAt)}` : "Never used"}
                  {" · "}
                  {token.expiresAt ? `Expires ${formatDate(token.expiresAt)}` : "No expiry"}
                </p>
              </div>
              {confirmingId === token.id ? (
                <ConfirmReview
                  label={`Revoke ${token.name}?`}
                  message={
                    <>
                      Revoke <strong>{token.name}</strong>? Whatever uses it — a script, Home Assistant — gets refused
                      from now on, and needs a new token to work again.
                    </>
                  }
                  confirmLabel="Revoke"
                  onConfirm={() => void revoke(token)}
                  onCancel={() => setConfirmingId(null)}
                  busy={busy}
                  className="basis-full space-y-3 border-t pt-3"
                />
              ) : (
                <button
                  type="button"
                  onClick={() => setConfirmingId(token.id)}
                  disabled={busy}
                  className="btn-secondary flex-none"
                  aria-label={`Revoke ${token.name}`}
                >
                  <Trash2 size={16} /> Revoke
                </button>
              )}
            </li>
          ))}
        </ul>
      )}

      {error && (
        <p role="alert" className="flex items-center gap-2 text-danger"><AlertCircle size={16} /> {error}</p>
      )}

      <form onSubmit={(event) => void create(event)} className="space-y-3">
        <div className="flex flex-wrap items-end gap-3">
          <div className="min-w-[12rem] flex-1 space-y-1">
            <label htmlFor={nameId} className="text-xs font-medium">Name</label>
            <input
              id={nameId}
              value={name}
              onChange={(e) => setName(e.target.value)}
              maxLength={60}
              placeholder="Home Assistant"
              autoComplete="off"
              className="w-full rounded-lg border px-2.5 py-1.5 field-control border-line-field text-ink bg-page-0"
            />
          </div>
          <div className="space-y-1">
            <label htmlFor={lifetimeId} className="text-xs font-medium">Expires after</label>
            <select
              id={lifetimeId}
              value={lifetime}
              onChange={(e) => setLifetime(e.target.value)}
              className="block rounded-lg border px-2.5 py-1.5 field-control border-line-field text-ink bg-page-0"
            >
              {LIFETIMES.map((option, index) => (
                <option key={option.label} value={index}>{option.label}</option>
              ))}
            </select>
          </div>
        </div>
        <label htmlFor={readOnlyId} className="flex items-center gap-2">
          <input id={readOnlyId} type="checkbox" checked={readOnly} onChange={(e) => setReadOnly(e.target.checked)} />
          Read-only: it can look but not change anything
        </label>
        <div className="max-w-sm">
          <PasswordField
            label="Your password"
            value={password}
            onChange={setPassword}
            autoComplete="current-password"
            error={passwordError}
            hint="Asked because the token keeps working after this browser is signed out."
          />
        </div>
        <button type="submit" disabled={busy || !name.trim() || !password} className="btn-secondary">
          {busy ? <DotSpinner size={16} /> : <KeyRound size={16} />} Make a token
        </button>
      </form>
    </div>
  );
}
