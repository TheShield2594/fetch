import { userMessage } from "../../utils/userMessage";
import { type FormEvent, useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { AlertCircle, Pencil, Trash2 } from "lucide-react";
import { DotSpinner } from "../DotSpinner";
import { SectionError } from "../SectionError";
import { ConfirmReview } from "../ConfirmReview";
import { api, ApiError } from "../../api";

type TagRow = { id: string; name: string; itemCount: number };

const titles = (n: number) => `${n} ${n === 1 ? "title" : "titles"}`;

/**
 * Settings → Tags (#1117): every tag on the profile with how many titles carry
 * it, renamed in place or deleted. Tags are made from the title panel; this is
 * where they are tidied, and each one opens the Shelf narrowed to it.
 */
export function TagsSettings() {
  const [tags, setTags] = useState<TagRow[] | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [draft, setDraft] = useState("");
  const [confirmingId, setConfirmingId] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // Rename swaps the row for its field: focus follows, as it would have
  // nowhere to go once the Rename button is gone.
  const fieldRef = useRef<HTMLInputElement>(null);
  useEffect(() => {
    if (editingId) fieldRef.current?.focus();
  }, [editingId]);

  useEffect(() => {
    api
      .getTags()
      .then((res) => {
        if (!Array.isArray(res?.tags)) throw new TypeError("Unexpected answer");
        setTags(res.tags.map(({ id, name, itemCount }) => ({ id, name, itemCount })));
        setLoadError(null);
      })
      .catch((err: unknown) => setLoadError(userMessage(err, "Couldn't load your tags.")));
  }, [attempt]);

  const startRename = (tag: TagRow) => {
    setConfirmingId(null);
    setError(null);
    setEditingId(tag.id);
    setDraft(tag.name);
  };

  const rename = async (event: FormEvent, tag: TagRow) => {
    event.preventDefault();
    const name = draft.trim();
    if (!name || busy) return;
    if (name === tag.name) {
      setEditingId(null);
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const res = await api.renameTag(tag.id, name);
      setTags((current) =>
        (current ?? [])
          .map((t) => (t.id === tag.id ? { ...t, name: res.tag.name } : t))
          .sort((a, b) => a.name.localeCompare(b.name))
      );
      setEditingId(null);
    } catch (err) {
      setError(
        err instanceof ApiError && err.status === 409
          ? `There's already a tag called “${name}”.`
          : userMessage(err, "Couldn't rename the tag.")
      );
    } finally {
      setBusy(false);
    }
  };

  const remove = async (tag: TagRow) => {
    setBusy(true);
    setError(null);
    try {
      await api.deleteTag(tag.id);
      setTags((current) => (current ?? []).filter((t) => t.id !== tag.id));
      setConfirmingId(null);
    } catch (err) {
      setError(userMessage(err, "Couldn't delete the tag."));
    } finally {
      setBusy(false);
    }
  };

  if (!tags) {
    if (loadError) {
      return (
        <SectionError
          message={loadError}
          onRetry={() => {
            setLoadError(null);
            setAttempt((n) => n + 1);
          }}
        />
      );
    }
    return (
      <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-mute)" }}>
        <DotSpinner size={16} /> Loading…
      </div>
    );
  }

  if (tags.length === 0) {
    return (
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        No tags yet. Add one to a title from its panel, under Tags, and it shows up here to rename, delete or browse.
      </p>
    );
  }

  return (
    <div className="space-y-4 text-sm" style={{ color: "var(--text-dim)" }}>
      <ul className="divide-y rounded-xl" style={{ border: "1px solid var(--border)", borderColor: "var(--border)" }}>
        {tags.map((tag) => (
          <li key={tag.id} className="flex flex-wrap items-center gap-3 px-3 py-2.5" style={{ borderColor: "var(--border)" }}>
            {editingId === tag.id ? (
              <form onSubmit={(event) => void rename(event, tag)} className="flex min-w-0 flex-1 flex-wrap items-center gap-2">
                <input
                  value={draft}
                  onChange={(e) => setDraft(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Escape") {
                      e.stopPropagation();
                      setEditingId(null);
                      setError(null);
                    }
                  }}
                  ref={fieldRef}
                  maxLength={50}
                  autoComplete="off"
                  aria-label={`New name for ${tag.name}`}
                  className="min-w-[10rem] flex-1 rounded-lg border px-2.5 py-1.5 field-control"
                  style={{ borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-0)" }}
                />
                <button type="submit" disabled={busy || !draft.trim()} className="btn-secondary flex-none">
                  {busy ? <DotSpinner size={16} /> : null} Save
                </button>
                <button
                  type="button"
                  onClick={() => {
                    setEditingId(null);
                    setError(null);
                  }}
                  className="btn-secondary flex-none"
                >
                  Cancel
                </button>
              </form>
            ) : (
              <>
                <div className="min-w-0 flex-1">
                  <Link
                    to={`/?tag=${encodeURIComponent(tag.id)}`}
                    className="block truncate font-medium underline-offset-2 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
                    style={{ color: "var(--text)" }}
                  >
                    {tag.name}
                  </Link>
                  <p className="text-xs" style={{ color: "var(--text-mute)" }}>{titles(tag.itemCount)}</p>
                </div>
                {confirmingId !== tag.id && (
                  <>
                    <button
                      type="button"
                      onClick={() => startRename(tag)}
                      disabled={busy}
                      className="btn-secondary flex-none"
                      aria-label={`Rename ${tag.name}`}
                    >
                      <Pencil size={16} /> Rename
                    </button>
                    <button
                      type="button"
                      onClick={() => {
                        setEditingId(null);
                        setError(null);
                        setConfirmingId(tag.id);
                      }}
                      disabled={busy}
                      className="btn-secondary flex-none"
                      aria-label={`Delete ${tag.name}`}
                    >
                      <Trash2 size={16} /> Delete
                    </button>
                  </>
                )}
              </>
            )}
            {confirmingId === tag.id && (
              <ConfirmReview
                label={`Delete ${tag.name}?`}
                message={
                  tag.itemCount > 0 ? (
                    <>
                      Delete <strong>{tag.name}</strong>? {titles(tag.itemCount)} will lose it. The titles themselves stay
                      where they are.
                    </>
                  ) : (
                    <>
                      Delete <strong>{tag.name}</strong>? No titles carry it.
                    </>
                  )
                }
                confirmLabel="Delete"
                onConfirm={() => void remove(tag)}
                onCancel={() => setConfirmingId(null)}
                busy={busy}
                className="basis-full space-y-3 border-t pt-3"
              />
            )}
          </li>
        ))}
      </ul>

      {error && (
        <p role="alert" className="flex items-center gap-2 text-danger">
          <AlertCircle size={16} /> {error}
        </p>
      )}
    </div>
  );
}
