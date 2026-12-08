import { userMessage } from "../utils/userMessage";
import { type FormEvent, type ReactNode, useCallback, useEffect, useId, useRef, useState } from "react";
import { DotSpinner } from "../components/DotSpinner";
import { Check, CheckCircle2, ChevronDown, AlertCircle, AlertTriangle, ArrowLeft, ArrowRight, Link as LinkIcon, ListChecks, Server, Tv } from "lucide-react";
import {
  type Account,
  api,
  ApiError,
  inviteCodeFromPath,
  isTotpChallenge,
  type Profile,
  runtimeConfig,
  type TmdbStatus,
} from "../api";
import { BrandLockup } from "../components/BrandMark";
import { TmdbSettings } from "../components/settings/TmdbSettings";
import { TraktSettings } from "../components/settings/TraktSettings";
import { MdbListSettings, SimklSettings } from "../components/settings/TrackerSignInSettings";
import { MediaServersSettings } from "../components/settings/MediaServersSettings";
import { PairingCodeForm } from "../components/settings/DevicesSettings";
import { AvatarPicker, type AvatarChoice } from "../components/profile/AvatarPicker";
import { SECTION_TITLE } from "../components/typography";
import {
  FIELD_LABEL_CLASS as LABEL_CLASS,
  FieldError,
  newPasswordProblem,
  PASSWORD_INPUT_CLASS as INPUT_CLASS,
  PasswordField,
} from "../components/PasswordField";
import { ssoApi, ssoErrorMessage, type SsoOutcome, takeSsoOutcome } from "../api/sso";
import { lockoutEnd, CopyableCommand, RECOVERY_GUIDE_URL, SecondFactorStep, SignInLockout } from "../components/auth/SignInParts";
import { clearSetupProgress, readSetupProgress, writeSetupProgress } from "../utils/setupProgress";
import { afterSignIn, rememberSharedCopyFromAddress } from "../utils/sharedCopy";
import { USERNAME_PATTERN, USERNAME_RULE } from "../utils/username";

/** The README's quick start, where the `.env` file and its `API_TOKEN` line are walked through. */
const SETUP_GUIDE_URL = "https://github.com/TheShield2594/fetch/blob/main/web/README.md#docker-compose-install-recommended";

/** Where a free TMDB API key comes from. The settings page's intro links here too. */
const TMDB_API_KEY_URL = "https://www.themoviedb.org/settings/api";

/** Where the TV app is installed from: the repo's supported-devices and install section. */
const TV_APP_INSTALL_URL = "https://github.com/TheShield2594/fetch#supported-devices-and-installing";

type Step = "account" | "profile" | "tmdb" | "history" | "tv" | "done";

/**
 * The admin's first run: the account, who is watching, the metadata key, where
 * history comes from, and the TV. Signing in stops after "account"; joining
 * by invite ends at the profile the invite made (#1141).
 */
export const WIZARD_STEPS: Step[] = ["account", "profile", "tmdb", "history", "tv", "done"];

/**
 * What the progress count is of: the steps of work, not the closing "You're
 * all set" card. `previousStep` still runs off the full list.
 */
export const PROGRESS_STEPS: Step[] = WIZARD_STEPS.filter((step) => step !== "done");

/** The step to return to from `step`, or null if it is the entry point. */
export function previousStep(step: Step): Step | null {
  const index = WIZARD_STEPS.indexOf(step);
  return index > 0 ? (WIZARD_STEPS[index - 1] ?? null) : null;
}

function BackButton({ onBack }: { onBack: () => void }) {
  return (
    <button
      type="button"
      onClick={onBack}
      className="btn-secondary btn-lg w-full"
    >
      <ArrowLeft size={16} /> Back
    </button>
  );
}

function WizardShell({
  step,
  showProgress,
  onFinishLater,
  children,
}: {
  step: Step;
  showProgress: boolean;
  /** Offered past the account step: closes the wizard, which the Shelf can reopen. */
  onFinishLater?: (() => void) | undefined;
  children: React.ReactNode;
}) {
  const index = PROGRESS_STEPS.indexOf(step);
  // "You're all set" closes the wizard; it is not a step of work, so it gets no
  // count and no bar.
  const counted = index >= 0;
  const position = index + 1;
  const total = PROGRESS_STEPS.length;
  const label = `Step ${position} of ${total}`;

  return (
    <div className="flex min-h-screen items-center justify-center px-6 py-12">
      <div className="w-full max-w-md space-y-6">
        <BrandLockup />

        {/* The bars alone say nothing to a screen reader and give no sense of
            how much is left to anyone else, so the count carries the meaning
            and the bars are decoration on top of it. */}
        {showProgress && counted && (
        <div className="space-y-2">
          <div
            className="flex items-center justify-center gap-2"
            role="progressbar"
            aria-label="Setup progress"
            aria-valuemin={1}
            aria-valuemax={total}
            aria-valuenow={position}
            aria-valuetext={label}
          >
            {PROGRESS_STEPS.map((s, i) => (
              <span
                key={s}
                className={`h-1.5 w-8 rounded-full transition-colors ${i <= index ? "bg-accent-500" : ""}`}
                style={i <= index ? undefined : { backgroundColor: "var(--surface)" }}
              />
            ))}
          </div>
          <p className="text-center text-xs font-medium" style={{ color: "var(--text-mute)" }} aria-hidden="true">
            {label}
          </p>
        </div>
        )}

        <div
          className="rounded-2xl p-6 shadow-e1"
          style={{ border: "1px solid var(--border)", backgroundColor: "var(--bg-0)" }}
        >
          {children}
        </div>

        {onFinishLater && (
          <p className="text-center text-sm" style={{ color: "var(--text-mute)" }}>
            <button
              type="button"
              onClick={onFinishLater}
              className="rounded underline underline-offset-2 hover:text-[var(--text)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
            >
              Finish later
            </button>
            {" "}· the Shelf keeps a link back here.
          </p>
        )}
      </div>
    </div>
  );
}

type AccountMode = "bootstrap" | "login" | "register";

/**
 * A labelled text field. The label sits above the field and stays while you
 * type: a placeholder standing in for one vanished on the first keystroke, and
 * on the account form left three rows of identical dots.
 */
function TextField({
  label,
  value,
  onChange,
  error,
  inputRef,
  hint,
  ...rest
}: {
  label: string;
  value: string;
  onChange: (value: string) => void;
  error?: string | undefined;
  inputRef?: React.Ref<HTMLInputElement>;
  /** Small muted help under the field, such as what it must contain; read as part of its description. */
  hint?: React.ReactNode;
} & Omit<React.InputHTMLAttributes<HTMLInputElement>, "value" | "onChange">) {
  const id = useId();
  const errorId = `${id}-error`;
  const hintId = `${id}-hint`;
  const describedBy = [hint ? hintId : null, error ? errorId : null].filter(Boolean).join(" ") || undefined;
  return (
    <div>
      <label htmlFor={id} className={LABEL_CLASS} style={{ color: "var(--text)" }}>
        {label}
      </label>
      <input
        {...rest}
        id={id}
        ref={inputRef}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        aria-invalid={error ? true : undefined}
        aria-describedby={describedBy}
        className={`mt-1.5 ${INPUT_CLASS}`}
      />
      {hint && (
        <p id={hintId} className="mt-1.5 text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>
          {hint}
        </p>
      )}
      <FieldError id={errorId} message={error} />
    </div>
  );
}

type AccountField = "apiToken" | "username" | "password" | "confirm";

const ACCOUNT_COPY: Record<AccountMode, { title: string; body: string; submit: string }> = {
  bootstrap: {
    title: "Create the admin account",
    body: "Paste the API token your server was configured with, then choose the username and password you'll sign in with.",
    submit: "Create account",
  },
  login: {
    title: "Sign in",
    body: "Sign in with the username and password for your Fetch account.",
    submit: "Sign in",
  },
  register: {
    title: "Join Fetch",
    body: "You've been invited. Choose a username and password for your account.",
    submit: "Create account",
  },
};

/**
 * "Sign in with …", for a server with a single sign-on provider. The browser
 * goes to the provider and comes back signed in, or with why it isn't.
 */
function SsoSignInButton({ providerName }: { providerName: string }) {
  const [starting, setStarting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const start = async () => {
    setStarting(true);
    setError(null);
    try {
      const { url } = await ssoApi.startSsoSignIn();
      window.location.assign(url);
    } catch (err) {
      setError(userMessage(err, "Could not reach the Fetch server."));
      setStarting(false);
    }
  };

  return (
    <div className="space-y-2">
      <div className="flex items-center gap-3 text-xs" style={{ color: "var(--text-mute)" }}>
        <span aria-hidden="true" className="h-px flex-1" style={{ background: "var(--border)" }} />
        or
        <span aria-hidden="true" className="h-px flex-1" style={{ background: "var(--border)" }} />
      </div>
      <button type="button" onClick={() => void start()} disabled={starting} className="btn-secondary btn-lg w-full">
        {starting ? <><DotSpinner size={16} /> Opening {providerName}…</> : <>Sign in with {providerName}</>}
      </button>
      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>
      )}
    </div>
  );
}

const DEAD_INVITE_COPY: Record<"unknown" | "used" | "expired", string> = {
  expired: "This invite link has expired.",
  used: "This invite link has already been used to make an account.",
  unknown: "This invite link isn't valid. It may have been revoked, or copied only in part.",
};

/**
 * Whether the invite in the link can still be used, asked as the page opens
 * (#1140). `"checking"` until the server answers; `"ok"` when it can, and
 * also when the server couldn't be asked, since registering will say so
 * anyway; otherwise why it can't.
 */
function useInviteCheck(inviteCode: string | null): "checking" | "ok" | "unknown" | "used" | "expired" {
  const [state, setState] = useState<"checking" | "ok" | "unknown" | "used" | "expired">(inviteCode ? "checking" : "ok");
  useEffect(() => {
    if (!inviteCode) return;
    let live = true;
    api.checkInvite(inviteCode).then(
      (result) => {
        if (live) setState(result.valid ? "ok" : result.reason);
      },
      () => {
        if (live) setState("ok");
      },
    );
    return () => {
      live = false;
    };
  }, [inviteCode]);
  return state;
}

/** An invite link that can't be used: why, and what to do instead of filling in a form that would fail. */
function DeadInviteStep({ reason }: { reason: "unknown" | "used" | "expired" }) {
  return (
    <div className="space-y-4">
      <div>
        <h1 className={SECTION_TITLE}>This invite can't be used</h1>
        <p role="alert" className="mt-1 text-sm leading-relaxed [text-wrap:pretty]" style={{ color: "var(--text-mute)" }}>
          {DEAD_INVITE_COPY[reason]} Ask whoever sent it for a new one.
        </p>
      </div>
      <a href="/signin" className="btn-secondary btn-lg w-full">
        Already have an account? Sign in
      </a>
    </div>
  );
}

function AccountStep({
  mode,
  inviteCode,
  onSignedIn,
  onSwitchMode,
  ssoProvider = null,
  ssoOutcome = null,
  sessionExpired = false,
}: {
  mode: AccountMode;
  inviteCode: string | null;
  onSignedIn: (account: Account, password: string) => void;
  /**
   * Between the invite's two cards: the person may already have an account
   * (#1141). Only offered when the link is an invite.
   */
  onSwitchMode?: ((next: AccountMode) => void) | null;
  /** The single sign-on provider's name, when the server has one. */
  ssoProvider?: string | null;
  /** How a single sign-on that just came back ended: a code to ask for, or why it failed. */
  ssoOutcome?: SsoOutcome | null;
  /** Set when a live session's 401 opened this wizard (#1142); the sign-in card says so. */
  sessionExpired?: boolean;
}) {
  // A token already on this device from before accounts existed is the API
  // token, so it fills in the first-run form rather than being asked for again.
  const [apiToken, setApiToken] = useState(() => (runtimeConfig.hasSession() ? "" : runtimeConfig.getLegacyApiToken()));
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [confirm, setConfirm] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(() =>
    ssoOutcome?.kind === "error" ? ssoErrorMessage(ssoOutcome.code, ssoProvider) : null
  );
  const [lockedUntil, setLockedUntil] = useState<number | null>(null);
  const clearLockout = useCallback(() => setLockedUntil(null), []);
  const [fieldErrors, setFieldErrors] = useState<Partial<Record<AccountField, string>>>({});
  // Set once the password was right on an account with two-factor sign-in on:
  // the form then asks for the code instead. Single sign-on stands in for the
  // password, so it can arrive here with a challenge too.
  const [challenge, setChallenge] = useState<string | null>(() =>
    ssoOutcome?.kind === "totp" ? ssoOutcome.challenge : null
  );
  const inviteState = useInviteCheck(mode === "register" ? inviteCode : null);
  const copy = ACCOUNT_COPY[mode];

  // Switching cards is not a failure: the last attempt's verdict does not
  // follow the person to the other one.
  const switchMode = (next: AccountMode) => {
    setError(null);
    setFieldErrors({});
    onSwitchMode?.(next);
  };
  const creating = mode !== "login";
  const apiTokenRef = useRef<HTMLInputElement>(null);
  const usernameRef = useRef<HTMLInputElement>(null);
  const passwordRef = useRef<HTMLInputElement>(null);
  const confirmRef = useRef<HTMLInputElement>(null);

  /**
   * What's wrong with the form, field by field, in the order the fields
   * appear. Checked on submit rather than by holding the button disabled: a
   * greyed-out button doesn't say which field it is waiting for, and on the
   * first-run form that is usually the API token, above the fold on a phone.
   */
  const validate = (): Partial<Record<AccountField, string>> => {
    const errors: Partial<Record<AccountField, string>> = {};
    if (mode === "bootstrap" && !apiToken.trim()) errors.apiToken = "Enter the API token your server was configured with.";
    if (!username.trim()) errors.username = "Enter a username.";
    // The server normalizes to lower case before it checks, so test what it will see.
    else if (creating && !USERNAME_PATTERN.test(username.trim().toLowerCase())) errors.username = USERNAME_RULE;
    if (!password) errors.password = "Enter a password.";
    else if (creating) {
      const problem = newPasswordProblem(password);
      if (problem) errors.password = problem;
    }
    if (creating) {
      if (!confirm) errors.confirm = "Enter the password again.";
      else if (password && password !== confirm) errors.confirm = "The passwords don't match.";
    }
    return errors;
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const errors = validate();
    setFieldErrors(errors);
    const first = (["apiToken", "username", "password", "confirm"] as const).find((f) => errors[f]);
    if (first) {
      setError(null);
      const refs = { apiToken: apiTokenRef, username: usernameRef, password: passwordRef, confirm: confirmRef };
      refs[first].current?.focus();
      return;
    }

    setSubmitting(true);
    setError(null);
    try {
      const result =
        mode === "bootstrap"
          ? await api.bootstrapAdmin(apiToken.trim(), username.trim(), password)
          : mode === "register"
            ? await api.register(inviteCode ?? "", username.trim(), password)
            : await api.login(username.trim(), password);
      if (isTotpChallenge(result)) {
        setChallenge(result.challenge);
        return;
      }
      onSignedIn(result, password);
    } catch (err) {
      const lockedOutUntil = lockoutEnd(err);
      if (lockedOutUntil !== null) {
        setLockedUntil(lockedOutUntil);
        return;
      }
      if (mode === "bootstrap" && err instanceof ApiError && err.status === 401) {
        setError("That API token was rejected by the server. Double-check it and try again.");
      } else {
        setError(userMessage(err, "Could not reach the Fetch server."));
      }
    } finally {
      setSubmitting(false);
    }
  };

  if (inviteState === "checking") {
    return (
      <p className="flex items-center justify-center gap-2 text-sm" style={{ color: "var(--text-mute)" }}>
        <DotSpinner size={16} /> Checking your invite…
      </p>
    );
  }
  if (inviteState !== "ok") return <DeadInviteStep reason={inviteState} />;

  if (challenge) {
    return (
      <SecondFactorStep
        challenge={challenge}
        onSignedIn={(account) => onSignedIn(account, password)}
        onRestart={(message) => {
          setChallenge(null);
          setError(message);
        }}
      />
    );
  }

  return (
    <form onSubmit={submit} noValidate className="space-y-4">
      <div>
        {/* Not "Welcome to Fetch": the lockup above already says the name,
            and a step's heading is better spent saying what the step wants. */}
        <h1 className={SECTION_TITLE}>{copy.title}</h1>
        <p className="mt-1 text-sm leading-relaxed [text-wrap:pretty]" style={{ color: "var(--text-mute)" }}>
          {copy.body}
        </p>
      </div>
      {mode === "login" && sessionExpired && (
        <p role="status" className="text-sm leading-relaxed [text-wrap:pretty]" style={{ color: "var(--text-mute)" }}>
          Your session expired. Sign in again to pick up where you left off.
        </p>
      )}
      {mode === "bootstrap" && (
        <PasswordField
          label="API token"
          value={apiToken}
          onChange={setApiToken}
          autoComplete="off"
          error={fieldErrors.apiToken}
          inputRef={apiTokenRef}
          maxLength={null}
          // eslint-disable-next-line jsx-a11y/no-autofocus -- the first-run admin's only unknown is the token, so focus it
          autoFocus
          required
          hint={
            <>
              It's <code className="font-mono">API_TOKEN</code> in the <code className="font-mono">.env</code> file
              next to your <code className="font-mono">docker-compose.yml</code>.{" "}
              <a href={SETUP_GUIDE_URL} target="_blank" rel="noreferrer" className="font-medium text-accent-text underline">
                Setup guide
              </a>
            </>
          }
        />
      )}
      <TextField
        label="Username"
        autoFocus={mode !== "bootstrap"}
        type="text"
        value={username}
        onChange={setUsername}
        autoComplete="username"
        autoCapitalize="none"
        spellCheck={false}
        // The server stores names in lower case and caps them at 32 characters.
        maxLength={creating ? 32 : undefined}
        error={fieldErrors.username}
        inputRef={usernameRef}
        required
        hint={creating ? USERNAME_RULE : undefined}
      />
      <PasswordField
        label="Password"
        value={password}
        onChange={setPassword}
        autoComplete={creating ? "new-password" : "current-password"}
        error={fieldErrors.password}
        inputRef={passwordRef}
        newPassword={creating}
        required
      />
      {creating && (
        <PasswordField
          label="Confirm password"
          value={confirm}
          onChange={setConfirm}
          autoComplete="new-password"
          error={fieldErrors.confirm}
          inputRef={confirmRef}
          required
        />
      )}
      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>
      )}
      {lockedUntil !== null && <SignInLockout key={lockedUntil} until={lockedUntil} onExpired={clearLockout} />}
      <button type="submit" disabled={submitting || lockedUntil !== null} className="btn-primary btn-lg w-full">
        {submitting ? <><DotSpinner size={16} /> Working…</> : <>{copy.submit} <ArrowRight size={16} /></>}
      </button>
      {mode === "register" && onSwitchMode && (
        <button type="button" onClick={() => switchMode("login")} className="btn-secondary btn-lg w-full">
          Already have an account? Sign in
        </button>
      )}
      {mode === "login" && inviteCode && onSwitchMode && (
        <button type="button" onClick={() => switchMode("register")} className="btn-secondary btn-lg w-full">
          Use invite
        </button>
      )}
      {mode === "login" && ssoProvider && <SsoSignInButton providerName={ssoProvider} />}
      {/* Behind a disclosure: the admin's recovery guide is for one person,
          and every friend signing in would otherwise read it. */}
      {mode === "login" && (
        <details className="text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>
          <summary className="tap-target inline-flex min-h-11 cursor-pointer items-center rounded underline underline-offset-2 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus">
            Forgot password?
          </summary>
          <p className="[text-wrap:pretty]">
            Ask whoever invited you to set a temporary one. Running this Fetch yourself?{" "}
            <CopyableCommand
              command={`docker compose exec api fetch reset-password ${username.trim() || "<username>"}`}
            />{" "}
            on the server prints a temporary password for the next sign-in. The{" "}
            <a href={RECOVERY_GUIDE_URL} target="_blank" rel="noreferrer" className="font-medium text-accent-text underline">
              recovery guide
            </a>{" "}
            covers what it does.
          </p>
        </details>
      )}
    </form>
  );
}

/**
 * After signing in with a password someone else chose — a temporary one from
 * the admin, or one reset on the server — the account picks its own before
 * going any further.
 *
 * The temporary password isn't asked for again, even after a reload: the
 * server takes the session's word for it, as nothing but that password could
 * have signed it in (#1143). Someone who wants out signs out instead.
 */
function NewPasswordStep({
  account,
  currentPassword,
  onDone,
  onSignOut,
}: {
  account: Account;
  /** The temporary password just typed, or null after a reload; only used to refuse it as the new one. */
  currentPassword: string | null;
  onDone: (account: Account) => void;
  onSignOut: () => Promise<void>;
}) {
  const [password, setPassword] = useState("");
  const [confirm, setConfirm] = useState("");
  const [errors, setErrors] = useState<{ password?: string | undefined; confirm?: string | undefined }>({});
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [signingOut, setSigningOut] = useState(false);

  const signOut = async () => {
    setSigningOut(true);
    try {
      await onSignOut();
    } finally {
      setSigningOut(false);
    }
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const next = {
      password: newPasswordProblem(password) ?? (password === currentPassword ? "Choose a different password." : undefined),
      confirm: !confirm ? "Enter the password again." : confirm !== password ? "The passwords don't match." : undefined,
    };
    setErrors(next);
    if (next.password || next.confirm) return;
    setSaving(true);
    setError(null);
    try {
      await api.changePassword(currentPassword ?? "", password);
      onDone({ ...account, mustChangePassword: false });
    } catch (err) {
      setError(userMessage(err, "Could not change the password."));
    } finally {
      setSaving(false);
    }
  };

  return (
    <form onSubmit={submit} noValidate className="space-y-4">
      <div>
        <h1 className={SECTION_TITLE}>Choose a new password</h1>
        <p className="mt-1 text-sm leading-relaxed" style={{ color: "var(--text-mute)" }}>
          You signed in as <strong>{account.username}</strong> with a temporary password. Choose your own to continue.
        </p>
      </div>
      <PasswordField
        label="New password"
        value={password}
        onChange={setPassword}
        autoComplete="new-password"
        error={errors.password}
        newPassword
        autoFocus
        required
      />
      <PasswordField
        label="Confirm new password"
        value={confirm}
        onChange={setConfirm}
        autoComplete="new-password"
        error={errors.confirm}
        required
      />
      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>
      )}
      <button type="submit" disabled={saving || signingOut} className="btn-primary btn-lg w-full">
        {saving ? <><DotSpinner size={16} /> Saving…</> : <>Save and continue <ArrowRight size={16} /></>}
      </button>
      {/* The way out: signed in as the wrong person, or not ready to choose. */}
      <button type="button" onClick={() => void signOut()} disabled={saving || signingOut} className="btn-secondary btn-lg w-full">
        {signingOut ? <><DotSpinner size={16} /> Signing out…</> : "Sign out"}
      </button>
    </form>
  );
}

/** Shown when stepping back to the account step after it has been completed. */
function SignedInStep({ account, onContinue }: { account: Account; onContinue: () => void }) {
  return (
    <div className="space-y-4">
      <div>
        <h1 className={SECTION_TITLE}>Signed in</h1>
        <p className="mt-1 text-sm leading-relaxed" style={{ color: "var(--text-mute)" }}>
          You're signed in as <strong>{account.username}</strong>.
        </p>
      </div>
      <button type="button" onClick={onContinue} className="btn-primary btn-lg w-full">
        Continue <ArrowRight size={16} />
      </button>
    </div>
  );
}

/** A step's heading and the line under it. */
function StepHeading({ title, children }: { title: string; children: ReactNode }) {
  return (
    <div>
      <h1 className={SECTION_TITLE}>{title}</h1>
      <p className="mt-1 text-sm leading-relaxed" style={{ color: "var(--text-mute)" }}>
        {children}
      </p>
    </div>
  );
}

/**
 * Who is watching: the first profile's name and picture.
 *
 * The server makes that profile when it makes the account — "Default"
 * (initials "DE") for the first run, the username for an invited one — and
 * nobody was ever asked their name; it was the first thing on the profile
 * picker after setup. This renames it, and opens it, so setup ends on the
 * Shelf rather than on a picker of one. For an invited account this step is
 * the whole setup: there is no account step behind it to go back to (#1141).
 * An install that already has several profiles (from before accounts) keeps
 * them as they are and picks one after setup.
 */
function ProfileStep({
  suggestedName,
  onContinue,
  onBack,
}: {
  suggestedName: string;
  onContinue: () => void;
  /** Absent when no account step is behind this one — an invited account (#1141). */
  onBack?: (() => void) | null;
}) {
  const [profiles, setProfiles] = useState<Profile[] | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [name, setName] = useState("");
  const [look, setLook] = useState<AvatarChoice>({ avatarColorHex: null, avatarId: null });
  const [nameError, setNameError] = useState<string | undefined>(undefined);
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let cancelled = false;
    api.getProfiles().then(
      ({ profiles: list }) => {
        if (cancelled) return;
        setProfiles(list);
        const first = list[0];
        if (first) {
          setName(first.name === "Default" ? suggestedName : first.name);
          setLook({ avatarColorHex: first.avatarColorHex ?? null, avatarId: first.avatarId ?? null });
        }
      },
      (err: unknown) => {
        if (!cancelled) setLoadError(userMessage(err, "Could not load the profile."));
      }
    );
    return () => {
      cancelled = true;
    };
  }, [suggestedName, attempt]);

  const target = profiles?.length === 1 ? profiles[0] : undefined;

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!target) return;
    if (!name.trim()) {
      setNameError("Enter a name for this profile.");
      return;
    }
    setNameError(undefined);
    setSaving(true);
    setError(null);
    try {
      const { profile } = await api.updateProfile(target.id, {
        name: name.trim(),
        avatarId: look.avatarId,
        avatarColorHex: look.avatarColorHex,
      });
      // Opened here, so the rest of setup (a Trakt sign-in is the profile's)
      // and the first screen after it belong to this profile.
      const verified = await api.verifyProfile(profile.id);
      runtimeConfig.setProfileId(verified.id);
      onContinue();
    } catch (err) {
      setError(userMessage(err, "Could not save the profile."));
    } finally {
      setSaving(false);
    }
  };

  if (loadError) {
    return (
      <div className="space-y-4">
        <StepHeading title="Who's watching?">Your profile holds your history, lists and ratings.</StepHeading>
        <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {loadError}</p>
        <button type="button" onClick={() => { setLoadError(null); setAttempt((n) => n + 1); }} className="btn-secondary btn-lg w-full">
          Try again
        </button>
        <button type="button" onClick={onContinue} className="btn-secondary btn-lg w-full">
          Skip for now <ArrowRight size={16} />
        </button>
      </div>
    );
  }

  if (!profiles) {
    return (
      <p className="flex items-center justify-center gap-2 text-sm" style={{ color: "var(--text-mute)" }}>
        <DotSpinner size={16} /> Loading…
      </p>
    );
  }

  // A profile that already has a PIN (one adopted from before accounts) can't
  // be edited without it, and setup has no business asking for it: it is
  // picked, PIN and all, on the profile picker after setup.
  if (target?.hasPin) {
    return (
      <div className="space-y-4">
        <StepHeading title="Who's watching?">
          Your profile, {target.name}, has a PIN. You&apos;ll enter it when setup is done, and can rename it in Settings
          → Profiles.
        </StepHeading>
        <button type="button" onClick={onContinue} className="btn-primary btn-lg w-full">
          Continue <ArrowRight size={16} />
        </button>
        {onBack && <BackButton onBack={onBack} />}
      </div>
    );
  }

  if (!target) {
    return (
      <div className="space-y-4">
        <StepHeading title="Who's watching?">
          This server already has {profiles.length} profiles. You&apos;ll pick yours when setup is done, and can
          rename any of them in Settings → Profiles.
        </StepHeading>
        <button type="button" onClick={onContinue} className="btn-primary btn-lg w-full">
          Continue <ArrowRight size={16} />
        </button>
        {onBack && <BackButton onBack={onBack} />}
      </div>
    );
  }

  return (
    <form onSubmit={submit} noValidate className="space-y-4">
      <StepHeading title="Who's watching?">
        Your profile holds your history, lists and ratings, here and on the TV. Others in the house can add their own
        later.
      </StepHeading>
      <TextField
        label="Your name"
        type="text"
        value={name}
        onChange={setName}
        autoComplete="nickname"
        maxLength={40}
        error={nameError}
        autoFocus
        required
      />
      <AvatarPicker value={look} onChange={setLook} />
      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>
      )}
      <button type="submit" disabled={saving} className="btn-primary btn-lg w-full">
        {saving ? <><DotSpinner size={16} /> Saving…</> : <>Continue <ArrowRight size={16} /></>}
      </button>
      {onBack && <BackButton onBack={onBack} />}
    </form>
  );
}

/** What stops working without a TMDB key, said where someone decides to go on without one. */
const TMDB_MISSING_EFFECTS = [
  "No posters, backdrops or episode stills anywhere",
  "Search finds nothing",
  "Discover has no trending titles",
  "New titles arrive without cast, runtime or seasons",
];

/**
 * TMDB: required, with a way past it. The key is checked with TMDB when it is
 * saved; going on without one asks once, with what it costs, rather than
 * calling a near-requirement optional and then showing "needs a TMDB API key"
 * on four pages.
 */
function TmdbStep({
  onContinue,
  onBack,
}: {
  /** Whether a key is in place as the step is left. */
  onContinue: (tmdbConfigured: boolean) => void;
  onBack: () => void;
}) {
  const [status, setStatus] = useState<TmdbStatus | null>(null);
  const [confirmingSkip, setConfirmingSkip] = useState(false);
  const onStatus = useCallback((next: TmdbStatus) => {
    setStatus(next);
    if (next.configured) setConfirmingSkip(false);
  }, []);
  const configured = status?.configured === true;

  return (
    <div className="space-y-4">
      <StepHeading title="Artwork and search">
        Fetch gets posters, search results and episode data from TMDB. Get a free API key at{" "}
        <a href={TMDB_API_KEY_URL} target="_blank" rel="noopener noreferrer" className="text-accent-text underline underline-offset-2 hover:decoration-2">
          themoviedb.org
        </a>{" "}
        — it is checked with TMDB when you save it.
      </StepHeading>

      <TmdbSettings onStatus={onStatus} embedded />

      {confirmingSkip && !configured && (
        <div role="alert" className="space-y-2 rounded-xl border p-4" style={{ borderColor: "var(--border-strong)", background: "var(--surface)" }}>
          <p className="flex items-center gap-2 text-sm font-semibold" style={{ color: "var(--text)" }}>
            <AlertTriangle size={16} className="text-warning" /> Without a key:
          </p>
          <ul className="list-disc space-y-0.5 pl-6 text-sm" style={{ color: "var(--text-dim)" }}>
            {TMDB_MISSING_EFFECTS.map((effect) => <li key={effect}>{effect}</li>)}
          </ul>
          <p className="text-sm" style={{ color: "var(--text-dim)" }}>You can add one later in Settings → TMDB.</p>
        </div>
      )}

      {configured ? (
        <button type="button" onClick={() => onContinue(true)} className="btn-primary btn-lg w-full">
          Continue <ArrowRight size={16} />
        </button>
      ) : confirmingSkip ? (
        <button type="button" onClick={() => onContinue(false)} className="btn-secondary btn-lg w-full">
          Go on without artwork <ArrowRight size={16} />
        </button>
      ) : (
        <button type="button" onClick={() => setConfirmingSkip(true)} disabled={status === null} className="btn-secondary btn-lg w-full">
          Skip for now
        </button>
      )}
      <BackButton onBack={onBack} />
    </div>
  );
}

type HistorySource = { id: string; name: string; blurb: string; icon: ReactNode; content: ReactNode };

/**
 * Which history sources this server can offer: each one's sign-in needs the
 * server's own client id (Trakt, Simkl, MDBList), and the media servers come
 * from the list it supports. One that can't be offered isn't shown, rather
 * than shown with a Connect button that cannot work.
 */
async function availableHistorySources(): Promise<{ available: string[]; failed: boolean }> {
  // A check that fails is "we could not ask", not "not offered": it is
  // reported as such, with a retry, rather than quietly dropping the source.
  let failed = false;
  const ask = <T,>(read: () => Promise<T>) =>
    Promise.resolve()
      .then(read)
      .catch(() => {
        failed = true;
        return null;
      });
  const [trakt, simkl, mdblist, media] = await Promise.all([
    ask(() => api.getTraktStatus()),
    ask(() => api.getSimklStatus()),
    ask(() => api.getMdbListStatus()),
    ask(() => api.getMediaServers()),
  ]);
  const available: string[] = [];
  if (media && media.providers.length > 0) available.push("media-servers");
  if (trakt?.configured) available.push("trakt");
  if (simkl?.configured) available.push("simkl");
  if (mdblist?.configured) available.push("mdblist");
  return { available, failed };
}

const HISTORY_SOURCES: HistorySource[] = [
  { id: "media-servers", name: "Plex, Jellyfin or Emby", blurb: "What you watch there is marked watched here, with resume points.", icon: <Server size={18} />, content: <MediaServersSettings /> },
  { id: "trakt", name: "Trakt", blurb: "Your history, watchlist and ratings, kept in sync both ways.", icon: <LinkIcon size={18} />, content: <TraktSettings /> },
  { id: "simkl", name: "Simkl", blurb: "Your watched history and plan-to-watch list.", icon: <ListChecks size={18} />, content: <SimklSettings /> },
  { id: "mdblist", name: "MDBList", blurb: "Your watched history and watchlist.", icon: <ListChecks size={18} />, content: <MdbListSettings /> },
];

/** "Bring your history": every source this server supports, each opening in place. */
function HistoryStep({ onContinue, onBack }: { onContinue: () => void; onBack: () => void }) {
  // #1159: on an install with several profiles, or a single profile with a
  // PIN, the profile step opens no profile. Every check below is per profile,
  // so the server would answer 400 "x-profile-id header is required" (or 401)
  // and the step would sit on "Couldn't check every source" forever. With no
  // profile open there is nothing to check; the sources are connected after a
  // profile is picked.
  const profileId = runtimeConfig.getProfileId();

  const [available, setAvailable] = useState<string[] | null>(null);
  const [checkFailed, setCheckFailed] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const [open, setOpen] = useState<string | null>(null);

  useEffect(() => {
    if (!profileId) return;
    let cancelled = false;
    void availableHistorySources().then((result) => {
      if (cancelled) return;
      setAvailable(result.available);
      setCheckFailed(result.failed);
    });
    return () => {
      cancelled = true;
    };
  }, [attempt, profileId]);

  const retry = () => {
    setAvailable(null);
    setCheckFailed(false);
    setAttempt((n) => n + 1);
  };

  const sources = HISTORY_SOURCES.filter((source) => available?.includes(source.id));

  if (!profileId) {
    return (
      <div className="space-y-4">
        <StepHeading title="Bring your history">
          Connect where you already keep track, and what you&apos;ve watched fills in on its own. You can add more later
          in Settings.
        </StepHeading>
        <p className="text-sm" style={{ color: "var(--text-dim)" }}>
          History is kept per profile. You&apos;ll pick your profile when setup is done; then connect Trakt, Simkl,
          MDBList or a media server from Settings.
        </p>
        <button type="button" onClick={onContinue} className="btn-primary btn-lg w-full">
          Continue <ArrowRight size={16} />
        </button>
        <BackButton onBack={onBack} />
      </div>
    );
  }

  return (
    <div className="space-y-4">
      <StepHeading title="Bring your history">
        Connect where you already keep track, and what you&apos;ve watched fills in on its own. You can add more later
        in Settings.
      </StepHeading>

      {available === null ? (
        <p className="flex items-center gap-2 text-sm" style={{ color: "var(--text-mute)" }}>
          <DotSpinner size={16} /> Checking what this server offers…
        </p>
      ) : sources.length === 0 && !checkFailed ? (
        <p className="text-sm" style={{ color: "var(--text-dim)" }}>
          This server isn&apos;t set up for any history sources yet. You can add titles yourself from Search.
        </p>
      ) : sources.length === 0 ? null : (
        <ul className="space-y-2">
          {sources.map((source) => {
            const expanded = open === source.id;
            const panelId = `history-source-${source.id}`;
            return (
              <li key={source.id} className="rounded-xl border" style={{ borderColor: "var(--border)", background: "var(--surface)" }}>
                <button
                  type="button"
                  onClick={() => setOpen(expanded ? null : source.id)}
                  aria-expanded={expanded}
                  aria-controls={panelId}
                  className="flex w-full items-center gap-3 rounded-xl p-3 text-left focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
                >
                  <span className="flex h-9 w-9 flex-none items-center justify-center rounded-lg" style={{ background: "var(--surface-strong)", color: "var(--text-mute)" }}>
                    {source.icon}
                  </span>
                  <span className="min-w-0 flex-1">
                    <span className="block text-sm font-semibold" style={{ color: "var(--text)" }}>{source.name}</span>
                    <span className="block text-xs leading-snug" style={{ color: "var(--text-mute)" }}>{source.blurb}</span>
                  </span>
                  <ChevronDown size={16} className={`flex-none transition-transform ${expanded ? "rotate-180" : ""}`} style={{ color: "var(--text-mute)" }} />
                </button>
                {expanded && (
                  <div id={panelId} className="border-t p-4" style={{ borderColor: "var(--border)" }}>
                    {source.content}
                  </div>
                )}
              </li>
            );
          })}
        </ul>
      )}

      {available !== null && checkFailed && (
        <div role="alert" className="flex flex-wrap items-center gap-x-3 gap-y-2 text-sm text-danger">
          <span className="flex items-center gap-2"><AlertCircle size={16} /> Couldn&apos;t check every source with the server.</span>
          <button type="button" onClick={retry} className="btn-secondary btn-sm">Try again</button>
        </div>
      )}

      {/* #1139: file and Stremio imports live under Settings → Data, and the
          addon under Settings → Addon; none of them was offered here. They open
          in a new tab so the wizard keeps its place. */}
      <div className="rounded-xl border p-4" style={{ borderColor: "var(--border)", background: "var(--surface)" }}>
        <p className="text-sm font-semibold" style={{ color: "var(--text)" }}>Or import</p>
        <p className="mt-1.5 text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>
          <a href="/settings?section=data" target="_blank" rel="noopener noreferrer" className="text-accent-text underline underline-offset-2 hover:decoration-2">
            Import a file (Letterboxd, IMDb, Simkl export, Fetch backup)
          </a>{" "}
          or{" "}
          <a href="/settings?section=data" target="_blank" rel="noopener noreferrer" className="text-accent-text underline underline-offset-2 hover:decoration-2">
            Import from your Stremio account
          </a>
          . The{" "}
          <a href="/settings?section=addon" target="_blank" rel="noopener noreferrer" className="text-accent-text underline underline-offset-2 hover:decoration-2">
            Stremio addon
          </a>{" "}
          adds history as you watch.
        </p>
      </div>

      <button type="button" onClick={onContinue} className="btn-primary btn-lg w-full">
        Continue <ArrowRight size={16} />
      </button>
      <BackButton onBack={onBack} />
    </div>
  );
}

/**
 * "Have a Fetch TV?": the pairing box, skippable. Once one is paired, the rest
 * of its setup (sources, keys, look) is offered as the TV page's guided flow.
 */
function TvStep({ onContinue, onBack, onSetUpTv }: { onContinue: () => void; onBack: () => void; onSetUpTv: () => void }) {
  // Keyed by a number of their own, not by name: two TVs both called "Living
  // room" collided as React keys (#1162). The device itself has no id to key
  // by yet: confirming a code only names it, and the TV makes its device when
  // it next asks.
  const [paired, setPaired] = useState<{ key: number; name: string }[]>([]);
  const nextKey = useRef(0);

  return (
    <div className="space-y-4">
      <StepHeading title="Have a Fetch TV? Sign it in">
        On the TV, open <strong>Settings → Account → Fetch website</strong>. It shows a code: type it here, or scan its
        QR code with your phone.
      </StepHeading>

      {paired.length > 0 && (
        <ul className="space-y-1" aria-label="TVs signed in">
          {paired.map(({ key, name }) => (
            <li key={key} className="flex items-center gap-2 text-sm" style={{ color: "var(--text)" }}>
              <CheckCircle2 size={16} className="text-success" /> {name} is signed in.
            </li>
          ))}
        </ul>
      )}

      <div className="flex items-start gap-3">
        <Tv size={20} className="mt-1.5 flex-none" style={{ color: "var(--text-mute)" }} aria-hidden="true" />
        <div className="min-w-0 flex-1">
          <PairingCodeForm
            onPaired={(name) => {
              const key = nextKey.current++;
              setPaired((prev) => [...prev, { key, name }]);
            }}
          />
        </div>
      </div>

      {/* #1139: the step assumed a TV that already had Fetch on it and never
          said where the app comes from. */}
      <p className="text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>
        Don&apos;t have Fetch on your TV yet?{" "}
        <a href={TV_APP_INSTALL_URL} target="_blank" rel="noopener noreferrer" className="text-accent-text underline underline-offset-2 hover:decoration-2">
          Get the TV app
        </a>
        .
      </p>

      <button type="button" onClick={onContinue} className={`${paired.length > 0 ? "btn-primary" : "btn-secondary"} btn-lg w-full`}>
        {paired.length > 0 ? <>Continue <ArrowRight size={16} /></> : "Skip, I'll do it later"}
      </button>
      {paired.length > 0 && (
        <button type="button" onClick={onSetUpTv} className="btn-secondary btn-lg w-full">
          Set up its sources and look
        </button>
      )}
      <BackButton onBack={onBack} />
    </div>
  );
}

function DoneStep({ tmdbConfigured, onFinish, onBack }: { tmdbConfigured: boolean; onFinish: () => void; onBack: () => void }) {
  return (
    <div className="space-y-4 text-center">
      <div className="mx-auto flex h-14 w-14 items-center justify-center rounded-full bg-success/15 ring-1 ring-success/20">
        <Check className="h-7 w-7 text-success" />
      </div>
      <div>
        <h1 className={SECTION_TITLE}>You're all set</h1>
        <p className="mt-1 text-sm leading-relaxed" style={{ color: "var(--text-mute)" }}>
          {/* Only promises the trending starter when it can appear: it needs
              a TMDB key, and only shows on a Shelf with nothing on it yet. */}
          {tmdbConfigured
            ? "If your shelf is still empty, it may open on what's trending this week, for you to pick from. "
            : "Your shelf fills in from Search and the sources you connected. Add a TMDB key in Settings for artwork and search. "}
          The TV reads the same lists, and the TV page is where you manage it.
        </p>
      </div>
      <button
        type="button"
        onClick={onFinish}
        className="btn-primary btn-lg w-full"
      >
        Open my shelf
      </button>
      <BackButton onBack={onBack} />
    </div>
  );
}

/** Where "set up the TV's sources and look" lands once the wizard is done: the guided TV setup, past pairing. */
export const TV_SETUP_AFTER_WIZARD = "/tv/setup?step=sources";

/** `onComplete` is told where to go next when that isn't the Shelf. */
export function SetupWizard({
  onComplete: onCompleteProp,
  reason = null,
}: {
  onComplete: (next?: string) => void;
  /**
   * Why the wizard opened, when it was not the browser's own first run:
   * `App` sets it when a 401 ended a live session (#1142), and the sign-in
   * card says so instead of opening bare.
   */
  reason?: "expired" | null;
}) {
  // A shared list's "Copy to my Fetch" that needed a sign-in first goes on
  // to the copy (#1258), unless the wizard names somewhere else.
  const onComplete = useCallback(
    (next?: string) => onCompleteProp(next ?? afterSignIn()),
    [onCompleteProp]
  );
  // Noted in this tab, which may not be the one the link was clicked in.
  useState(rememberSharedCopyFromAddress);
  const [inviteCode] = useState(() => inviteCodeFromPath(window.location.pathname));
  // A first run left part-way (a reload, a crash, a closed tab, "Finish
  // later") picks up at the step it reached rather than being lost (#979).
  const [resumedFrom] = useState(() => (inviteCode ? null : (readSetupProgress()?.step ?? null)));
  const [step, setStep] = useState<Step>(() => resumedFrom ?? "account");
  // Which account form to show: from the link for an invite, otherwise from
  // whether the server has an admin yet.
  const [mode, setMode] = useState<AccountMode | null>(inviteCode ? "register" : null);
  const [statusError, setStatusError] = useState<string | null>(null);
  const [account, setAccount] = useState<Account | null>(null);
  // The temporary password just used to sign in, while a new one is chosen.
  const [temporaryPassword, setTemporaryPassword] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [tmdbConfigured, setTmdbConfigured] = useState(false);
  const [ssoProvider, setSsoProvider] = useState<string | null>(null);
  // Back from the single sign-on provider without a session: a code to ask
  // for, or why it didn't work. Read once, and taken out of the address.
  const [ssoOutcome] = useState(() => (inviteCode ? null : takeSsoOutcome(["totp", "error"])));

  // A session that is still waiting on a new password (the page was reloaded
  // after signing in with a temporary one) goes straight back to that step.
  // A resumed run needs the account too: the profile step suggests its name,
  // and going back to the account step shows who is signed in.
  // A resumed run waits for the account before showing its step: the profile
  // step suggests its name, and an answer arriving later would replace a name
  // already being typed.
  // Any session waits, not only a resumed run: one still owing a new password
  // otherwise showed the sign-in form until the answer came back (#1143).
  const [accountReady, setAccountReady] = useState(() => Boolean(inviteCode) || !runtimeConfig.hasSession());
  useEffect(() => {
    if (inviteCode || !runtimeConfig.hasSession()) return;
    let cancelled = false;
    api.getMe().then(
      (me) => {
        if (cancelled) return;
        setAccountReady(true);
        if (!me.account) return;
        if (me.account.mustChangePassword) {
          setAccount(me.account);
          setTemporaryPassword("");
          setStep("account");
        } else if (resumedFrom) {
          setAccount(me.account);
        }
      },
      () => {
        if (!cancelled) setAccountReady(true);
      }
    );
    return () => {
      cancelled = true;
    };
  }, [inviteCode, resumedFrom]);

  // Resumed past the key step: the closing words depend on whether a key is in.
  useEffect(() => {
    if (!resumedFrom || resumedFrom === "profile" || resumedFrom === "tmdb") return;
    let cancelled = false;
    api.getTmdbStatus().then(
      (status) => {
        if (!cancelled) setTmdbConfigured(status.configured);
      },
      () => {}
    );
    return () => {
      cancelled = true;
    };
  }, [resumedFrom]);

  // A resumed run shows the server's keys and TV pairing, which a kids profile
  // is kept from (`KidsGate`): on one, or on a profile that can't be read, the
  // wizard stands down and the run waits for a grown-up's profile.
  const [resumeChecked, setResumeChecked] = useState(() => !resumedFrom || !runtimeConfig.getProfileId());
  useEffect(() => {
    if (resumeChecked || !resumedFrom) return;
    const profileId = runtimeConfig.getProfileId();
    let cancelled = false;
    const standDown = () => {
      writeSetupProgress({ step: resumedFrom, dismissed: true });
      onComplete();
    };
    api.getProfiles().then(
      ({ profiles }) => {
        if (cancelled) return;
        const current = profiles.find((p) => p.id === profileId);
        if (!current || current.parental?.isKidsProfile === true) standDown();
        else setResumeChecked(true);
      },
      () => {
        if (!cancelled) standDown();
      }
    );
    return () => {
      cancelled = true;
    };
  }, [resumeChecked, resumedFrom, onComplete]);

  // Only the admin's first run has steps past the account; each one reached is
  // written down, so a reload comes back to it.
  const firstRun = mode === "bootstrap" || resumedFrom !== null;
  // The run belongs to the session that started it: once another tab signs
  // out or in as someone else, this wizard stops writing it down.
  const runSession = useRef<string | null>(resumedFrom ? runtimeConfig.getSessionId() : null);
  const saveProgress = useCallback((progress: { step: Exclude<Step, "account">; dismissed: boolean }) => {
    const session = runtimeConfig.getSessionId();
    if (!session) return;
    runSession.current ??= session;
    if (session !== runSession.current) return;
    writeSetupProgress(progress);
  }, []);
  useEffect(() => {
    if (!firstRun || step === "account" || !resumeChecked) return;
    saveProgress({ step, dismissed: false });
  }, [firstRun, step, resumeChecked, saveProgress]);

  useEffect(() => {
    if (inviteCode) return;
    let cancelled = false;
    api
      .getAuthStatus()
      .then((status) => {
        if (cancelled) return;
        setSsoProvider(status.sso?.providerName ?? null);
        setMode(status.setupRequired ? "bootstrap" : "login");
      })
      .catch((err: unknown) => {
        if (!cancelled) setStatusError(userMessage(err, "Could not reach the Fetch server."));
      });
    return () => {
      cancelled = true;
    };
  }, [inviteCode, attempt]);

  const finish = () => {
    clearSetupProgress();
    // Leaving an invite link for the app's own routes is App's job (through
    // the router, which a history.replaceState here would leave behind).
    onComplete();
  };

  const signedIn = (next: Account, password?: string) => {
    setAccount(next);
    if (next.mustChangePassword && password) {
      setTemporaryPassword(password);
      return;
    }
    setTemporaryPassword(null);
    // Only the admin's first run goes on to the server's integrations; an
    // invited account has the profile the invite made to name first (#1141);
    // anyone signing in to an install that is already set up goes straight in.
    if (mode === "bootstrap" || mode === "register") setStep("profile");
    // A resumed first run that had to change its password first goes back to
    // the step it was on, rather than ending setup.
    else if (resumedFrom) setStep(resumedFrom);
    else finish();
  };

  // Signing out of the new-password step goes back to the sign-in form. The
  // session is forgotten here whatever the server says (`api.logout`).
  const signOut = async () => {
    try {
      await api.logout();
    } catch {
      // Signed out on this device regardless.
    }
    setAccount(null);
    setTemporaryPassword(null);
    setStep("account");
  };

  // Every step past the first is reachable in both directions: a sign-in
  // started by mistake was otherwise only undoable from Settings.
  const goBack = () => setStep((current) => previousStep(current) ?? current);

  // Putting the rest off keeps the step, marked so the wizard stays closed on
  // the next load; the Shelf offers it back.
  const finishLater =
    firstRun && step !== "account" && step !== "done"
      ? () => {
          saveProgress({ step, dismissed: true });
          onComplete();
        }
      : undefined;

  if (!resumeChecked || !accountReady) {
    return (
      <WizardShell step={step} showProgress={false}>
        <p className="flex items-center justify-center gap-2 text-sm" style={{ color: "var(--text-mute)" }}>
          <DotSpinner size={16} /> Connecting…
        </p>
      </WizardShell>
    );
  }

  return (
    <WizardShell step={step} showProgress={firstRun} onFinishLater={finishLater}>
      {step === "account" && account && temporaryPassword !== null && (
        <NewPasswordStep
          account={account}
          currentPassword={temporaryPassword || null}
          onDone={(next) => signedIn(next)}
          onSignOut={signOut}
        />
      )}
      {step === "account" && account && temporaryPassword === null && (
        <SignedInStep account={account} onContinue={() => setStep("profile")} />
      )}
      {step === "account" && !account && mode && (
        <AccountStep
          mode={mode}
          inviteCode={inviteCode}
          onSignedIn={signedIn}
          // The two cards of an invite: joining, or signing in with the
          // account that is already there (#1141).
          onSwitchMode={inviteCode ? setMode : null}
          ssoProvider={ssoProvider}
          ssoOutcome={mode === "login" ? ssoOutcome : null}
          // A 401 that ended a live session, not a browser without one
          // (#1142): the sign-in card explains itself.
          sessionExpired={reason === "expired"}
        />
      )}
      {step === "account" && !account && !mode && (
        <div className="space-y-4">
          {statusError ? (
            <>
              <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {statusError}</p>
              <button
                type="button"
                onClick={() => {
                  setStatusError(null);
                  setAttempt((n) => n + 1);
                }}
                className="btn-secondary btn-lg w-full"
              >
                Try again
              </button>
            </>
          ) : (
            <p className="flex items-center justify-center gap-2 text-sm" style={{ color: "var(--text-mute)" }}>
              <DotSpinner size={16} /> Connecting…
            </p>
          )}
        </div>
      )}
      {step === "profile" && (
        <ProfileStep
          suggestedName={account?.username ?? ""}
          // An invited account ends here: the server's integrations behind it
          // are not its setup, and it has no account step to go back to (#1141).
          onContinue={mode === "register" ? finish : () => setStep("tmdb")}
          onBack={mode === "register" ? null : goBack}
        />
      )}
      {step === "tmdb" && (
        <TmdbStep
          onContinue={(configured) => {
            setTmdbConfigured(configured);
            setStep("history");
          }}
          onBack={goBack}
        />
      )}
      {step === "history" && <HistoryStep onContinue={() => setStep("tv")} onBack={goBack} />}
      {step === "tv" && (
        <TvStep onContinue={() => setStep("done")} onBack={goBack} onSetUpTv={() => {
            // Setup is finished, as from the last step: only the TV's own steps are left.
            clearSetupProgress();
            onComplete(TV_SETUP_AFTER_WIZARD);
          }}
        />
      )}
      {step === "done" && <DoneStep tmdbConfigured={tmdbConfigured} onFinish={finish} onBack={goBack} />}
    </WizardShell>
  );
}
