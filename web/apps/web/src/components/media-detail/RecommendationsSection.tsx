import { Sparkles } from "lucide-react";
import { kindWord, metaRun, PosterCard, PosterCardSkeleton } from "../PosterCard";
import { CarouselTrack } from "../CarouselTrack";
import { ScrollArrows } from "../ScrollArrows";
import { useHorizontalScroll } from "../carousel-utils";
import type { TrendingMeta } from "../../api";
import { KICKER } from "../typography";

/**
 * A horizontally-scrolling rail of recommended titles inside the detail panel,
 * drawn as poster cards with scroll arrows that appear only when the row
 * overflows. Renders a skeleton while loading and nothing when there is nothing
 * to recommend.
 */
export function RecommendationsSection({
  items, loading, onSelect,
}: {
  items: TrendingMeta[];
  loading: boolean;
  onSelect: (item: TrendingMeta) => void;
}) {
  const { ref, canScrollLeft, canScrollRight, scroll } = useHorizontalScroll();

  if (loading) {
    return (
      <div>
        <h3 className={`mb-3 flex items-center gap-2 ${KICKER}`} style={{ color: "var(--text-mute)" }}>
          <Sparkles className="h-3.5 w-3.5" /> More like this
        </h3>
        <div className="flex gap-3 overflow-hidden">
          {[1, 2, 3, 4].map((i) => (
            <div key={i} className="w-28 flex-none">
              <PosterCardSkeleton />
            </div>
          ))}
        </div>
      </div>
    );
  }

  if (items.length === 0) return null;

  return (
    <div>
      <div className="mb-3 flex items-center justify-between">
        <h3 className={`flex items-center gap-2 ${KICKER}`} style={{ color: "var(--text-mute)" }}>
          <Sparkles className="h-3.5 w-3.5" /> More like this
        </h3>
        {/* The arrows every rail has, at the same size and likewise
            hidden on touch, where a finger swipes the row. */}
        <ScrollArrows
          canScrollLeft={canScrollLeft}
          canScrollRight={canScrollRight}
          onScroll={scroll}
          subject="recommendations"
        />
      </div>
      <CarouselTrack
        scrollRef={ref}
        canScrollLeft={canScrollLeft}
        canScrollRight={canScrollRight}
        className="gap-3"
      >
        {items.map((item) => (
          // The shared card at 7rem: the same frame, radius, focus ring and
          // caption as every other poster, only smaller.
          <PosterCard
            key={`${item.type}:${item.id}`}
            poster={item.poster}
            name={item.name}
            onOpen={() => onSelect(item)}
            sizes="112px"
            className="w-28 flex-none"
            meta={metaRun(kindWord(item.type), item.year)}
          />
        ))}
      </CarouselTrack>
    </div>
  );
}
