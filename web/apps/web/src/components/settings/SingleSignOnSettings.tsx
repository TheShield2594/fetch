import { type FormEvent, useEffect, useState } from "react";
import { AlertCircle, CheckCircle2, Link2, Unlink } from "lucide-react";
import { ssoApi as api, ssoErrorMessage, type SsoStatus, takeSsoOutcome } from "../../api/sso";
import { timeAgo } from "../../utils/timeAgo";
import { PasswordField } from "../PasswordField";
import { DotSpinner } from "../DotSpinner";
import { userMessage } from "../../utils/userMessage";

const README_SSO_URL = "https://github.com/TheShield2594/fetch/blob/main/web/README.md#single-sign-on";

/**
 * Settings → Single sign-on: links this account to an account at the server's
 * OpenID Connect provider (Authelia, Authentik, Pocket-ID…), so the sign-in
 * screen's "Sign in with …" opens it. Linking takes the password, since it
 * adds a way in; unlinking doesn't.
 */
export function SingleSignOnSettings() {
  const [status, setStatus] = useState<SsoStatus | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);
  // Back from the provider after linking: said once, then out of the address.
  const [outcome] = useState(() => takeSsoOutcome(["linked", "error"]));
  const [linking, setLinking] = useState(false);
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    api.getSso().then(
      (next) => {
        if (!cancelled) setStatus(next);
      },
      (err: unknown) => {
        if (!cancelled) setLoadError(userMessage(err, "Couldn't load single sign-on."));
      }
    );
    return () => {
      cancelled = true;
    };
  }, [attempt]);

  const link = async (event: FormEvent) => {
    event.preventDefault();
    if (!password || busy) return;
    setBusy(true);
    setError(null);
    try {
      const { url } = await api.startSsoLink(password);
      window.location.assign(url);
    } catch (err) {
      setError(userMessage(err, "Couldn't start linking."));
      setBusy(false);
    }
  };

  const unlink = async () => {
    setBusy(true);
    setError(null);
    try {
      await api.unlinkSso();
      setStatus((current) => (current ? { ...current, linked: null } : current));
    } catch (err) {
      setError(userMessage(err, "Couldn't unlink."));
    } finally {
      setBusy(false);
    }
  };

  if (loadError) {
    return (
      <div className="space-y-3 text-sm">
        <p role="alert" className="flex items-center gap-2 text-danger"><AlertCircle size={16} /> {loadError}</p>
        <button type="button" onClick={() => {
            setLoadError(null);
            setAttempt((n) => n + 1);
          }} className="btn-secondary">Retry</button>
      </div>
    );
  }

  if (!status) {
    return (
      <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-mute)" }}>
        <DotSpinner size={16} /> Loading…
      </div>
    );
  }

  if (!status.enabled) {
    return (
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        Single sign-on isn't set up on this server. The admin can connect an OpenID Connect provider such as Authelia,
        Authentik or Pocket-ID; see{" "}
        <a href={README_SSO_URL} target="_blank" rel="noreferrer" className="font-medium text-accent-text underline">
          Single sign-on
        </a>{" "}
        in the README.
      </p>
    );
  }

  const provider = status.providerName ?? "single sign-on";

  return (
    <div className="space-y-4 text-sm" style={{ color: "var(--text-dim)" }}>
      <p className="leading-relaxed">
        Link your {provider} account to sign in to Fetch with it. Your password keeps working too, and two-factor
        sign-in, if it's on, is still asked for.
      </p>

      {outcome?.kind === "linked" && (
        <p role="status" className="flex items-center gap-2" style={{ color: "var(--text)" }}>
          <CheckCircle2 size={16} className="text-accent-text" /> Linked. You can now sign in with {provider}.
        </p>
      )}
      {outcome?.kind === "error" && (
        <p role="alert" className="flex items-center gap-2 text-danger">
          <AlertCircle size={16} /> {ssoErrorMessage(outcome.code, status.providerName)}
        </p>
      )}

      {status.linked ? (
        <div
          className="flex items-center gap-3 rounded-xl px-3 py-2.5"
          style={{ border: "1px solid var(--border)" }}
        >
          <div className="min-w-0 flex-1">
            <p className="truncate font-medium" style={{ color: "var(--text)" }}>
              {status.linked.label ?? `Your ${provider} account`}
            </p>
            <p className="text-xs" style={{ color: "var(--text-mute)" }}>
              Linked {timeAgo(status.linked.createdAt)}
              {" · "}
              {status.linked.lastUsedAt ? `Last used ${timeAgo(status.linked.lastUsedAt)}` : "Not used to sign in yet"}
            </p>
          </div>
          <button type="button" onClick={() => void unlink()} disabled={busy} className="btn-secondary flex-none">
            <Unlink size={16} /> Unlink
          </button>
        </div>
      ) : linking ? (
        <form onSubmit={(event) => void link(event)} className="space-y-3">
          <PasswordField
            label="Current password"
            value={password}
            onChange={setPassword}
            autoComplete="current-password"
          />
          <div className="flex flex-wrap gap-2">
            <button type="submit" disabled={busy || !password} className="btn-primary">
              {busy ? <DotSpinner size={16} /> : <Link2 size={16} />} Continue to {provider}
            </button>
            <button
              type="button"
              onClick={() => {
                setLinking(false);
                setPassword("");
                setError(null);
              }}
              disabled={busy}
              className="btn-secondary"
            >
              Cancel
            </button>
          </div>
        </form>
      ) : (
        <button type="button" onClick={() => setLinking(true)} className="btn-secondary">
          <Link2 size={16} /> Link {provider}
        </button>
      )}

      {error && (
        <p role="alert" className="flex items-center gap-2 text-danger"><AlertCircle size={16} /> {error}</p>
      )}
    </div>
  );
}
