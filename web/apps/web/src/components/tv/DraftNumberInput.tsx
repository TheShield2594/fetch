import { createContext, useContext, useEffect, useState } from "react";
import { inputClass, inputStyle } from "./reorder";

/**
 * Numbers typed but not yet applied (they apply on blur or Enter). A form that
 * provides this counts them as unsaved edits, so closing the tab mid-number
 * still asks first.
 */
export const PendingDraftsContext = createContext<((id: string, pending: boolean) => void) | null>(null);

/**
 * A number field that keeps what is being typed and only applies it on blur or
 * Enter. Applying every keystroke clamped "1" (on the way to "120") up to the
 * minimum and made a value below 1 impossible to type at all.
 */
export function DraftNumberInput({
  id,
  value,
  min,
  max,
  step,
  integer = false,
  allowEmpty = false,
  onCommit,
}: {
  id: string;
  value: number | null;
  min?: number;
  max?: number;
  step: number;
  integer?: boolean;
  /** Empty means "no value" (null) rather than "put the old one back". */
  allowEmpty?: boolean;
  onCommit: (value: number | null) => void;
}) {
  const [draft, setDraft] = useState<string | null>(null);
  const reportDraft = useContext(PendingDraftsContext);
  const pending = draft !== null && draft.trim() !== (value === null ? "" : String(value));
  useEffect(() => {
    reportDraft?.(id, pending);
  }, [reportDraft, id, pending]);
  useEffect(() => () => reportDraft?.(id, false), [reportDraft, id]);

  const commit = () => {
    if (draft === null) return;
    setDraft(null);
    const trimmed = draft.trim();
    if (trimmed === "") {
      if (allowEmpty) onCommit(null);
      return;
    }
    const parsed = Number(trimmed);
    if (!Number.isFinite(parsed)) return;
    let next = integer ? Math.round(parsed) : parsed;
    if (min !== undefined) next = Math.max(min, next);
    if (max !== undefined) next = Math.min(max, next);
    onCommit(next);
  };

  return (
    <input
      id={id}
      type="number"
      inputMode={integer ? "numeric" : "decimal"}
      min={min}
      max={max}
      step={step}
      value={draft ?? (value === null ? "" : String(value))}
      onChange={(e) => setDraft(e.target.value)}
      onBlur={commit}
      onKeyDown={(e) => {
        if (e.key === "Enter") commit();
      }}
      className={inputClass}
      style={inputStyle}
    />
  );
}
