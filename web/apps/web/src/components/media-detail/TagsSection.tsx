import { userMessage } from "../../utils/userMessage";
import { useEffect, useId, useRef, useState } from "react";
import { Tag as TagIcon, X } from "lucide-react";
import { api } from "../../api";
import { KICKER } from "../typography";

type Tag = { id: string; name: string; createdAt: string };

export function TagsSection({
  imdbId,
  type,
  onError,
}: {
  imdbId: string;
  type: "movie" | "series" | "episode";
  onError?: (msg: string) => void;
}) {
  const [tags, setTags] = useState<Tag[]>([]);
  // A failed read is said, not shown as a title with no tags.
  const [loadFailed, setLoadFailed] = useState(false);
  const [attempt, setAttempt] = useState(0);
  // Every tag on the profile, for the field's suggestions (#1117). Loaded once
  // per panel rather than per title: the set is the profile's, not the title's.
  const [known, setKnown] = useState<string[]>([]);
  const [input, setInput] = useState("");
  const [saving, setSaving] = useState(false);
  const listId = useId();
  // The title on show, and the newest load of its tags: an answer for another
  // title, or an older one that arrives late, is not drawn over it.
  const shownTitle = useRef("");
  const latestLoad = useRef(0);

  useEffect(() => {
    let cancelled = false;
    api
      .getTags()
      .then((res) => {
        if (!cancelled) setKnown(res.tags.map((t) => t.name));
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, []);

  useEffect(() => {
    // The panel stays mounted when it moves to another title (#1086): the last
    // title's tags, and anything half-typed for it, are not this one's.
    shownTitle.current = `${type}:${imdbId}`;
    setTags([]);
    setInput("");
  }, [imdbId, type]);

  useEffect(() => {
    const load = ++latestLoad.current;
    setLoadFailed(false);
    api
      .getItemTags(type, imdbId)
      .then((res) => {
        if (latestLoad.current === load) setTags(res.tags);
      })
      .catch(() => {
        if (latestLoad.current === load) setLoadFailed(true);
      });
  }, [imdbId, type, attempt]);

  const addTag = async () => {
    const name = input.trim();
    if (!name || saving) return;
    setSaving(true);
    try {
      await api.assignTag(name, type, imdbId);
      // A new name made a new tag: suggest it on the next title too.
      setKnown((prev) => (prev.includes(name) ? prev : [...prev, name]));
      if (shownTitle.current !== `${type}:${imdbId}`) return;
      setInput("");
      // Loaded again, which also drops a load from before the tag was saved.
      setAttempt((n) => n + 1);
    } catch (err) {
      onError?.(userMessage(err, "Failed to add tag"));
    } finally {
      setSaving(false);
    }
  };

  const removeTag = async (tagId: string) => {
    try {
      await api.removeTag(tagId, type, imdbId);
      setTags((prev) => prev.filter((t) => t.id !== tagId));
    } catch (err) {
      onError?.(userMessage(err, "Failed to remove tag"));
    }
  };

  // What the title already carries is no suggestion.
  const suggestions = known.filter((name) => !tags.some((t) => t.name === name));

  return (
    <div className="space-y-2">
      {/* Every sibling section in the panel is headed; this one wasn't, so a row
          of pills and a lone input read as orphaned from whatever was above it.
          The input's `aria-label` already named it for assistive tech — this is
          for the eye. */}
      <h3 className={`${KICKER} text-ink-mute`}>Tags</h3>
      {loadFailed && (
        <p role="alert" className="text-xs text-danger">
          Couldn't load this title's tags.{" "}
          <button
            type="button"
            onClick={() => setAttempt((n) => n + 1)}
            className="underline underline-offset-2 hover:no-underline"
          >
            Retry
          </button>
        </p>
      )}
      <div className="flex flex-wrap items-center gap-2">
        {tags.map((tag) => (
          <span
            key={tag.id}
            className="inline-flex items-center gap-1 rounded-full bg-[var(--surface-strong)] px-3 py-1.5 text-xs font-medium text-ink-dim"
          >
            <TagIcon className="h-3 w-3" />
            {tag.name}
            <button type="button" onClick={() => void removeTag(tag.id)} aria-label={`Remove tag ${tag.name}`}>
              <X className="h-3 w-3" />
            </button>
          </span>
        ))}
        {/* The suggestions are a native <datalist>: the browser narrows it as
            the user types and the arrow keys walk it. A name that matches none
            of it still makes a new tag on Enter, as before. */}
        <input
          value={input}
          onChange={(e) => setInput(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") {
              e.preventDefault();
              void addTag();
            }
          }}
          list={listId}
          autoComplete="off"
          placeholder="Add tag…"
          aria-label="Add tag"
          className="w-28 rounded-full bg-transparent px-3 py-1.5 text-xs field-control [@media(pointer:coarse)]:min-h-11 border border-line-field text-ink"
        />
        <datalist id={listId}>
          {suggestions.map((name) => (
            <option key={name} value={name} />
          ))}
        </datalist>
      </div>
    </div>
  );
}
