import { useEffect, useState } from "react";
import { useSearchParams } from "react-router";
import { X } from "lucide-react";
import { api, ApiError } from "../api";

const clearTag = (prev: URLSearchParams) => {
  const params = new URLSearchParams(prev);
  params.delete("tag");
  return params;
};

/**
 * The Shelf's `?tag=<id>` (#1117), as a chip with the tag's name and a way off.
 * It also fetches which titles carry the tag and hands their shelf keys up;
 * episode tags have no card in the grid and are left out. Lazy, with the
 * fetching, so a Shelf that isn't narrowed to a tag doesn't download it.
 *
 * A tag that isn't the profile's (deleted, or a link from another profile)
 * clears the param rather than showing an empty library under a nameless chip.
 */
export function ShelfTagChip({
  tagId,
  onTagged,
}: {
  tagId: string;
  onTagged: (tagged: { id: string; keys: ReadonlySet<string> }) => void;
}) {
  const [, setSearchParams] = useSearchParams();
  // By id, so a chip that moves to another tag says nothing until it knows.
  const [named, setNamed] = useState<{ id: string; name: string } | null>(null);
  const name = named?.id === tagId ? named.name : null;

  useEffect(() => {
    let cancelled = false;
    Promise.all([api.getTagItems(tagId), api.getTags()])
      .then(([{ items }, { tags }]) => {
        if (cancelled) return;
        const tag = tags.find((t) => t.id === tagId);
        if (!tag) {
          setSearchParams(clearTag, { replace: true });
          return;
        }
        setNamed({ id: tagId, name: tag.name });
        onTagged({
          id: tagId,
          keys: new Set(items.filter((i) => i.type !== "episode").map((i) => `${i.type}:${i.imdbId}`)),
        });
      })
      .catch((err: unknown) => {
        // A malformed id or someone else's tag; a network failure keeps the
        // param, so a reload can try again.
        if (!cancelled && err instanceof ApiError && (err.status === 400 || err.status === 404)) {
          setSearchParams(clearTag, { replace: true });
        }
      });
    return () => {
      cancelled = true;
    };
    // By the tag alone: `setSearchParams` changes with every param, and
    // changing the sort or the list is no reason to fetch the tag again.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tagId]);

  if (!name) return null;
  return (
    <span
      className="inline-flex items-center gap-1 rounded-full py-1 pl-3 pr-1 text-xs font-medium"
      style={{ border: "1px solid var(--border)", background: "var(--surface-strong)", color: "var(--text)" }}
    >
      {name}
      <button
        type="button"
        onClick={() => setSearchParams(clearTag, { replace: true })}
        aria-label={`Stop showing only ${name}`}
        className="grid h-6 w-6 place-items-center rounded-full focus:outline-none focus-visible:ring-2 focus-visible:ring-focus [@media(pointer:coarse)]:h-11 [@media(pointer:coarse)]:w-11"
        style={{ color: "var(--text-dim)" }}
      >
        <X size={14} />
      </button>
    </span>
  );
}
