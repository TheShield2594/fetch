import { type FormEvent, useState } from "react";
import { AlertCircle, CheckCircle2, Link2, Unlink } from "lucide-react";
import { ssoApi as api, ssoErrorMessage, type SsoStatus, takeSsoOutcome } from "../../api/sso";
import { timeAgo } from "../../utils/timeAgo";
import { PasswordField } from "../PasswordField";
import { ConfirmReview } from "../ConfirmReview";
import { DotSpinner } from "../DotSpinner";
import { userMessage } from "../../utils/userMessage";
import { useResource } from "../../hooks/useResource";

const SSO_LOAD_MESSAGE = "Couldn't load single sign-on.";

const README_SSO_URL = "https://github.com/TheShield2594/fetch/blob/main/web/README.md#single-sign-on";

/**
 * Settings → Single sign-on: links this account to an account at the server's
 * OpenID Connect provider (Authelia, Authentik, Pocket-ID…), so the sign-in
 * screen's "Sign in with …" opens it. Linking and unlinking both take the
 * password; unlinking also signs out the browsers it signed in.
 */
export function SingleSignOnSettings() {
  const loaded = useResource(api.getSso, SSO_LOAD_MESSAGE);
  // An unlink made here, over what the load said.
  const [changed, setChanged] = useState<SsoStatus | null>(null);
  const status = changed ?? loaded.data;
  const loadError = loaded.error;
  // Back from the provider after linking: said once, then out of the address.
  const [outcome] = useState(() => takeSsoOutcome(["linked", "error"]));
  // The password form that is open, if either is.
  const [asking, setAsking] = useState<"link" | "unlink" | null>(null);
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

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

  const close = () => {
    setAsking(null);
    setPassword("");
    setError(null);
  };

  const unlink = async () => {
    if (!password || busy) return;
    setBusy(true);
    setError(null);
    try {
      await api.unlinkSso(password);
      close();
      if (status) setChanged({ ...status, linked: null });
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
        <button type="button" onClick={loaded.reload} className="btn-secondary">Retry</button>
      </div>
    );
  }

  if (!status) {
    return (
      <div className="flex items-center gap-2 text-sm text-ink-mute">
        <DotSpinner size={16} /> Loading…
      </div>
    );
  }

  if (!status.enabled) {
    return (
      <p className="text-sm leading-relaxed text-ink-dim">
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
    <div className="space-y-4 text-sm text-ink-dim">
      <p className="leading-relaxed">
        Link your {provider} account to sign in to Fetch with it. Your password keeps working too, and two-factor
        sign-in, if it's on, is still asked for.
      </p>

      {outcome?.kind === "linked" && (
        <p role="status" className="flex items-center gap-2 text-ink">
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
          className="flex items-center gap-3 rounded-xl px-3 py-2.5 border border-line"
        >
          <div className="min-w-0 flex-1">
            <p className="truncate font-medium text-ink">
              {status.linked.label ?? `Your ${provider} account`}
            </p>
            <p className="text-xs text-ink-mute">
              Linked {timeAgo(status.linked.createdAt)}
              {" · "}
              {status.linked.lastUsedAt ? `Last used ${timeAgo(status.linked.lastUsedAt)}` : "Not used to sign in yet"}
            </p>
          </div>
          {asking !== "unlink" && (
            <button type="button" onClick={() => setAsking("unlink")} className="btn-secondary flex-none">
              <Unlink size={16} /> Unlink
            </button>
          )}
        </div>
      ) : asking === "link" ? (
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
              onClick={close}
              disabled={busy}
              className="btn-secondary"
            >
              Cancel
            </button>
          </div>
        </form>
      ) : (
        <button type="button" onClick={() => setAsking("link")} className="btn-secondary">
          <Link2 size={16} /> Link {provider}
        </button>
      )}

      {status.linked && asking === "unlink" && (
        <ConfirmReview
          label={`Unlink ${provider}?`}
          message={`You won't be able to sign in with ${provider} any more, and other browsers signed in with it are signed out.`}
          confirmLabel="Unlink"
          icon={<Unlink size={14} />}
          onConfirm={() => void unlink()}
          onCancel={close}
          busy={busy}
          disabled={!password}
          error={error}
        >
          <PasswordField
            label="Current password"
            value={password}
            onChange={setPassword}
            autoComplete="current-password"
          />
        </ConfirmReview>
      )}

      {error && asking !== "unlink" && (
        <p role="alert" className="flex items-center gap-2 text-danger"><AlertCircle size={16} /> {error}</p>
      )}
    </div>
  );
}
