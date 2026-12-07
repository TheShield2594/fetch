import { userMessage } from "../../utils/userMessage";
import { type FormEvent, useCallback, useEffect, useId, useRef, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, ArrowRight, Check, Copy } from "lucide-react";
import { type Account, api, ApiError } from "../../api";
import { SECTION_TITLE } from "../typography";
import { FIELD_LABEL_CLASS as LABEL_CLASS, FieldError, PASSWORD_INPUT_CLASS as INPUT_CLASS } from "../PasswordField";
import { formatCountdown, useCountdown } from "../../hooks/useCountdown";
import { useTransientFlag } from "../../hooks/useTransientFlag";
import { copyText } from "../../utils/copyText";

/*
 * The parts of signing in that both the setup wizard's sign-in card and the
 * public landing page use: the lockout countdown and the two-factor step.
 * Their own module so the landing page can sign someone in without loading
 * the whole first-run wizard.
 */

/** Where an admin who forgot their password is sent: the server-side reset. */
export const RECOVERY_GUIDE_URL =
  "https://github.com/TheShield2594/fetch/blob/main/web/docs/troubleshooting.md#forgotten-password-or-pin";

/**
 * A server command in the recovery advice (#1144): the command itself in the
 * app with a copy button, so nobody re-types it from the guide by hand. The
 * guide link stays for everything around it.
 */
export function CopyableCommand({ command }: { command: string }) {
  const [copied, setCopied] = useTransientFlag(3000);
  const [copyError, setCopyError] = useTransientFlag(3000);

  const copy = () => {
    copyText(command).then(() => setCopied(true)).catch(() => setCopyError(true));
  };

  return (
    <span className="inline-flex max-w-full flex-wrap items-center gap-1.5">
      <code className="font-mono">{command}</code>
      <button
        type="button"
        onClick={copy}
        aria-label={`Copy "${command}"`}
        className="tap-target inline-flex min-h-11 items-center rounded underline underline-offset-2 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
      >
        {copied ? <Check size={12} /> : <Copy size={12} />}
      </button>
      {copyError && <span role="alert">Couldn&apos;t copy. Select the command and copy it by hand.</span>}
    </span>
  );
}

/** When a sign-in failure is a lockout with a known wait, the moment it ends. */
export function lockoutEnd(err: unknown): number | null {
  return err instanceof ApiError && err.status === 429 && err.retryAfterSec ? Date.now() + err.retryAfterSec * 1000 : null;
}

/**
 * "Too many tries" with the time left, ticking, as the PIN prompt shows it, in
 * place of a fixed "try again later" (#1160). Renders nothing, and calls
 * `onExpired`, once the wait is over.
 */
export function SignInLockout({ until, onExpired }: { until: number; onExpired: () => void }) {
  const left = useCountdown(until);
  useEffect(() => {
    if (left === 0) onExpired();
  }, [left, onExpired]);
  if (left === 0) return null;
  return (
    <p role="status" className="flex items-center gap-2 text-sm text-danger">
      <AlertCircle size={16} aria-hidden="true" />
      <span>
        Too many tries. Try again in <Countdown seconds={left} />.
      </span>
    </p>
  );
}

/**
 * The second half of signing in with two-factor on: a code from the
 * authenticator app, or one of the recovery codes for a lost phone.
 */
export function SecondFactorStep({
  challenge,
  onSignedIn,
  onRestart,
}: {
  challenge: string;
  onSignedIn: (account: Account) => void;
  /** Back to the password, with why: the challenge expired, or the person chose to. */
  onRestart: (message: string | null) => void;
}) {
  const [useRecovery, setUseRecovery] = useState(false);
  const [value, setValue] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const id = useId();
  const [lockedUntil, setLockedUntil] = useState<number | null>(null);
  const clearLockout = useCallback(() => setLockedUntil(null), []);

  useEffect(() => {
    inputRef.current?.focus();
  }, [useRecovery]);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const entered = value.trim();
    if (!entered) {
      setError(useRecovery ? "Enter one of your recovery codes." : "Enter the 6-digit code from your authenticator app.");
      inputRef.current?.focus();
      return;
    }
    setSubmitting(true);
    setError(null);
    try {
      const account = await api.loginWithSecondFactor(
        challenge,
        useRecovery ? { recoveryCode: entered } : { code: entered }
      );
      onSignedIn(account);
    } catch (err) {
      if (err instanceof ApiError && err.code === "totp_challenge_invalid") {
        onRestart("Sign-in timed out. Enter your password again.");
        return;
      }
      const lockedOutUntil = lockoutEnd(err);
      if (lockedOutUntil !== null) {
        setLockedUntil(lockedOutUntil);
        setValue("");
        return;
      }
      setError(userMessage(err, "Could not reach the Fetch server."));
      setValue("");
      inputRef.current?.focus();
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <form onSubmit={submit} noValidate className="space-y-4">
      <div>
        <h1 className={SECTION_TITLE}>{useRecovery ? "Use a recovery code" : "Enter your code"}</h1>
        <p className="mt-1 text-sm leading-relaxed" style={{ color: "var(--text-mute)" }}>
          {useRecovery
            ? "Enter one of the recovery codes you saved when you turned on two-factor sign-in. Each works once."
            : "Open your authenticator app and enter the 6-digit code it shows for Fetch."}
        </p>
      </div>
      <div>
        <label htmlFor={id} className={LABEL_CLASS}>
          {useRecovery ? "Recovery code" : "Code"}
        </label>
        <input
          id={id}
          ref={inputRef}
          type="text"
          value={value}
          onChange={(e) => setValue(e.target.value)}
          inputMode={useRecovery ? "text" : "numeric"}
          autoComplete="one-time-code"
          autoCapitalize="none"
          spellCheck={false}
          maxLength={useRecovery ? 16 : 7}
          aria-invalid={error ? true : undefined}
          aria-describedby={error ? `${id}-error` : undefined}
          className={`mt-1.5 ${INPUT_CLASS} font-mono tracking-widest`}
        />
        <FieldError id={`${id}-error`} message={error ?? undefined} />
      </div>
      {lockedUntil !== null && <SignInLockout key={lockedUntil} until={lockedUntil} onExpired={clearLockout} />}
      <button type="submit" disabled={submitting || lockedUntil !== null} className="btn-primary btn-lg w-full">
        {submitting ? <><DotSpinner size={16} /> Checking…</> : <>Sign in <ArrowRight size={16} /></>}
      </button>
      <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
        <button
          type="button"
          onClick={() => {
            setUseRecovery((v) => !v);
            setValue("");
            setError(null);
          }}
          className="font-medium text-accent-text underline"
        >
          {useRecovery ? "Use a code from the app instead" : "Lost your phone? Use a recovery code"}
        </button>
        <button
          type="button"
          onClick={() => onRestart(null)}
          // A pending check that succeeds still signs this browser in, so it
          // can't be abandoned half-way.
          disabled={submitting}
          className="font-medium underline disabled:opacity-50"
          style={{ color: "var(--text-mute)" }}
        >
          Back
        </button>
      </div>
      {useRecovery && (
        <p className="text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>
          No recovery codes left? The admin can turn off two-factor sign-in for your account:{" "}
          <CopyableCommand command="docker compose exec api fetch reset-2fa <username>" />. If you are the admin, see the{" "}
          <a href={RECOVERY_GUIDE_URL} target="_blank" rel="noreferrer" className="font-medium text-accent-text underline">
            recovery guide
          </a>
          .
        </p>
      )}
    </form>
  );
}

/**
 * A lockout's time left, "4:59". The digits are tabular so the line doesn't
 * twitch as they tick; the colon isn't, because this face widens it too.
 */
export function Countdown({ seconds }: { seconds: number }) {
  const [minutes, rest] = formatCountdown(seconds).split(":");
  return (
    <span className="font-semibold">
      <span className="num">{minutes}</span>:<span className="num">{rest}</span>
    </span>
  );
}
