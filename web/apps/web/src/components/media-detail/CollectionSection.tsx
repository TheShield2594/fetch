import { useEffect, useState } from "react";
import { useNavigate } from "react-router";
import { Layers, ListPlus } from "lucide-react";
import { metaRun, PosterCard } from "../PosterCard";
import { CarouselTrack } from "../CarouselTrack";
import { ScrollArrows } from "../ScrollArrows";
import { useHorizontalScroll } from "../carousel-utils";
import { api, type CollectionPart, type TitleCollection } from "../../api";
import type { ShowToast } from "../../hooks/useToast";
import { userMessage } from "../../utils/userMessage";
import { KICKER } from "../typography";

/**
 * The name a saved franchise gets: the franchise's own, or with a number after
 * it when a list already has that name. Saving again makes a second list
 * rather than merging into one the user may since have changed (#1015).
 */
export function franchiseListName(name: string, taken: readonly string[]): string {
  const names = new Set(taken.map((n) => n.trim().toLowerCase()));
  if (!names.has(name.toLowerCase())) return name;
  for (let n = 2; ; n++) {
    const candidate = `${name} (${n})`;
    if (!names.has(candidate.toLowerCase())) return candidate;
  }
}

/**
 * "Part of <franchise>" on a film's title panel (#1015): the franchise's films
 * in release order, the one open marked, each of the others opening its own
 * panel; and "Save franchise as list", which makes a custom list of them all.
 * Draws nothing for a film in no franchise.
 */
type RowProps = {
  currentImdbId: string;
  onSelect: (part: CollectionPart) => void;
  showToast: ShowToast;
};

type Props = RowProps & {
  collection: TitleCollection | null;
  /** The bundle answered without the franchise: ask for it here. */
  pending: boolean;
};

export function CollectionSection({ collection: given, pending, ...rest }: Props) {
  const collection = usePendingCollection(rest.currentImdbId, given, pending);
  // A franchise of one is just the film. Checked before the row's hooks, so a
  // film in none costs nothing (and asks nothing of the router).
  if (!collection || collection.parts.length < 2) return null;
  return <FranchiseRow collection={collection} {...rest} />;
}

/** The bundle's franchise, or, when it left it out, the franchise fetched on its own. */
function usePendingCollection(imdbId: string, given: TitleCollection | null, pending: boolean) {
  const [fetched, setFetched] = useState<{ imdbId: string; collection: TitleCollection | null } | null>(null);
  useEffect(() => {
    if (!pending) return;
    const controller = new AbortController();
    api.getCollectionFor(imdbId, controller.signal).then(
      ({ collection }) => setFetched({ imdbId, collection }),
      // None is what a failure shows.
      () => undefined
    );
    return () => controller.abort();
  }, [imdbId, pending]);
  if (!pending) return given;
  return fetched?.imdbId === imdbId ? fetched.collection : null;
}

function FranchiseRow({
  collection,
  currentImdbId,
  onSelect,
  showToast,
}: RowProps & { collection: TitleCollection }) {
  const { ref, canScrollLeft, canScrollRight, scroll } = useHorizontalScroll();
  const navigate = useNavigate();
  const [saving, setSaving] = useState(false);

  const save = async () => {
    if (saving) return;
    setSaving(true);
    try {
      const { lists } = await api.getLists();
      const name = franchiseListName(collection.name, lists.map((l) => l.name));
      const { list } = await api.createList(name);
      await api.addToListBulk(
        list.id,
        collection.parts.map((part) => ({ type: "movie" as const, imdbId: part.imdbId, title: part.name }))
      );
      showToast(`Saved ${collection.parts.length} films to ${name}`, "success", {
        action: { label: "Open list", onAction: () => void navigate(`/lists?list=${encodeURIComponent(list.id)}`) },
      });
    } catch (err) {
      showToast(userMessage(err, "Couldn't save the franchise as a list"), "error");
    } finally {
      setSaving(false);
    }
  };

  return (
    <div data-testid="collection-section">
      <div className="mb-3 flex items-center justify-between gap-3">
        <h3 className={`flex min-w-0 items-center gap-2 ${KICKER}`} style={{ color: "var(--text-mute)" }}>
          <Layers className="h-3.5 w-3.5 flex-none" aria-hidden="true" />
          <span className="truncate">Part of {collection.name}</span>
        </h3>
        <ScrollArrows
          canScrollLeft={canScrollLeft}
          canScrollRight={canScrollRight}
          onScroll={scroll}
          subject="franchise"
        />
      </div>
      <CarouselTrack
        scrollRef={ref}
        canScrollLeft={canScrollLeft}
        canScrollRight={canScrollRight}
        className="gap-3"
      >
        {collection.parts.map((part) => {
          const current = part.imdbId === currentImdbId;
          return (
            <PosterCard
              key={part.imdbId}
              poster={part.poster}
              name={part.name}
              // The film already open is not a link to itself.
              onOpen={current ? undefined : () => onSelect(part)}
              selected={current}
              sizes="112px"
              className="w-28 flex-none"
              meta={metaRun(part.year, current ? "This film" : undefined)}
            />
          );
        })}
      </CarouselTrack>
      <button
        type="button"
        className="btn-secondary mt-3 inline-flex items-center gap-2"
        onClick={() => void save()}
        disabled={saving}
        aria-busy={saving}
      >
        <ListPlus className="h-4 w-4" aria-hidden="true" />
        {saving ? "Saving…" : "Save franchise as list"}
      </button>
    </div>
  );
}
