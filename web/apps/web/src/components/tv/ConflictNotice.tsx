import { AlertCircle } from "lucide-react";
import type { MergePrefer } from "./merge";

/**
 * What a save says when the same thing was changed here and on another device
 * since the page loaded. Nothing has been lost: the edits stay in the form, and
 * every edit that didn't collide goes through whichever side is picked.
 */
export function ConflictNotice({
  subject,
  labels,
  disabled,
  onResolve,
}: {
  /** "These settings were", "This layout was": what changed elsewhere. */
  subject: string;
  labels: string[];
  disabled?: boolean;
  onResolve: (prefer: MergePrefer) => void;
}) {
  return (
    <div
      role="alert"
      className="space-y-2 rounded-xl border px-3 py-2 text-sm"
      style={{ borderColor: "var(--border-strong)", color: "var(--text)" }}
    >
      <p className="flex items-start gap-2">
        <AlertCircle size={16} className="mt-0.5 flex-none text-danger" />
        <span>
          {subject} changed on another device since you opened this page, and some of the same things changed here. Nothing
          is saved yet, and your edits are still here. Pick which to keep for:
        </span>
      </p>
      <ul className="list-disc space-y-0.5 pl-9 text-xs" style={{ color: "var(--text-dim)" }}>
        {labels.map((label) => (
          <li key={label}>{label}</li>
        ))}
      </ul>
      <p className="text-xs" style={{ color: "var(--text-mute)" }}>
        Your other changes are saved either way.
      </p>
      <div className="flex flex-wrap gap-2">
        <button type="button" onClick={() => onResolve("mine")} disabled={disabled} className="btn-primary btn-sm disabled:opacity-50">
          Keep mine
        </button>
        <button type="button" onClick={() => onResolve("theirs")} disabled={disabled} className="btn-secondary btn-sm disabled:opacity-50">
          Take theirs
        </button>
      </div>
    </div>
  );
}
