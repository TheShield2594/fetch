import { useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { AlertCircle, Plus, RotateCcw, Sparkles } from "lucide-react";
import { api, ApiError, type HomeRow, type ProposedHomeRow } from "../../api";
import { userMessage } from "../../utils/userMessage";
import { newId } from "../../utils/collections";
import { DotSpinner } from "../DotSpinner";
import { inputClass, labelClass } from "./reorder";

/** The API's limit on what can be typed. */
const MAX_INSTRUCTION = 1000;

/**
 * `rows` with `made` placed where they were proposed: after their `afterKey`
 * row (first when null), a later one after an earlier one with the same place.
 * A row whose place is gone goes last; one already in `rows` isn't added twice.
 */
export function placeNewRows(rows: HomeRow[], made: { row: HomeRow; afterKey: string | null }[]): HomeRow[] {
  const next = rows.filter((row) => !made.some((m) => m.row.key === row.key));
  const lastFor = new Map<string | null, string>();
  for (const { row, afterKey } of made) {
    const anchor = lastFor.get(afterKey) ?? afterKey;
    const at = anchor === null ? 0 : next.findIndex((r) => r.key === anchor) + 1;
    next.splice(at === 0 && anchor !== null ? next.length : at, 0, row);
    lastFor.set(afterKey, row.key);
  }
  return next;
}

/**
 * Asks the account's AI provider to arrange the Home rows from a request in
 * plain words ("Continue Watching first, hide the kids' catalogs…"), or to
 * improve them unprompted. The answer lands in the layout below as an unsaved
 * edit: Save keeps it, Discard or Undo drops it. The server only lets the AI
 * reorder, hide, show and rename rows this profile already has.
 *
 * It may also propose new rows (#1649), smart lists filled from TMDB Discover
 * rules the server built and checked. Those are listed as "Will create" and
 * made only when the person confirms, then placed in the layout as an edit.
 */
export function HomeLayoutAssistant({
  profileId,
  rows,
  storedRow,
  disabled,
  onApply,
  onCreatingChange,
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
  /** New rows are being made: the page holds Save, whose answer could drop the rows placed meanwhile. */
  onCreatingChange?: (creating: boolean) => void;
}) {
  const [configured, setConfigured] = useState<boolean | null>(null);
  const [instruction, setInstruction] = useState("");
  const [working, setWorking] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // What the last suggestion replaced and what it put in, for Undo.
  const [result, setResult] = useState<{ summary: string; before: HomeRow[]; applied: HomeRow[] } | null>(null);
  // New rows the last suggestion proposed, and which of them are ticked to be made.
  const [proposals, setProposals] = useState<{ rows: ProposedHomeRow[]; chosen: string[] } | null>(null);
  // The id of the last confirmation that didn't get its answer: confirming the
  // same rows again sends it again, so the server hands back the lists it may
  // already have made rather than a second set (#1652).
  const confirmation = useRef<{ proposals: typeof proposals; selection: string; id: string } | null>(null);
  const [creating, setCreating] = useState(false);
  useEffect(() => {
    onCreatingChange?.(creating);
    // Leaving the page mid-way doesn't leave Save held.
    return creating ? () => onCreatingChange?.(false) : undefined;
  }, [creating, onCreatingChange]);
  const [made, setMade] = useState<string | null>(null);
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
    setMade(null);
    setProposals(null);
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
      const newRows = suggestion.newRows ?? [];
      if (newRows.length > 0) setProposals({ rows: newRows, chosen: newRows.map((row) => row.ref) });
    } catch (err) {
      if (!mounted.current) return;
      if (err instanceof ApiError && err.code === "ai_not_configured") setConfigured(false);
      setError(userMessage(err, "Couldn't get a suggestion."));
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const create = async () => {
    if (!proposals) return;
    const chosen = proposals.rows.filter((row) => proposals.chosen.includes(row.ref));
    if (chosen.length === 0) return;
    const selection = chosen.map((row) => row.ref).join(",");
    const last = confirmation.current;
    const requestId = last && last.proposals === proposals && last.selection === selection ? last.id : newId();
    confirmation.current = { proposals, selection, id: requestId };
    setCreating(true);
    setError(null);
    try {
      const res = await api.createSuggestedRows(
        profileId,
        chosen.map(({ title, description, rules }) => ({ title, description, rules })),
        requestId
      );
      confirmation.current = null;
      if (!mounted.current) return;
      setProposals(null);
      const names = res.rows.map((row) => `“${row.title}”`).join(", ");
      const placed = placeNewRows(
        latestRows.current,
        res.rows.map((row, index) => ({ row, afterKey: chosen[index]?.afterKey ?? null }))
      );
      setMade(
        latestApply.current(placed)
          ? `Made ${names} in Lists. They're placed below: press Save layout to keep the order.`
          : `Made ${names} in Lists. Finish the edit in progress; they'll be at the bottom of Home until you place them.`
      );
    } catch (err) {
      if (!mounted.current) return;
      setError(userMessage(err, "Couldn't make the new rows."));
    } finally {
      if (mounted.current) setCreating(false);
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

  const busy = working || creating || disabled;
  const titleOf = (key: string | null) =>
    key === null ? null : (rows.find((row) => row.key === key)?.title ?? null);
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
              setProposals(null);
            }}
          >
            <RotateCcw size={14} /> Undo suggestion
          </button>
        )}
      </div>
      <p aria-live="polite" className="text-xs text-ink-dim">
        {working
          ? "Asking your AI provider…"
          : creating
            ? "Making the new rows and filling them from TMDB…"
            : made
              ? made
              : undoable
                ? `${undoable.summary} Nothing is saved until you press Save layout.`
                : "Your AI provider can reorder, hide, show and rename the rows below, and propose new rows, which are made only if you say so."}
      </p>
      {proposals && (
        <fieldset className="space-y-2 rounded-lg border border-line p-2.5" disabled={busy}>
          <legend className={`${labelClass} px-1`}>Will create</legend>
          <ul className="space-y-1.5">
            {proposals.rows.map((proposal, index) => {
              const after = titleOf(proposal.afterKey);
              return (
                <li key={proposal.ref} className="flex items-start gap-2 text-sm">
                  <input
                    type="checkbox"
                    id={`new-row-${index}`}
                    aria-describedby={`new-row-${index}-what`}
                    className="mt-1"
                    checked={proposals.chosen.includes(proposal.ref)}
                    onChange={(e) =>
                      setProposals({
                        ...proposals,
                        chosen: e.target.checked
                          ? [...proposals.chosen, proposal.ref]
                          : proposals.chosen.filter((ref) => ref !== proposal.ref),
                      })
                    }
                  />
                  <span className="min-w-0">
                    <label htmlFor={`new-row-${index}`} className="block font-medium text-ink">
                      {proposal.title}
                    </label>
                    <span id={`new-row-${index}-what`} className="block text-xs text-ink-mute">
                      {proposal.description}
                      {" · "}
                      {proposal.afterKey === null ? "at the top" : after ? `after “${after}”` : "at the bottom"}
                    </span>
                  </span>
                </li>
              );
            })}
          </ul>
          <p className="text-xs text-ink-dim">
            Each is made as a smart list in Lists, filled from TMDB. Undo and Discard don't remove it: delete it from Lists.
          </p>
          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              className="btn-primary btn-sm disabled:opacity-50"
              disabled={proposals.chosen.length === 0}
              onClick={() => void create()}
            >
              {creating ? <DotSpinner size={14} /> : <Plus size={14} />}{" "}
              {proposals.chosen.length === 1 ? "Create 1 row" : `Create ${proposals.chosen.length} rows`}
            </button>
            <button type="button" className="btn-secondary btn-sm" onClick={() => setProposals(null)}>
              Don't create
            </button>
          </div>
        </fieldset>
      )}
      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {error}
        </p>
      )}
    </section>
  );
}
