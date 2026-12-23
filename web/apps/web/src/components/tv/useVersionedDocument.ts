import { useCallback, useEffect, useLayoutEffect, useRef, useState } from "react";
import { conflictIdsOf, sameValue, type MergePrefer, type MergeResult } from "./merge";
import { errorMessage, isVersionConflict } from "./reorder";

/**
 * A document as the server has it: its content, the version a save names in
 * `If-Match`, and when it was last stored (null for one never saved; absent
 * where the caller doesn't pass it on).
 */
export type VersionedDocument<T> = { doc: T; version: number; updatedAt?: string | null | undefined };

export type VersionedDocumentOptions<T> = {
  /** Changing it loads the document again: the profile whose document this is. */
  resetKey: unknown;
  /** False while there's nothing to load (no profile yet). */
  enabled?: boolean;
  /** What the form shows before the first load. */
  initial: T;
  load: () => Promise<VersionedDocument<T>>;
  save: (doc: T, version: number) => Promise<VersionedDocument<T>>;
  /** Three-way merge of this person's edits onto what is stored now; see `./merge.ts`. */
  merge: (base: T, mine: T, theirs: T, prefer: MergePrefer) => MergeResult<T>;
  loadErrorMessage: string;
  saveErrorMessage: string;
  /** After each save that went through. */
  onSaved?: () => void;
  /**
   * Why `doc` mustn't be saved over `base`, or null. Checked before every request, so a merge
   * with another device's save can't send what the form itself would refuse.
   */
  refuse?: ((doc: T, base: T) => string | null | Promise<string | null>) | undefined;
};

/** Both sides changed the same things; this person picks which to keep. */
export type VersionedDocumentConflict = { labels: string[] };

/** A save that keeps meeting newer versions gives up after this many merges, rather than loop. */
const MAX_MERGES = 3;

/** `ids`: the conflicts' identities, to tell which have been shown (`labels` can read alike). */
/** `updatedAt`: when `theirs` was stored, so settling on it keeps the two together. */
type Pending<T> = { base: T; theirs: T; version: number; updatedAt?: string | null | undefined; labels: string[]; ids: string[] };

/**
 * Load, edit and save one versioned document the TV also writes — TV
 * settings, the Home layout, Home folders.
 *
 * A save that meets a newer version (a 412) doesn't throw the edits away: it
 * loads what is stored now, puts back the changes made here since loading
 * (`merge`), and saves that. Only when both sides changed the same thing does
 * it stop and ask, through `conflict`: `resolveConflict("mine")` keeps the
 * edits made here, `"theirs"` keeps what the other device saved for those
 * things; either way every other edit made here goes through, and it saves.
 */
export function useVersionedDocument<T>(options: VersionedDocumentOptions<T>) {
  const { resetKey, enabled = true, initial } = options;
  const opts = useRef(options);
  useLayoutEffect(() => {
    opts.current = options;
  });

  const [doc, setDocState] = useState<T>(initial);
  const [base, setBaseState] = useState<T>(initial);
  const [version, setVersionState] = useState(0);
  /** When the stored document last changed, from the last load or save (#1028). */
  const [updatedAt, setUpdatedAt] = useState<string | null>(null);
  const docRef = useRef(doc);
  const baseRef = useRef(base);
  const versionRef = useRef(version);
  /**
   * Bumped whenever the document on screen is replaced from the server, for
   * fields that keep their own text (an editor keyed on it starts again from
   * the document). Not by a save whose answer leaves the screen as it was:
   * remounting then would drop what is being typed while the save is out
   * (#1022).
   */
  const [loadedAt, setLoadedAt] = useState(0);
  /**
   * Bumped whenever unsaved edits are thrown away (a reload, a discard,
   * another profile), so work started before that (an import still
   * downloading) can't bring them back: see `changeSince`. A save doesn't
   * bump it, so such work still lands on the saved document.
   */
  const [edits, setEdits] = useState(0);
  const editsRef = useRef(0);
  const dropEdits = useCallback(() => {
    editsRef.current += 1;
    setEdits(editsRef.current);
  }, []);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const [pending, setPending] = useState<Pending<T> | null>(null);

  const setDoc = useCallback((next: T) => {
    docRef.current = next;
    setDocState(next);
  }, []);

  /** The document as stored at `nextVersion`, and what the form shows. */
  const settle = useCallback(
    (
      stored: T,
      nextVersion: number,
      shown: T = stored,
      { replaced = true, storedAt }: { replaced?: boolean; storedAt?: string | null | undefined } = {}
    ) => {
      if (storedAt !== undefined) setUpdatedAt(storedAt);
      baseRef.current = stored;
      versionRef.current = nextVersion;
      setBaseState(stored);
      setVersionState(nextVersion);
      setDoc(shown);
      if (replaced) setLoadedAt((n) => n + 1);
    },
    [setDoc]
  );

  // Setting state only once the request settles, so mounting starts the
  // request without an extra render; `loading` starts true for the same reason.
  const [reloadToken, setReloadToken] = useState(0);
  useEffect(() => {
    if (!enabled) return;
    // A newer load (another profile, or a reload) supersedes this one.
    let cancelled = false;
    void (async () => {
      try {
        const result = await opts.current.load();
        if (cancelled) return;
        settle(result.doc, result.version, result.doc, { storedAt: result.updatedAt });
        setLoadError(null);
      } catch (err) {
        if (cancelled) return;
        setLoadError(errorMessage(err, opts.current.loadErrorMessage));
      } finally {
        if (!cancelled) setLoading(false);
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [enabled, resetKey, reloadToken, settle]);

  useEffect(dropEdits, [resetKey, dropEdits]);

  /** Back to what is stored now, from the server: drops unsaved edits. */
  const reload = useCallback(() => {
    setLoading(true);
    setLoadError(null);
    setPending(null);
    setSaveError(null);
    setReloadToken((n) => n + 1);
    dropEdits();
  }, [dropEdits]);

  /** Back to what was loaded, without asking the server. */
  const discard = useCallback(() => {
    setPending(null);
    setSaveError(null);
    setDoc(baseRef.current);
    setLoadedAt((n) => n + 1);
    dropEdits();
  }, [setDoc, dropEdits]);

  const change = useCallback(
    (next: T | ((current: T) => T)) => {
      setDoc(typeof next === "function" ? (next as (current: T) => T)(docRef.current) : next);
      setSaved(false);
    },
    [setDoc]
  );

  /** `change`, unless the edits made since `since` (an `edits` value) were thrown away. */
  const changeSince = useCallback(
    (since: number, next: T | ((current: T) => T)) => {
      if (since === editsRef.current) change(next);
    },
    [change]
  );

  const save = useCallback(async () => {
    setSaving(true);
    setSaveError(null);
    setPending(null);
    setSaved(false);
    try {
      for (let merges = 0; ; merges++) {
        const submitted = docRef.current;
        const refusal = opts.current.refuse ? await opts.current.refuse(submitted, baseRef.current) : null;
        if (refusal) throw new Error(refusal);
        try {
          const result = await opts.current.save(submitted, versionRef.current);
          // The form stays editable while saving: edits made since go on top of what was saved.
          const current = docRef.current;
          const shown = sameValue(current, submitted)
            ? result.doc
            : opts.current.merge(submitted, current, result.doc, "mine").merged;
          settle(result.doc, result.version, shown, { replaced: !sameValue(shown, current), storedAt: result.updatedAt });
          // "Saved" only when nothing newer is left unsaved on screen.
          setSaved(sameValue(shown, result.doc));
          opts.current.onSaved?.();
          return;
        } catch (err) {
          if (!isVersionConflict(err)) throw err;
          if (merges >= MAX_MERGES) {
            throw new Error("These kept changing on another device while saving. Your edits are still here: try saving again.", {
              cause: err,
            });
          }
        }
        // Someone else saved first: start from theirs, with the edits made here on top.
        const latest = await opts.current.load();
        // The draft as it is now, edits made during the request included.
        const result = opts.current.merge(baseRef.current, docRef.current, latest.doc, "theirs");
        const { merged, conflicts } = result;
        if (conflicts.length > 0) {
          // Keep the form as it is until this person picks.
          setPending({
            base: baseRef.current,
            theirs: latest.doc,
            version: latest.version,
            updatedAt: latest.updatedAt,
            labels: conflicts,
            ids: conflictIdsOf(result),
          });
          return;
        }
        settle(latest.doc, latest.version, merged, { storedAt: latest.updatedAt });
      }
    } catch (err) {
      setSaveError(errorMessage(err, opts.current.saveErrorMessage));
    } finally {
      setSaving(false);
    }
  }, [settle]);

  const resolveConflict = useCallback(
    async (prefer: MergePrefer) => {
      if (!pending) return;
      // Edits made while the question was up count as this person's too, and
      // can clash with the other device in ways the question didn't name: then
      // it is asked again, naming them, rather than settled unseen.
      // Compared by identity, not by label, as two conflicts can read alike.
      const result = opts.current.merge(pending.base, docRef.current, pending.theirs, prefer);
      const { merged, conflicts } = result;
      const ids = conflictIdsOf(result);
      if (ids.some((id) => !pending.ids.includes(id))) {
        setPending({ ...pending, labels: conflicts, ids });
        return;
      }
      setPending(null);
      settle(pending.theirs, pending.version, merged, { storedAt: pending.updatedAt });
      await save();
    },
    [pending, save, settle]
  );

  return {
    doc,
    /** The document as loaded (or last saved): what `dirty` is measured from. */
    base,
    version,
    /** When the stored document last changed (load or save), or null when never saved or not reported. */
    updatedAt,
    loadedAt,
    edits,
    loading,
    loadError,
    saving,
    saveError,
    saved,
    dirty: !sameValue(doc, base),
    conflict: pending ? ({ labels: pending.labels } satisfies VersionedDocumentConflict) : null,
    change,
    changeSince,
    save,
    reload,
    discard,
    resolveConflict,
  };
}
