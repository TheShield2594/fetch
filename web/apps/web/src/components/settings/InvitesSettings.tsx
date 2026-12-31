import { userMessage } from "../../utils/userMessage";
import { type FormEvent, useCallback, useState } from "react";
import { useResource } from "../../hooks/useResource";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, Check, Copy, Dices, KeyRound, ShieldCheck, ShieldOff, Trash2, UserPlus } from "lucide-react";
import { type AccountSummary, type AdminProof, api, ApiError, type Invite } from "../../api";
import { useAccount } from "../../hooks/useAccount";
import { useTransientFlag } from "../../hooks/useTransientFlag";
import { ConfirmReview } from "../ConfirmReview";
import { newPasswordProblem, PasswordField } from "../PasswordField";
import { SelectField } from "../SelectField";
import { SectionError } from "../SectionError";
import { SecondFactorField } from "./TwoFactorSettings";
import { copyText } from "../../utils/copyText";

const formatDate = (iso: string) => new Date(iso).toLocaleDateString(undefined, { dateStyle: "medium" });

/** How long a new invite link works. The API takes 1–30 days. */
const EXPIRY_CHOICES = [1, 3, 7, 14, 30] as const;
const DEFAULT_EXPIRY_DAYS = 7;

/** An invite with what it says about itself worked out as of `now`, when the list loads. */
type ListedInvite = Invite & { open: boolean; state: string };

const describeInvite = (invite: Invite, now: number): ListedInvite => {
  const expired = new Date(invite.expiresAt).getTime() <= now;
  const state = invite.usedAt
    ? invite.usedBy
      ? `Used by ${invite.usedBy}`
      : "Used"
    : expired
      ? "Expired"
      : `Open until ${formatDate(invite.expiresAt)}`;
  return { ...invite, open: !invite.usedAt && !expired, state };
};

/** "Incorrect password" for the admin's re-entered password (or the code), the server's words otherwise. */
const describeError = (err: unknown, fallback: string) =>
  err instanceof ApiError && err.status === 401
    ? err.code === "totp_required"
      ? "Enter a code from your authenticator app as well."
      : err.code === "totp_incorrect"
        ? "That code isn't right."
        : "Your password is incorrect."
    : err instanceof Error
      ? err.message
      : fallback;

/**
 * What the admin types again before acting on someone else's account: their
 * own password, and a code when they have two-factor sign-in on.
 */
function useAdminProof() {
  const { account: me } = useAccount();
  const [password, setPassword] = useState("");
  const [code, setCode] = useState("");
  const [recovery, setRecovery] = useState(false);
  // Also turned on by the server's answer, should two-factor have been turned
  // on from another browser since this page read the account.
  const [codeAsked, setCodeAsked] = useState(false);
  const needsCode = codeAsked || me?.totpEnabled === true;

  return {
    ready: password !== "" && (!needsCode || code.trim() !== ""),
    proof: (): AdminProof => ({
      adminPassword: password,
      ...(needsCode ? (recovery ? { recoveryCode: code } : { code }) : {}),
    }),
    /** A code works once, so a refused one is typed afresh. */
    refused: (err: unknown) => {
      if (err instanceof ApiError && err.code === "totp_required") setCodeAsked(true);
      setCode("");
    },
    reset: () => {
      setPassword("");
      setCode("");
      setRecovery(false);
    },
    fields: (autoFocus = false) => (
      <>
        <PasswordField
          label="Your password"
          value={password}
          onChange={setPassword}
          autoComplete="current-password"
          // eslint-disable-next-line jsx-a11y/no-autofocus -- the review these fields sit in was just opened by its button
          autoFocus={autoFocus}
        />
        {needsCode && (
          <SecondFactorField value={code} onChange={setCode} recovery={recovery} onRecoveryChange={setRecovery} />
        )}
      </>
    ),
  };
}

/** A link made just now. Its code is never shown again, so this is the only chance to copy it. */
function NewInvite({ url }: { url: string }) {
  const [copied, setCopied] = useTransientFlag();
  const [copyError, setCopyError] = useTransientFlag(3000);

  const copy = () => {
    copyText(url).then(() => setCopied(true)).catch(() => setCopyError(true));
  };

  return (
    <div className="space-y-2 rounded-xl p-3 border border-line bg-page-1">
      <p className="text-sm text-ink-dim">
        Send this link to the person you're inviting. It works once, and it won't be shown again.
      </p>
      <div className="flex items-center gap-2">
        <input
          readOnly
          value={url}
          aria-label="Invite link"
          onFocus={(e) => e.currentTarget.select()}
          className="w-full min-w-0 rounded-lg border px-2.5 py-1.5 font-mono text-xs field-control border-line-field text-ink bg-page-0"
        />
        <button type="button" onClick={copy} className="btn-secondary flex-none" aria-label="Copy invite link">
          {copied ? <Check size={16} /> : <Copy size={16} />}
        </button>
      </div>
      {copyError && <p role="alert" className="text-xs text-danger">Couldn't copy. Select the link and copy it by hand.</p>}
    </div>
  );
}

/** A generated temporary password is read out and retyped: no look-alike characters in it. */
const TEMP_PASSWORD_ALPHABET="ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";

/** 16 is comfortably over the server's 8-character minimum for a new password. */
const TEMP_PASSWORD_LENGTH=16;

function generateTemporaryPassword(): string {
  const values = crypto.getRandomValues(new Uint32Array(TEMP_PASSWORD_LENGTH));
  let out = "";
  for (let i = 0; i < TEMP_PASSWORD_LENGTH; i++) {
    const char = TEMP_PASSWORD_ALPHABET[(values[i] ?? 0) % TEMP_PASSWORD_ALPHABET.length];
    if (char) out += char;
  }
  return out;
}

/**
 * A temporary password for a member who forgot theirs. The admin types or
 * generates one, passes it on, and the member chooses their own at their
 * next sign-in.
 */
function TemporaryPasswordForm({
  account,
  onDone,
  onCancel,
}: {
  account: AccountSummary;
  onDone: () => void;
  onCancel: () => void;
}) {
  const [password, setPassword] = useState("");
  const admin = useAdminProof();
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [fieldError, setFieldError] = useState<string | undefined>();
  const [copied, setCopied] = useTransientFlag(3000);
  const [copyError, setCopyError] = useTransientFlag(3000);

  const generate = () => {
    setPassword(generateTemporaryPassword());
    setFieldError(undefined);
  };

  const copy = () => {
    copyText(password).then(() => setCopied(true)).catch(() => setCopyError(true));
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const problem = newPasswordProblem(password);
    setFieldError(problem ?? undefined);
    if (problem || !admin.ready) return;
    setSaving(true);
    setError(null);
    try {
      await api.setMemberPassword(account.id, password, admin.proof());
      onDone();
    } catch (err) {
      admin.refused(err);
      setError(describeError(err, "Could not set the password."));
      setSaving(false);
    }
  };

  return (
    <form
      onSubmit={submit}
      noValidate
      aria-label={`Temporary password for ${account.username}`}
      className="mt-3 space-y-3 border-t pt-3 border-line"
    >
      <p className="text-sm text-ink">
        Give <strong>{account.username}</strong> a temporary password. They&apos;re signed out of every browser and asked
        to choose their own when they next sign in. Their access tokens are deleted and single sign-on is unlinked. Their
        Stremio addon and calendar addresses, shared links and webhook key stop working. Their TVs stay signed in. Pass the password on to them yourself.
      </p>
      <PasswordField
        label="Temporary password"
        value={password}
        onChange={setPassword}
        autoComplete="new-password"
        newPassword
        error={fieldError}
        // eslint-disable-next-line jsx-a11y/no-autofocus -- opened by the Temporary password button, so focus belongs here
        autoFocus
      />
      <div className="flex flex-wrap items-center gap-2">
        <button type="button" className="btn-secondary btn-sm" onClick={generate}>
          <Dices size={14} /> Generate
        </button>
        <button type="button" className="btn-secondary btn-sm" onClick={copy} disabled={!password} aria-label="Copy temporary password">
          {copied ? <Check size={14} /> : <Copy size={14} />} Copy
        </button>
        {copyError && <p role="alert" className="text-xs text-danger">Couldn't copy. Select the field and copy it by hand.</p>}
      </div>
      {admin.fields()}
      {error && <p role="alert" className="text-xs text-danger">{error}</p>}
      <div className="flex flex-wrap gap-2">
        <button type="submit" disabled={saving || !password || !admin.ready} className="btn-primary btn-sm">
          {saving ? <DotSpinner size={14} /> : <KeyRound size={14} />} Set temporary password
        </button>
        <button type="button" onClick={onCancel} disabled={saving} className="btn-secondary btn-sm">Cancel</button>
      </div>
    </form>
  );
}

type AccountAction = "remove" | "password" | "admin" | "totp";

function AccountRow({
  account,
  isMe,
  onChanged,
  onMadeAdmin,
}: {
  account: AccountSummary;
  isMe: boolean;
  onChanged: () => void;
  onMadeAdmin: () => void;
}) {
  const [action, setAction] = useState<AccountAction | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const admin = useAdminProof();
  const [notice, setNotice] = useState<string | null>(null);
  const member = !account.isAdmin && !isMe;

  const open = (next: AccountAction) => {
    setAction(next);
    setError(null);
    setNotice(null);
    admin.reset();
  };

  const remove = async () => {
    setBusy(true);
    setError(null);
    try {
      await api.deleteAccount(account.id, admin.proof());
    } catch (err) {
      admin.refused(err);
      setError(describeError(err, "Could not remove the account."));
      setBusy(false);
      return;
    }
    // Done whether or not the list reloads: a failed reload must not leave
    // the review stuck on a busy button for an account that is gone.
    setBusy(false);
    setAction(null);
    onChanged();
  };

  const makeAdmin = async () => {
    setBusy(true);
    setError(null);
    try {
      await api.makeAdmin(account.id, admin.proof());
      onMadeAdmin();
    } catch (err) {
      admin.refused(err);
      setError(describeError(err, "Could not make this account the admin."));
      setBusy(false);
    }
  };

  const removeTotp = async () => {
    setBusy(true);
    setError(null);
    try {
      await api.removeMemberTotp(account.id, admin.proof());
    } catch (err) {
      admin.refused(err);
      setError(describeError(err, "Could not turn off two-factor sign-in."));
      setBusy(false);
      return;
    }
    setBusy(false);
    setAction(null);
    setNotice(`Two-factor sign-in is off for ${account.username}. They sign in with their password alone.`);
    onChanged();
  };

  const profiles = `${account.profileCount} ${account.profileCount === 1 ? "profile" : "profiles"}`;

  return (
    <li className="rounded-xl border px-3 py-2.5 text-sm border-line bg-page-1 text-ink-dim">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span>
          <strong className="text-ink">{account.username}</strong>
          {account.isAdmin && <span className="ml-2 text-xs text-accent-text">Admin</span>}
          {isMe && <span className="ml-2 text-xs">You</span>}
          {account.totpEnabled && <span className="ml-2 text-xs">Two-factor on</span>}
          <span className="ml-2 text-xs">{profiles}</span>
        </span>
        {member && action === null && (
          <span className="flex flex-wrap items-center gap-1">
            <button type="button" onClick={() => open("password")} className="btn-secondary btn-sm" aria-label={`Set a temporary password for ${account.username}`}>
              <KeyRound size={14} /> Temporary password
            </button>
            {account.totpEnabled && (
              <button type="button" onClick={() => open("totp")} className="btn-secondary btn-sm" aria-label={`Turn off two-factor sign-in for ${account.username}`}>
                <ShieldOff size={14} /> Turn off two-factor
              </button>
            )}
            <button type="button" onClick={() => open("admin")} className="btn-secondary btn-sm" aria-label={`Make ${account.username} the admin`}>
              <ShieldCheck size={14} /> Make admin
            </button>
            <button
              type="button"
              onClick={() => open("remove")}
              aria-label={`Remove ${account.username}`}
              className="rounded-lg p-1.5 text-danger hover:bg-[var(--surface-strong)]"
            >
              <Trash2 size={16} />
            </button>
          </span>
        )}
      </div>
      {notice && (
        <p role="status" className="mt-2 flex items-center gap-1.5 text-xs text-success"><Check size={14} /> {notice}</p>
      )}
      {action === "remove" && (
        <ConfirmReview
          label={`Remove ${account.username}?`}
          message={
            <>
              Remove <strong>{account.username}</strong>? Their {profiles} and everything in them go too: lists, watch
              history, ratings and resume points. Their TVs are signed out. This can&apos;t be undone.
            </>
          }
          confirmLabel="Remove account"
          onConfirm={() => void remove()}
          onCancel={() => setAction(null)}
          busy={busy}
          disabled={!admin.ready}
          error={error}
        >
          {admin.fields(true)}
        </ConfirmReview>
      )}
      {action === "password" && (
        <TemporaryPasswordForm
          account={account}
          onCancel={() => setAction(null)}
          onDone={() => {
            setAction(null);
            setNotice(`${account.username} has a temporary password. Pass it on to them.`);
          }}
        />
      )}
      {action === "totp" && (
        <ConfirmReview
          label={`Turn off two-factor sign-in for ${account.username}?`}
          message={
            <>
              Turn off two-factor sign-in for <strong>{account.username}</strong>? Do this when they&apos;ve lost their
              authenticator and their recovery codes. They sign in with their password alone until they turn it on again.
            </>
          }
          confirmLabel="Turn off two-factor"
          icon={<ShieldOff size={14} />}
          onConfirm={() => void removeTotp()}
          onCancel={() => setAction(null)}
          busy={busy}
          disabled={!admin.ready}
          error={error}
        >
          {admin.fields(true)}
        </ConfirmReview>
      )}
      {action === "admin" && (
        <ConfirmReview
          label={`Make ${account.username} the admin?`}
          message={
            <>
              Make <strong>{account.username}</strong> the admin? There is one admin at a time, so you stop being it:
              they will look after the server&apos;s settings, invites and accounts, and you keep your own profiles.
            </>
          }
          confirmLabel="Make admin"
          icon={<ShieldCheck size={14} />}
          tone="primary"
          onConfirm={() => void makeAdmin()}
          onCancel={() => setAction(null)}
          busy={busy}
          disabled={!admin.ready}
          error={error}
        >
          {admin.fields(true)}
        </ConfirmReview>
      )}
    </li>
  );
}

function InviteRow({ invite, onRevoked }: { invite: ListedInvite; onRevoked: () => void }) {
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const revoke = async () => {
    setBusy(true);
    setError(null);
    try {
      await api.revokeInvite(invite.id);
    } catch (err) {
      setError(userMessage(err, "Could not revoke the invite."));
      setBusy(false);
      return;
    }
    // As for an account: the review closes on success, whether or not the
    // list then reloads (the reload reports its own failure).
    setBusy(false);
    setConfirming(false);
    onRevoked();
  };

  return (
    <li className="text-sm text-ink-dim">
      <div className="flex items-center justify-between gap-3">
        <span>
          Created {formatDate(invite.createdAt)} · {invite.state}
        </span>
        {invite.open && !confirming && (
          <button
            type="button"
            onClick={() => setConfirming(true)}
            aria-label="Revoke invite"
            className="rounded-lg p-1.5 text-danger hover:bg-[var(--surface-strong)]"
          >
            <Trash2 size={16} />
          </button>
        )}
      </div>
      {confirming && (
        <ConfirmReview
          label="Revoke this invite?"
          message="Revoke this invite? The link stops working, so whoever has it can't make an account with it."
          confirmLabel="Revoke invite"
          onConfirm={() => void revoke()}
          onCancel={() => setConfirming(false)}
          busy={busy}
          error={error}
          className="mt-2 space-y-3 rounded-xl border p-3"
        />
      )}
    </li>
  );
}

/**
 * Used and expired invites were listed forever (#1172). One confirmed click
 * deletes them all; open invites are left alone. The server's revoke takes
 * any invite, used or not.
 */
function ClearUsedInvites({ invites, onCleared }: { invites: ListedInvite[]; onCleared: () => void }) {
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const closed = invites.filter((invite) => !invite.open);
  if (closed.length === 0) return null;

  const clear = async () => {
    setBusy(true);
    setError(null);
    let failed = 0;
    for (const invite of closed) {
      try {
        await api.revokeInvite(invite.id);
      } catch {
        failed += 1;
      }
    }
    setBusy(false);
    if (failed > 0) {
      setError(`Couldn't clear ${failed} of ${closed.length} invites. Try again.`);
    } else {
      setConfirming(false);
    }
    onCleared();
  };

  if (!confirming) {
    return (
      <button type="button" onClick={() => { setError(null); setConfirming(true); }} className="btn-secondary btn-sm">
        <Trash2 size={14} /> Clear used and expired
      </button>
    );
  }
  return (
    <ConfirmReview
      label="Clear used and expired invites?"
      message={`Clear ${closed.length} used and expired ${closed.length === 1 ? "invite" : "invites"} from this list? Open invites keep working.`}
      confirmLabel="Clear"
      onConfirm={() => void clear()}
      onCancel={() => setConfirming(false)}
      busy={busy}
      error={error}
      className="mt-2 space-y-3 rounded-xl border p-3"
    />
  );
}

export function InvitesSettings() {
  const { account: me, refresh: refreshAccount } = useAccount();
  const [newUrl, setNewUrl] = useState<string | null>(null);
  const [expiryDays, setExpiryDays] = useState<number>(DEFAULT_EXPIRY_DAYS);
  const [creating, setCreating] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // Its error is kept apart from an action's, so it can carry its own Retry.
  const listed = useResource(
    useCallback(async () => {
      const [inviteList, accountList] = await Promise.all([api.getInvites(), api.getAccounts()]);
      const now = Date.now();
      return {
        invites: inviteList.invites.map((invite) => describeInvite(invite, now)),
        accounts: accountList.accounts,
      };
    }, []),
    "Couldn't load invites and accounts."
  );
  const invites = listed.data?.invites ?? null;
  const accounts = listed.data?.accounts ?? null;
  const load = listed.reload;

  const createInvite = async () => {
    setCreating(true);
    setError(null);
    try {
      const { invite, url } = await api.createInvite(expiryDays);
      // The server builds the link from FETCH_WEB_PUBLIC. Without it, this
      // page's own address is the next best guess.
      setNewUrl(url ?? `${window.location.origin}/invite/${invite.code}`);
      load();
    } catch (err) {
      setError(userMessage(err, "Could not create an invite."));
    } finally {
      setCreating(false);
    }
  };

  return (
    <div className="space-y-5">
      <p className="text-sm leading-relaxed text-ink-dim">
        Nobody can sign up without an invite. Each person gets their own account with their own profiles, lists and
        history.
      </p>

      <div className="space-y-1 text-sm leading-relaxed text-ink-dim">
        <p className="font-medium text-ink">What members can do</p>
        <p>
          Members have their own profiles, lists, history, TVs and webhook key. Only the admin changes the
          server&apos;s settings (API keys, the Trakt app, the Stremio addon), invites people and manages accounts.
          Each person sets up their own AI provider.
        </p>
      </div>

      <div className="flex flex-wrap items-center gap-3">
        <SelectField
          aria-label="Invite link works for"
          value={String(expiryDays)}
          onChange={(e) => setExpiryDays(Number(e.target.value))}
          className="rounded-xl px-4 py-2.5 text-sm font-medium"
        >
          {EXPIRY_CHOICES.map((days) => (
            <option key={days} value={days}>
              Works for {days} {days === 1 ? "day" : "days"}
            </option>
          ))}
        </SelectField>
        <button type="button" onClick={() => void createInvite()} disabled={creating} className="btn-primary">
          {creating ? <DotSpinner size={16} /> : <UserPlus size={16} />} Create invite link
        </button>
      </div>
      {newUrl && <NewInvite url={newUrl} />}
      {listed.error && <SectionError message={listed.error} onRetry={load} />}
      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>
      )}

      {accounts && (
        <div className="space-y-2">
          <p className="text-sm font-medium text-ink">Accounts</p>
          <ul className="space-y-2">
            {accounts.map((account) => (
              <AccountRow
                key={account.id}
                account={account}
                isMe={account.id === me?.id}
                onChanged={load}
                // Handing admin on takes this section away from the caller;
                // asking who they are again is what hides it.
                onMadeAdmin={refreshAccount}
              />
            ))}
          </ul>
        </div>
      )}

      {invites && invites.length > 0 && (
        <div className="space-y-2">
          <p className="text-sm font-medium text-ink">Invites</p>
          <ul className="space-y-1">
            {invites.map((invite) => (
              <InviteRow key={invite.id} invite={invite} onRevoked={load} />
            ))}
          </ul>
          <ClearUsedInvites invites={invites} onCleared={load} />
        </div>
      )}
    </div>
  );
}
