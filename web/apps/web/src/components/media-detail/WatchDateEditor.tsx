import { useEffect, useId, useRef, useState } from "react";
import type { WatchEvent } from "../../api";
import { useEscapeKey } from "../../hooks/useEscapeKey";
import { isoFromDateTimeLocal, toDateTimeLocalValue } from "./dateTimeLocal";

/** What a date edit sends: a new date, or "unknown" with the date left where it is. */
export type WatchDateChange = { watchedAt: string; dateUnknown: false } | { dateUnknown: true };

/** A client clock a little ahead of the server's is not a future date (the API allows the same). */
const FUTURE_GRACE_MS = 60_000;

/**
 * The small form behind "Edit date" (#1303), on History's rows and the title
 * panel's: a date and time, or "Date unknown". It checks what it can before
 * asking — a date that is there, not in the future — and leaves the request,
 * the toast and closing to the caller: it unmounts the form once a save went
 * through, and leaves it up, with what was entered, when one didn't.
 */
export function WatchDateEditor({
  event,
  label,
  onSave,
  onCancel,
}: {
  event: WatchEvent;
  /** What the watch is called, for the field's label. */
  label: string;
  onSave: (change: WatchDateChange) => Promise<void>;
  onCancel: () => void;
}) {
  const id = useId();
  const [value, setValue] = useState(() => toDateTimeLocalValue(new Date(event.watchedAt)));
  const [unknown, setUnknown] = useState(event.dateUnknown);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // Focus lands in the form it just opened, as the note editor's does.
  const fieldRef = useRef<HTMLInputElement>(null);
  useEffect(() => {
    fieldRef.current?.focus();
  }, []);
  // Escape closes this, not the panel or page under it: the newest layer wins.
  useEscapeKey(onCancel);

  const save = async () => {
    let change: WatchDateChange;
    if (unknown) {
      if (event.dateUnknown) return onCancel();
      change = { dateUnknown: true };
    } else {
      const iso = isoFromDateTimeLocal(value);
      if (!iso) return setError("Enter a date and time.");
      if (new Date(iso).getTime() > Date.now() + FUTURE_GRACE_MS) return setError("That's in the future.");
      if (!event.dateUnknown && iso === new Date(event.watchedAt).toISOString()) return onCancel();
      change = { watchedAt: iso, dateUnknown: false };
    }
    setError(null);
    setSaving(true);
    try {
      await onSave(change);
    } finally {
      setSaving(false);
    }
  };

  return (
    <div role="group" aria-label={`Date of ${label}`} className="flex flex-wrap items-end gap-2">
      <div className="min-w-[12rem] flex-1">
        <label className="sr-only" htmlFor={`${id}-date`}>
          When you watched {label}
        </label>
        <input
          id={`${id}-date`}
          ref={fieldRef}
          type="datetime-local"
          value={value}
          max={toDateTimeLocalValue(new Date())}
          disabled={unknown}
          onChange={(e) => {
            setValue(e.target.value);
            setError(null);
          }}
          className="h-9 w-full rounded-lg px-2.5 text-sm focus:outline-none focus:ring-2 focus:ring-focus disabled:opacity-50"
          style={{ border: "1px solid var(--border)", background: "var(--bg-0)", color: "var(--text)" }}
        />
      </div>
      <label className="flex h-9 items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
        <input
          type="checkbox"
          checked={unknown}
          onChange={(e) => {
            setUnknown(e.target.checked);
            setError(null);
          }}
          className="h-4 w-4 accent-accent-500"
        />
        Date unknown
      </label>
      <div className="flex gap-2">
        <button type="button" className="btn-secondary btn-sm" onClick={onCancel} disabled={saving}>
          Cancel
        </button>
        <button type="button" className="btn-primary btn-sm" onClick={() => void save()} disabled={saving}>
          {saving ? "Saving…" : "Save date"}
        </button>
      </div>
      {error && (
        <p role="alert" className="w-full text-xs text-danger">
          {error}
        </p>
      )}
    </div>
  );
}
