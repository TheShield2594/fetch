import { type FormEvent, useId, useState } from "react";
import { useNavigate, useSearchParams } from "react-router";
import { AlertCircle, ArrowRight } from "lucide-react";
import { ApiError } from "../api";
import { helpApi } from "../api/help";
import { DotSpinner } from "../components/DotSpinner";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { userMessage } from "../utils/userMessage";

/** The code is six letters and numbers; the TV shows it as `ABC-DEF`. */
export const HELP_CODE_LENGTH = 6;

/**
 * What a person types, the way the TV shows it: uppercased, with anything
 * that isn't a letter or a number dropped and the dash put back after the
 * third character. `abc def`, `ABC-DEF` and `abcdef` all read `ABC-DEF`.
 */
export function formatHelpCodeInput(raw: string): string {
  const clean = raw.toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, HELP_CODE_LENGTH);
  return clean.length > 3 ? `${clean.slice(0, 3)}-${clean.slice(3)}` : clean;
}

const typedLength = (code: string) => code.replace(/-/g, "").length;

/** How long a lockout lasts, rounded up so the wait it names is never too short. */
const waitFor = (seconds: number | undefined) => {
  if (!seconds || !Number.isFinite(seconds)) return "a few minutes";
  if (seconds <= 60) return "a minute";
  const minutes = Math.ceil(seconds / 60);
  return `${minutes} minutes`;
};

/** The sentence for a code the server turned down. */
export function joinErrorMessage(err: unknown): string {
  if (err instanceof ApiError) {
    if (err.status === 404) return "That code is wrong or has expired. Ask for the code on the TV again.";
    if (err.status === 429) return `Too many wrong codes. Wait ${waitFor(err.retryAfterSec)} and try again.`;
    if (err.status === 400) return "The code is six letters and numbers, like ABC-DEF.";
    if (err.status === 403 && err.code === "session_required") return "Sign in to the Fetch website to help.";
  }
  return userMessage(err, "Couldn't check the code. Try again in a moment.");
}

/**
 * `/help`: Ask a helper, the helper's side. Someone on a TV pressed Get help
 * and read out a short code; typing it here opens that TV's report and lets
 * the helper fix its profile from here, for the hour the TV allows.
 */
export function HelpPage() {
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const [code, setCode] = useState(() => formatHelpCodeInput(searchParams.get("code") ?? ""));
  const [joining, setJoining] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const inputId = useId();
  const hintId = useId();
  const errorId = useId();

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const typed = typedLength(code);
    if (typed !== HELP_CODE_LENGTH) {
      // Said, rather than a button that silently does nothing.
      setError(
        typed === 0
          ? "Type the code the TV shows."
          : `The code has ${HELP_CODE_LENGTH} letters and numbers; this has ${typed}.`
      );
      return;
    }
    setJoining(true);
    setError(null);
    try {
      const { session } = await helpApi.joinHelpSession(code);
      navigate(`/help/${encodeURIComponent(session.id)}`);
    } catch (err) {
      setError(joinErrorMessage(err));
      setJoining(false);
    }
  };

  return (
    <PageFrame className="space-y-6">
      <PageHeader title="Help someone's TV" className="" />
      <p className="max-w-prose text-sm leading-relaxed [text-wrap:pretty]" style={{ color: "var(--text-dim)" }}>
        On their TV, they open Settings › Check everything and choose <strong>Get help</strong>. It shows a short code. Type it here to
        see what the TV checked, and to fix its addons and settings from where you are. It ends when they press Stop
        on the TV, or after an hour.
      </p>
      <form onSubmit={submit} className="flex max-w-md flex-col gap-3" noValidate>
        <label htmlFor={inputId} className="text-sm font-semibold" style={{ color: "var(--text)" }}>
          Code on the TV
        </label>
        <input
          id={inputId}
          type="text"
          value={code}
          onChange={(event) => {
            setCode(formatHelpCodeInput(event.target.value));
            if (error) setError(null);
          }}
          placeholder="ABC-DEF"
          autoComplete="off"
          autoCapitalize="characters"
          autoCorrect="off"
          spellCheck={false}
          inputMode="text"
          aria-describedby={error ? `${hintId} ${errorId}` : hintId}
          aria-invalid={error ? true : undefined}
          className="num field-control h-16 w-full rounded-2xl border px-4 text-center text-3xl font-semibold tracking-[0.2em]"
          style={{ borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-1)" }}
        />
        <p id={hintId} className="text-xs" style={{ color: "var(--text-mute)" }}>
          Six letters and numbers. Spaces, dashes and small letters are fine.
        </p>
        {error && (
          <p id={errorId} role="alert" className="flex items-center gap-1.5 text-sm text-danger">
            <AlertCircle size={15} aria-hidden="true" /> {error}
          </p>
        )}
        <button type="submit" disabled={joining} className="btn-primary h-12 w-full text-base sm:w-auto">
          {joining ? <DotSpinner size={16} /> : <ArrowRight size={18} aria-hidden="true" />} Start helping
        </button>
      </form>
    </PageFrame>
  );
}
