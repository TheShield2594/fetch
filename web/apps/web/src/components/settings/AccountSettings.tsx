import { type FormEvent, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, Check, LogOut, Pencil, Trash2 } from "lucide-react";
import { api, ApiError } from "../../api";
import { useAccount } from "../../hooks/useAccount";
import { ConfirmReview } from "../ConfirmReview";
import { newPasswordProblem, PasswordField } from "../PasswordField";
import { SignInsSettings } from "./SignInsSettings";
import { ActivitySettings } from "./ActivitySettings";
import { CodeField, TwoFactorSettings } from "./TwoFactorSettings";
import { USERNAME_PATTERN, USERNAME_RULE } from "../../utils/username";

const SUBHEADING = "text-sm font-semibold";
const DIVIDED = "space-y-3 border-t pt-6";

/** "Incorrect password" (or the code) for a 401, the server's own sentence otherwise. */
const passwordError = (err: unknown, fallback: string) =>
  err instanceof ApiError && err.status === 401
    ? err.code === "totp_incorrect"
      ? "That code isn't right."
      : err.code === "totp_required"
        ? "Enter a code from your authenticator app as well."
        : "That password is incorrect."
    : err instanceof Error
      ? err.message
      : fallback;

function UsernameForm({ current, onDone, onCancel }: { current: string; onDone: () => void; onCancel: () => void }) {
  const [username, setUsername] = useState(current);
  const [password, setPassword] = useState("");
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const normalized = username.trim().toLowerCase();

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!USERNAME_PATTERN.test(normalized)) {
      setError(`Use ${USERNAME_RULE}`);
      return;
    }
    setSaving(true);
    setError(null);
    try {
      await api.changeUsername(normalized, password);
      onDone();
    } catch (err) {
      setError(passwordError(err, "Could not change the username."));
      setSaving(false);
    }
  };

  return (
    <form onSubmit={submit} className="space-y-3">
      <div>
        <label htmlFor="account-username" className="block text-xs font-semibold" style={{ color: "var(--text)" }}>
          New username
        </label>
        <input
          id="account-username"
          // eslint-disable-next-line jsx-a11y/no-autofocus -- opened by the Change button, so focus belongs here
          autoFocus
          value={username}
          onChange={(e) => setUsername(e.target.value)}
          autoComplete="username"
          autoCapitalize="none"
          spellCheck={false}
          maxLength={32}
          aria-describedby="account-username-rule"
          className="mt-1.5 w-full rounded-xl border border-[var(--border-field)] bg-[var(--bg-0)] px-4 py-3 text-sm text-[var(--text)] field-control"
        />
        <p id="account-username-rule" className="mt-1.5 text-xs" style={{ color: "var(--text-mute)" }}>
          {USERNAME_RULE} You sign in with it; it is stored in lower case.
        </p>
      </div>
      <PasswordField label="Current password" value={password} onChange={setPassword} autoComplete="current-password" />
      {error && <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>}
      <div className="flex gap-2">
        <button type="submit" disabled={saving || !password || normalized === current} className="btn-primary btn-sm">
          {saving ? <DotSpinner size={14} /> : <Check size={14} />} Save username
        </button>
        <button type="button" onClick={onCancel} disabled={saving} className="btn-secondary btn-sm">Cancel</button>
      </div>
    </form>
  );
}

function ChangePasswordForm({ onChanged }: { onChanged: () => void }) {
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [confirm, setConfirm] = useState("");
  const [signOutTvs, setSignOutTvs] = useState(false);
  const [saving, setSaving] = useState(false);
  const [errors, setErrors] = useState<{ next?: string | undefined; confirm?: string | undefined }>({});
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const found = {
      // The same rule as the temporary-password screen (#1146); the server
      // checks it too.
      next: newPasswordProblem(next) ?? (current && next === current ? "Choose a different password." : undefined),
      confirm: confirm !== next ? "The new passwords don't match." : undefined,
    };
    setErrors(found);
    setDone(null);
    if (found.next || found.confirm) return;
    setSaving(true);
    setError(null);
    try {
      await api.changePassword(current, next, { signOutTvs });
      setCurrent("");
      setNext("");
      setConfirm("");
      setDone(
        signOutTvs
          ? "Password changed. Your other browsers and every TV have been signed out."
          : "Password changed. Your other browsers have been signed out."
      );
      setSignOutTvs(false);
      onChanged();
    } catch (err) {
      setError(passwordError(err, "Could not change the password."));
    } finally {
      setSaving(false);
    }
  };

  return (
    <form onSubmit={submit} noValidate className="space-y-3">
      <PasswordField label="Current password" value={current} onChange={setCurrent} autoComplete="current-password" />
      <PasswordField
        label="New password"
        value={next}
        onChange={setNext}
        autoComplete="new-password"
        error={errors.next}
        newPassword
      />
      <PasswordField
        label="Confirm new password"
        value={confirm}
        onChange={setConfirm}
        autoComplete="new-password"
        error={errors.confirm}
      />
      {/* The whole label is the target, and under a finger at least 44px. */}
      <label className="flex cursor-pointer items-start gap-2 text-sm [@media(pointer:coarse)]:min-h-11 [@media(pointer:coarse)]:py-1" style={{ color: "var(--text-dim)" }}>
        <input
          type="checkbox"
          checked={signOutTvs}
          onChange={(e) => setSignOutTvs(e.target.checked)}
          className="mt-0.5 h-4 w-4 flex-none"
        />
        <span>
          Also sign out every TV. Your other browsers are always signed out; a TV keeps its own sign-in unless you choose
          this, and will need pairing again.
        </span>
      </label>
      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>
      )}
      {done && (
        <p role="status" className="flex items-center gap-2 text-sm text-success"><Check size={16} /> {done}</p>
      )}
      <button type="submit" disabled={saving || !current || !next || !confirm} className="btn-secondary">
        {saving ? <DotSpinner size={16} /> : null} Change password
      </button>
    </form>
  );
}

/**
 * Deleting your own account. The admin can't: the install would be left with
 * nobody to run it, so the admin role is handed on first (Invites & accounts).
 */
function DeleteAccount({ isAdmin, totpEnabled }: { isAdmin: boolean; totpEnabled: boolean }) {
  const [open, setOpen] = useState(false);
  const [password, setPassword] = useState("");
  const [code, setCode] = useState("");
  const [useRecovery, setUseRecovery] = useState(false);
  // With two-factor on, the password alone doesn't delete everything (#1146).
  // Also turned on by the server's answer, should two-factor have been turned
  // on from another browser since this page read the account.
  const [needsCode, setNeedsCode] = useState(totpEnabled);
  const [deleting, setDeleting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  if (isAdmin) {
    return (
      <p className="text-sm" style={{ color: "var(--text-dim)" }}>
        You are the admin, so this account can&apos;t be deleted while it runs the server. Make another account the admin
        in Invites &amp; accounts first.
      </p>
    );
  }

  const remove = async () => {
    setDeleting(true);
    setError(null);
    try {
      const factor = needsCode ? (useRecovery ? { recoveryCode: code } : { code }) : undefined;
      await api.deleteMyAccount(password, factor);
      window.dispatchEvent(new Event("fetch:unauthorized"));
    } catch (err) {
      if (err instanceof ApiError && err.code === "totp_required") setNeedsCode(true);
      setError(passwordError(err, "Could not delete the account."));
      setCode("");
      setDeleting(false);
    }
  };

  if (!open) {
    return (
      <button type="button" onClick={() => setOpen(true)} className="btn-secondary btn-sm text-danger">
        <Trash2 size={14} /> Delete my account
      </button>
    );
  }

  return (
    <ConfirmReview
      label="Delete your account?"
      className="space-y-3"
      message={
        <>
          This deletes your account and every profile in it: lists, watch history, ratings and resume points, and signs out
          your TVs. It can&apos;t be undone. Export anything you want to keep from Data first.
        </>
      }
      confirmLabel="Delete my account"
      onConfirm={() => void remove()}
      onCancel={() => {
        setOpen(false);
        setPassword("");
        setCode("");
        setError(null);
      }}
      busy={deleting}
      disabled={!password || (needsCode && !code.trim())}
      error={error}
    >
      <PasswordField label="Your password" value={password} onChange={setPassword} autoComplete="current-password" autoFocus />
      {needsCode && (
        <>
          <CodeField
            label={useRecovery ? "Recovery code" : "Code from your authenticator app"}
            value={code}
            onChange={setCode}
            recovery={useRecovery}
          />
          <button
            type="button"
            className="text-xs font-medium text-accent-text underline"
            onClick={() => {
              setUseRecovery((v) => !v);
              setCode("");
            }}
          >
            {useRecovery ? "Use a code from the app instead" : "Use a recovery code instead"}
          </button>
        </>
      )}
    </ConfirmReview>
  );
}

export function AccountSettings() {
  const { account, refresh } = useAccount();
  const [signingOut, setSigningOut] = useState(false);
  // Asked first (#1214), as Remove key and Disconnect are.
  const [confirmingSignOut, setConfirmingSignOut] = useState(false);
  const [editingName, setEditingName] = useState(false);
  // Bumped when something here changes the sign-ins or the activity, so those
  // lists read again rather than show what was true before.
  const [epoch, setEpoch] = useState(0);
  const changed = () => setEpoch((n) => n + 1);

  const signOut = async () => {
    setSigningOut(true);
    try {
      await api.logout();
    } catch {
      // Signed out on this device regardless; the server forgets the session
      // when it next expires.
    } finally {
      window.dispatchEvent(new Event("fetch:unauthorized"));
    }
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <p className="text-sm" style={{ color: "var(--text-dim)" }}>
          {account ? (
            <>
              Signed in as <strong style={{ color: "var(--text)" }}>{account.username}</strong>
              {account.isAdmin && <span className="ml-2 text-xs text-accent-text">Admin</span>}
            </>
          ) : (
            "Signed in"
          )}
        </p>
        <div className="flex gap-2">
          {account && !editingName && (
            <button type="button" onClick={() => setEditingName(true)} className="btn-secondary">
              <Pencil size={16} /> Change username
            </button>
          )}
          {!confirmingSignOut && (
            <button type="button" onClick={() => setConfirmingSignOut(true)} className="btn-secondary">
              <LogOut size={16} /> Sign out
            </button>
          )}
        </div>
        {confirmingSignOut && (
          <ConfirmReview
            label="Sign out?"
            message="Sign out of Fetch on this browser?"
            confirmLabel="Sign out"
            icon={<LogOut size={14} />}
            busy={signingOut}
            onConfirm={() => void signOut()}
            onCancel={() => setConfirmingSignOut(false)}
            className="w-full space-y-3 rounded-xl border p-3"
          />
        )}
      </div>

      {account && editingName && (
        <UsernameForm
          current={account.username}
          onDone={() => {
            setEditingName(false);
            refresh();
            changed();
          }}
          onCancel={() => setEditingName(false)}
        />
      )}

      {account && (
        <>
          <section aria-labelledby="account-password" className={DIVIDED} style={{ borderColor: "var(--border)" }}>
            <h3 id="account-password" className={SUBHEADING} style={{ color: "var(--text)" }}>Change password</h3>
            <ChangePasswordForm
              onChanged={() => {
                refresh();
                changed();
              }}
            />
          </section>

          <section aria-labelledby="account-2fa" className={DIVIDED} style={{ borderColor: "var(--border)" }}>
            <h3 id="account-2fa" className={SUBHEADING} style={{ color: "var(--text)" }}>Two-factor sign-in</h3>
            <TwoFactorSettings
              username={account.username}
              onChanged={() => {
                refresh();
                changed();
              }}
            />
          </section>

          <section aria-labelledby="account-signins" className={DIVIDED} style={{ borderColor: "var(--border)" }}>
            <h3 id="account-signins" className={SUBHEADING} style={{ color: "var(--text)" }}>Where you&apos;re signed in</h3>
            <SignInsSettings epoch={epoch} onChanged={changed} />
          </section>

          <section aria-labelledby="account-activity" className={DIVIDED} style={{ borderColor: "var(--border)" }}>
            <h3 id="account-activity" className={SUBHEADING} style={{ color: "var(--text)" }}>Recent activity</h3>
            <ActivitySettings epoch={epoch} />
          </section>

          <section aria-labelledby="account-delete" className={DIVIDED} style={{ borderColor: "var(--border)" }}>
            <h3 id="account-delete" className={SUBHEADING} style={{ color: "var(--text)" }}>Delete account</h3>
            <DeleteAccount isAdmin={account.isAdmin} totpEnabled={account.totpEnabled === true} />
          </section>
        </>
      )}
    </div>
  );
}

