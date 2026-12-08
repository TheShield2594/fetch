import { useEffect, useRef, useState } from "react";
import { api, type WatchEvent } from "../api";
import type { ShowToast } from "../hooks/useToast";
import { userMessage } from "../utils/userMessage";

/** The API's limit on a watch's note (`MAX_NOTE_LENGTH` in routes/watch.ts). */
export const WATCH_NOTE_MAX_LENGTH = 2_000;

/**
 * Writes, changes or clears the note on a watch that already exists — History's
 * rows and the title panel's history both open this one (#1305).
 *
 * A note is written when the watch is logged and was unreachable afterwards;
 * this writes through `PATCH /watch/:eventId` and hands `onSaved` the note the
 * server stored rather than the draft, so what's on screen is what was kept.
 * A failed save leaves the editor open with the draft intact, so it is a retry
 * rather than retyping. Saving an unchanged note just closes.
 */
export function WatchNoteEditor({
  event,
  onSaved,
  onClose,
  showToast,
  className = "px-3 pb-3",
}: {
  event: WatchEvent;
  onSaved: (note: string | null) => void;
  onClose: () => void;
  /** Passed in rather than taken from context: the title panel raises its toasts through a prop. */
  showToast: ShowToast;
  className?: string | undefined;
}) {
  const [draft, setDraft] = useState(event.note ?? "");
  const [saving, setSaving] = useState(false);
  // Focus lands in the field when the editor opens — the button that opened it
  // asked for exactly this, so it is not the surprise `autoFocus` guards against.
  const fieldRef = useRef<HTMLTextAreaElement>(null);
  useEffect(() => {
    fieldRef.current?.focus();
  }, []);

  const save = async () => {
    const note = draft.trim() || null;
    if (note === (event.note ?? null)) {
      onClose();
      return;
    }
    setSaving(true);
    try {
      const { watchEvent } = await api.updateWatchEvent(event.id, { note });
      onSaved(watchEvent.note ?? null);
      onClose();
      showToast(note ? "Note saved" : "Note removed", "success");
    } catch (err) {
      showToast(userMessage(err, "Failed to save note"), "error");
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className={className}>
      <label className="sr-only" htmlFor={`note-${event.id}`}>
        Note on {event.name || "this watch"}
      </label>
      <textarea
        id={`note-${event.id}`}
        ref={fieldRef}
        rows={2}
        maxLength={WATCH_NOTE_MAX_LENGTH}
        value={draft}
        onChange={(e) => setDraft(e.target.value)}
        onKeyDown={(e) => { if (e.key === "Escape") { e.preventDefault(); e.stopPropagation(); onClose(); } }}
        placeholder="What did you think?"
        className="w-full resize-y rounded-lg px-2.5 py-2 text-sm focus:outline-none focus:ring-2 focus:ring-focus"
        style={{ border: "1px solid var(--border)", background: "var(--bg-0)", color: "var(--text)" }}
      />
      <div className="mt-2 flex justify-end gap-2">
        <button type="button" className="btn-secondary btn-sm" onClick={onClose} disabled={saving}>
          Cancel
        </button>
        <button type="button" className="btn-primary btn-sm" onClick={() => void save()} disabled={saving}>
          {saving ? "Saving…" : "Save note"}
        </button>
      </div>
    </div>
  );
}
