import type { ReactNode } from "react";
import { AlertCircle, Check } from "lucide-react";
import { DotSpinner } from "../DotSpinner";

/**
 * Settings' one rule for saving (#1167): switches, checkboxes, selects and
 * orders save the moment they change; text and secrets (keys, URLs, names,
 * passwords) wait for their own Save button, since a half-typed value is not
 * one to send. Every section that saves on change says so with this line, and
 * reports the save the same way: saving, saved, or what went wrong.
 *
 * A status line, not a control. `aria-live` because the confirmation follows a
 * change made to another element, with no button of its own to announce it.
 */
export function AutoSaveStatus({
  saving,
  saved,
  error,
  idle = "Changes save automatically.",
  savedText = "Saved",
}: {
  saving: boolean;
  saved: boolean;
  error: string | null | undefined;
  /** What the line says before anything has changed. */
  idle?: ReactNode;
  /** What it says once a save lands, where the reader needs more than "Saved". */
  savedText?: ReactNode;
}) {
  return (
    <p className="flex min-h-5 items-center gap-2 text-xs" aria-live="polite" style={{ color: "var(--text-mute)" }}>
      {error ? (
        <span className="flex items-center gap-2 text-danger"><AlertCircle size={14} aria-hidden="true" /> {error}</span>
      ) : saving ? (
        <><DotSpinner size={14} /> Saving…</>
      ) : saved ? (
        <span className="flex items-center gap-2" style={{ color: "var(--status-ok)" }}><Check size={14} aria-hidden="true" /> {savedText}</span>
      ) : (
        idle
      )}
    </p>
  );
}
