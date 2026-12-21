import { useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { AlertCircle, LayoutList, RotateCcw, Sparkles } from "lucide-react";
import {
  api,
  ApiError,
  type Collection,
  type CollectionFolder,
  type FolderCoverCandidate,
  type HomeFoldersSuggestion,
  type SuggestedFolder,
} from "../../api";
import { userMessage } from "../../utils/userMessage";
import { DotSpinner } from "../DotSpinner";
import { MAX_COVER_FOLDERS, withFoundCovers } from "./FolderCoverFinder";
import { inputClass, labelClass } from "./reorder";

/** The API's limit on what can be typed. */
const MAX_INSTRUCTION = 1000;

/** Requests people start from, one click each: what the assistant is good at. */
export const FOLDER_IDEAS: { label: string; instruction: string }[] = [
  { label: "Genres", instruction: "A row of genre folders: Action, Comedy, Drama, Horror, Sci-Fi, Thriller, Animation and Documentary, films and shows." },
  { label: "My streaming services", instruction: "A row with a folder for each streaming service I use, wide tiles." },
  { label: "Decades", instruction: "A row of decades: 70s, 80s, 90s, 00s and 10s films, most popular first." },
  { label: "Moods", instruction: "A row of moods: feel-good, mind-bending, edge of your seat, cosy, and tearjerkers." },
];

/** A folder as it goes into the document: the description is the page's to show, not the TV's to keep. */
const stored = (folder: SuggestedFolder): CollectionFolder => {
  const kept: CollectionFolder = { ...folder };
  delete kept.description;
  return kept;
};

/**
 * `rows` with a suggestion put in: new folders after a row's own (a row
 * removed meanwhile gets none), then the new rows after the rest.
 */
export function applyFolderSuggestion(rows: Collection[], suggestion: HomeFoldersSuggestion): Collection[] {
  const added = new Map(suggestion.additions.map((a) => [a.rowId, a.folders.map(stored)]));
  return [
    ...rows.map((row) => (added.has(row.id) ? { ...row, folders: [...row.folders, ...added.get(row.id)!] } : row)),
    ...suggestion.rows.map((row) => ({ ...row, folders: row.folders.map(stored) })),
  ];
}

/**
 * The folders a suggestion made, as cover requests: by row (the row's name
 * helps pick artwork), at most MAX_COVER_FOLDERS a request, as the API takes them.
 */
export function coverBatches(rows: Collection[], suggestion: HomeFoldersSuggestion) {
  const groups = [
    ...suggestion.rows.map((row) => ({ rowTitle: row.title, folders: row.folders })),
    ...suggestion.additions.flatMap((a) => {
      const row = rows.find((r) => r.id === a.rowId);
      return row ? [{ rowTitle: row.title, folders: a.folders }] : [];
    }),
  ];
  return groups.flatMap(({ rowTitle, folders }) => {
    const wanted = folders.filter((f) => !f.coverImageUrl && f.title.trim()).map((f) => ({ id: f.id, title: f.title.trim() }));
    const batches: { rowTitle: string; folders: { id: string; title: string }[] }[] = [];
    for (let i = 0; i < wanted.length; i += MAX_COVER_FOLDERS) batches.push({ rowTitle, folders: wanted.slice(i, i + MAX_COVER_FOLDERS) });
    return batches;
  });
}

/** What a suggestion made, row by row, for the page to list. */
const madeLines = (rows: Collection[], suggestion: HomeFoldersSuggestion) => [
  ...suggestion.rows.map((row) => ({ id: row.id, row: row.title, added: false, folders: row.folders })),
  ...suggestion.additions.flatMap((a) => {
    const row = rows.find((r) => r.id === a.rowId);
    return row ? [{ id: a.rowId, row: row.title || "Folder row", added: true, folders: a.folders }] : [];
  }),
];

/**
 * Asks the account's AI provider for folder rows from a request in plain
 * words ("a row of genres", "my streaming services"). The server turns the
 * model's words into TMDB Discover sources and checks them; the answer lands
 * in the rows below as an unsaved edit: Save keeps it, Discard or Undo drops
 * it. Once saved, each row is one more row Home rows (and its assistant) can
 * place.
 *
 * With "Find covers too" ticked (the default), the new folders then get
 * covers as "Fill missing covers" finds them (TMDB artwork for titles the AI
 * picks for each name), filled in as part of the same unsaved edit: a folder
 * given a cover or removed meanwhile is left alone.
 */
export function HomeFoldersAssistant({
  profileId,
  rows,
  disabled,
  onApply,
}: {
  profileId: string;
  /** The page's rows, unsaved edits included. */
  rows: Collection[];
  disabled: boolean;
  onApply: (rows: Collection[]) => void;
}) {
  const [configured, setConfigured] = useState<boolean | null>(null);
  const [instruction, setInstruction] = useState("");
  const [working, setWorking] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<{
    summary: string;
    before: Collection[];
    applied: Collection[];
    made: ReturnType<typeof madeLines>;
  } | null>(null);
  const [withCovers, setWithCovers] = useState(true);
  const [covers, setCovers] = useState<{ working: true } | { text: string; error: boolean } | null>(null);
  const latestRows = useRef(rows);
  useEffect(() => {
    latestRows.current = rows;
  }, [rows]);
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

  /** Covers for the folders a suggestion made, once it is in the rows. */
  const findCovers = async (suggestion: HomeFoldersSuggestion, rowsBefore: Collection[]) => {
    const batches = coverBatches(rowsBefore, suggestion);
    if (batches.length === 0) return;
    setCovers({ working: true });
    const found = new Map<string, FolderCoverCandidate[]>();
    let failure: unknown = null;
    let lookupsFailed = 0;
    // One request at a time: they share the AI helpers' rate limit with the build itself.
    for (const batch of batches) {
      try {
        const res = await api.suggestFolderCovers(profileId, batch.folders, batch.rowTitle);
        for (const cover of res.covers) {
          found.set(cover.id, cover.candidates);
          if (cover.lookupFailed) lookupsFailed++;
        }
      } catch (err) {
        failure = err;
        break;
      }
      if (!mounted.current) return;
    }
    if (!mounted.current) return;
    const current = latestRows.current;
    let filled = 0;
    const next = current.map((row) => {
      const covered = withFoundCovers(row.folders, found);
      filled += covered.filled;
      return covered.filled > 0 ? { ...row, folders: covered.folders } : row;
    });
    if (filled > 0) {
      onApply(next);
      // Undo still puts back what was there before the suggestion, covers and all.
      setResult((prev) => (prev && prev.applied === current ? { ...prev, applied: next } : prev));
    }
    const asked = batches.reduce((n, b) => n + b.folders.length, 0);
    const parts = [
      filled > 0 || !failure ? `Found covers for ${filled} of ${asked} new folder${asked === 1 ? "" : "s"}.` : "",
      lookupsFailed > 0 ? `TMDB couldn't be reached for ${lookupsFailed} of them.` : "",
      failure ? userMessage(failure, "Couldn't find covers.") : "",
      filled < asked ? "Use Fill missing covers in a row's settings to try again." : "",
    ];
    setCovers({ text: parts.filter(Boolean).join(" "), error: failure !== null && filled === 0 });
  };

  const ask = async (text: string) => {
    setWorking(true);
    setError(null);
    setCovers(null);
    const before = rows;
    try {
      const suggestion = await api.suggestHomeFolders(
        profileId,
        text,
        rows.map((row) => ({ id: row.id, title: row.title, folders: row.folders.map((f) => f.title) }))
      );
      if (!mounted.current) return;
      // An edit made meanwhile (a drag, a rename) would be overwritten.
      if (latestRows.current !== before) {
        setError("The folders changed while waiting for the AI, so its suggestion wasn't applied. Ask again.");
        return;
      }
      const made = madeLines(before, suggestion);
      if (made.length === 0) {
        setResult(null);
        setError(suggestion.summary || "The AI didn't suggest any folders. Try saying more about what you want.");
        return;
      }
      const applied = applyFolderSuggestion(before, suggestion);
      onApply(applied);
      latestRows.current = applied;
      setResult({ summary: suggestion.summary || "Done. Check the folders below.", before, applied, made });
      if (withCovers) void findCovers(suggestion, before);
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
          to build folders by describing what you want.
        </span>
      </p>
    );
  }

  const busy = working || disabled;
  // Undo is offered only while the rows are still exactly what the suggestion put in.
  const undoable = result && rows === result.applied ? result : null;
  const homeRowsLink = `/tv?section=tv-home&profile=${encodeURIComponent(profileId)}`;

  return (
    <section aria-label="Build folders with AI" className="space-y-2 rounded-xl border border-line p-3">
      <label className="block">
        <span className={`${labelClass} flex items-center gap-1.5`}>
          <Sparkles size={14} aria-hidden="true" /> Describe the folders you want
        </span>
        <textarea
          value={instruction}
          onChange={(e) => setInstruction(e.target.value)}
          maxLength={MAX_INSTRUCTION}
          rows={2}
          placeholder="A row with Netflix, Max and Disney+, and add Horror and Westerns to my Genres row."
          className={inputClass}
          disabled={working}
        />
      </label>
      <div className="flex flex-wrap items-center gap-1.5" role="group" aria-label="Ideas">
        {FOLDER_IDEAS.map((idea) => (
          <button
            key={idea.label}
            type="button"
            className="rounded-full border border-line px-2.5 py-0.5 text-xs text-ink-dim hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus disabled:opacity-50"
            disabled={busy}
            onClick={() => setInstruction(idea.instruction)}
          >
            {idea.label}
          </button>
        ))}
      </div>
      <div className="flex flex-wrap items-center gap-2">
        <button
          type="button"
          className="btn-primary btn-sm disabled:opacity-50"
          disabled={busy || !instruction.trim()}
          onClick={() => void ask(instruction)}
        >
          {working ? <DotSpinner size={14} /> : <Sparkles size={14} />} Build folders
        </button>
        <button type="button" className="btn-secondary btn-sm disabled:opacity-50" disabled={busy} onClick={() => void ask("")}>
          Suggest some
        </button>
        <label className="inline-flex items-center gap-1.5 text-xs text-ink-dim">
          <input type="checkbox" checked={withCovers} disabled={working} onChange={(e) => setWithCovers(e.target.checked)} />
          Find covers too
        </label>
        {undoable && (
          <button
            type="button"
            className="btn-secondary btn-sm disabled:opacity-50"
            disabled={busy}
            onClick={() => {
              onApply(undoable.before);
              setResult(null);
              setCovers(null);
            }}
          >
            <RotateCcw size={14} /> Undo suggestion
          </button>
        )}
      </div>
      <p aria-live="polite" className="text-xs text-ink-dim">
        {working
          ? "Asking your AI provider and looking up what it named on TMDB…"
          : undoable
            ? `${undoable.summary} Nothing is saved until you press Save.`
            : "Your AI provider can make folder rows from genres, streaming services, years, languages and keywords, and add folders to the rows below."}
      </p>
      {undoable && (
        <div className="space-y-2 rounded-lg border border-line p-2.5">
          <ul className="space-y-1.5" aria-label="What was made">
            {undoable.made.map((line) => (
              <li key={line.id} className="text-sm">
                <span className="font-medium text-ink">
                  {line.added ? `Added to “${line.row}”` : `New row “${line.row}”`}
                </span>
                <ul className="mt-0.5 space-y-0.5">
                  {line.folders.map((folder) => (
                    <li key={folder.id} className="text-xs text-ink-mute">
                      {folder.coverEmoji ? `${folder.coverEmoji} ` : ""}
                      <span className="text-ink-dim">{folder.title}</span>
                      {folder.description ? ` · ${folder.description}` : ""}
                    </li>
                  ))}
                </ul>
              </li>
            ))}
          </ul>
          <p className="text-xs text-ink-dim">
            Change a cover in the folder's Artwork. Once saved, place the new rows on Home in{" "}
            <Link to={homeRowsLink} className="inline-flex items-center gap-1 text-accent-text underline underline-offset-2">
              <LayoutList size={12} aria-hidden="true" /> Home rows
            </Link>
            , where the AI can arrange them too.
          </p>
        </div>
      )}
      {covers && (
        <p
          role={"error" in covers && covers.error ? "alert" : undefined}
          aria-live="polite"
          className={`flex items-center gap-1.5 text-xs ${"error" in covers && covers.error ? "text-danger" : "text-ink-dim"}`}
        >
          {"working" in covers ? (
            <>
              <DotSpinner size={12} /> Finding covers for the new folders…
            </>
          ) : (
            covers.text
          )}
        </p>
      )}
      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {error}
        </p>
      )}
    </section>
  );
}
