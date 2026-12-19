import { useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { AlertCircle, RotateCcw, Sparkles } from "lucide-react";
import { api, ApiError, type HomeRow } from "../../api";
import { userMessage } from "../../utils/userMessage";
import { DotSpinner } from "../DotSpinner";
import { inputClass, labelClass } from "./reorder";

/** The API's limit on what can be typed. */
const MAX_INSTRUCTION = 1000;

/**
 * Asks the account's AI provider to arrange the Home rows from a request in
 * plain words ("Continue Watching first, hide the kids' catalogs…"), or to
 * improve them unprompted. The answer lands in the layout below as an unsaved
 * edit: Save keeps it, Discard or Undo drops it. The server only lets the AI
 * reorder, hide, show and rename rows this profile already has.
 */
export function HomeLayoutAssistant({
  profileId,
  rows,
  storedRow,
  disabled,
  onApply,
}: {
  profileId: string;
  rows: HomeRow[];
  /** What a save would send for a row, so the suggestion starts from the page's unsaved order. */
  storedRow: (row: HomeRow) => { key: string; hidden: boolean; title?: string };
  disabled: boolean;
  /**
   * Puts rows in as the draft. Returns false when it didn't, because an edit
   * still in progress there (a name being typed) would be lost.
   */
  onApply: (rows: HomeRow[]) => boolean;
}) {
  const [configured, setConfigured] = useState<boolean | null>(null);
  const [instruction, setInstruction] = useState("");
  const [working, setWorking] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // What the last suggestion replaced and what it put in, for Undo.
  const [result, setResult] = useState<{ summary: string; before: HomeRow[]; applied: HomeRow[] } | null>(null);
  // The rows as they are now, to tell whether they changed while the AI was thinking.
  const latestRows = useRef(rows);
  // Read when an answer arrives, so it sees the page as it is then, not as it was when asked.
  const latestApply = useRef(onApply);
  useEffect(() => {
    latestRows.current = rows;
    latestApply.current = onApply;
  }, [rows, onApply]);
  // Gone (Discard reloads the page's editor) means an answer has nowhere to go.
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  useEffect(() => {
    let cancelled = false;
    api
      .getAiConfig()
      .then((res) => !cancelled && setConfigured(res.configured))
      .catch(() => !cancelled && setConfigured(false));
    return () => {
      cancelled = true;
    };
  }, []);

  const ask = async (text: string) => {
    setWorking(true);
    setError(null);
    const before = rows;
    try {
      const suggestion = await api.suggestHomeLayout(profileId, text, rows.map(storedRow));
      if (!mounted.current) return;
      // An edit made meanwhile (a drag, a rename being typed, another device's save) would be overwritten.
      if (latestRows.current !== before || !latestApply.current(suggestion.rows)) {
        setError("The rows changed while waiting for the AI, so its suggestion wasn't applied. Ask again.");
        return;
      }
      setResult({ summary: suggestion.summary || "Done. Check the rows below.", before, applied: suggestion.rows });
    } catch (err) {
      if (!mounted.current) return;
      if (err instanceof ApiError && err.code === "ai_not_configured") setConfigured(false);
      setError(userMessage(err, "Couldn't get a suggestion."));
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  if (configured === null) return null;

  if (!configured) {
    return (
      <p className="flex items-center gap-2 rounded-xl border border-line p-3 text-sm text-ink-dim">
        <Sparkles size={16} aria-hidden="true" className="flex-none" />
        <span>
          Set up an AI provider in{" "}
          <Link to="/settings?section=ai" className="text-accent-text underline underline-offset-2">
            Settings › AI recommendations
          </Link>{" "}
          to arrange Home by describing what you want.
        </span>
      </p>
    );
  }

  const busy = working || disabled;
  // Undo puts back the rows from before the suggestion, so it is offered only while the rows are
  // still exactly what the suggestion put in. After any later edit, a save or a reload, undoing
  // would throw that away too.
  const undoable = result && rows === result.applied ? result : null;

  return (
    <section aria-label="Arrange with AI" className="space-y-2 rounded-xl border border-line p-3">
      <label className="block">
        <span className={`${labelClass} flex items-center gap-1.5`}>
          <Sparkles size={14} aria-hidden="true" /> Describe the Home screen you want
        </span>
        <textarea
          value={instruction}
          onChange={(e) => setInstruction(e.target.value)}
          maxLength={MAX_INSTRUCTION}
          rows={3}
          placeholder="Continue Watching first, then my watchlist, then anime. Hide the kids' catalogs and call Popular Movies “Trending”."
          className={inputClass}
          disabled={working}
        />
      </label>
      <div className="flex flex-wrap items-center gap-2">
        <button
          type="button"
          className="btn-primary btn-sm disabled:opacity-50"
          disabled={busy || !instruction.trim()}
          onClick={() => void ask(instruction)}
        >
          {working ? <DotSpinner size={14} /> : <Sparkles size={14} />} Arrange
        </button>
        <button type="button" className="btn-secondary btn-sm disabled:opacity-50" disabled={busy} onClick={() => void ask("")}>
          Improve it for me
        </button>
        {undoable && (
          <button
            type="button"
            className="btn-secondary btn-sm disabled:opacity-50"
            disabled={busy}
            onClick={() => {
              onApply(undoable.before);
              setResult(null);
            }}
          >
            <RotateCcw size={14} /> Undo suggestion
          </button>
        )}
      </div>
      <p aria-live="polite" className="text-xs text-ink-dim">
        {working
          ? "Asking your AI provider…"
          : undoable
            ? `${undoable.summary} Nothing is saved until you press Save layout.`
            : "Your AI provider can reorder, hide, show and rename the rows below. It can't add rows that don't exist yet."}
      </p>
      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {error}
        </p>
      )}
    </section>
  );
}
