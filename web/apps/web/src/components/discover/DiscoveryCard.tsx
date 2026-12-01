import type { ReactNode } from "react";
import { kindWord, metaRun, PosterCard } from "../PosterCard";
import { POSTER_CARD_FILL_SIZES, POSTER_CARD_SIZES } from "../Poster";
import { type CardActionsConfig, useCardActions } from "../CardQuickActions";

// `?: T | undefined` rather than `?: T`: every caller forwards a value that is
// already optional, and a missing prop and an undefined one are the same thing
// to React and to everything below. The distinction the flag exists for is
// made where it is real — a Prisma `data`, a `fetch` init, a Fastify option.
export type DiscoveryItem = {
  id: string;
  name: string;
  poster?: string | undefined;
  rating?: number | undefined;
  genres?: string[] | undefined;
  year?: number | undefined;
  type?: string | undefined;
  description?: string | undefined;
};

/** What the viewer has done with a card's title, and what they can do from it. */
export type DiscoveryCardState = {
  watched: boolean;
  /** Names of the lists it is in: the watchlist's, on Discover. */
  inLists: readonly string[];
  actions: CardActionsConfig | null;
};

/**
 * A poster card in a discovery rail: the shared card with a TMDB score, and
 * the reason an AI pick was made when there is one.
 *
 * The title is said once, under the art. It used to be repeated on a scrim
 * over the poster as well, which on a phone (where the scrim never hid) put
 * the same words twice an inch apart.
 *
 * With `state` it also says what you have done with it — watched, on your
 * watchlist — and offers the quick actions: the hover cluster, whose bookmark
 * is the rail's quick add, and the long-press sheet.
 */
type DiscoveryCardProps = {
  item: DiscoveryItem;
  /** Top-left of the art — the AI mark, on the rails that have one. */
  marker?: ReactNode | undefined;
  reason?: string | undefined;
  onSelect?: ((item: DiscoveryItem) => void) | undefined;
  eager?: boolean | undefined;
  /** Fills the width of a grid cell instead of using a fixed carousel-card width. */
  fill?: boolean | undefined;
  state?: DiscoveryCardState | undefined;
};

export function DiscoveryCard(props: DiscoveryCardProps) {
  // The actions write through the page's toasts and lists; a card drawn with
  // none (a preview, a test) takes no part in either.
  return props.state?.actions ? <ActionableCard {...props} actions={props.state.actions} /> : <Card {...props} />;
}

function ActionableCard({ actions, ...props }: DiscoveryCardProps & { actions: CardActionsConfig }) {
  const quick = useCardActions(actions);
  return <Card {...props} quick={quick} />;
}

function Card({
  item,
  marker,
  reason,
  onSelect,
  eager,
  fill,
  state,
  quick,
}: DiscoveryCardProps & { quick?: ReturnType<typeof useCardActions> | undefined }) {
  return (
    <PosterCard
      poster={item.poster}
      name={item.name}
      {...(onSelect ? { onOpen: () => onSelect(item) } : {})}
      eager={eager}
      sizes={fill ? POSTER_CARD_FILL_SIZES : POSTER_CARD_SIZES}
      className={fill ? "w-full" : "w-poster-card flex-none"}
      meta={metaRun(item.type ? kindWord(item.type) : null, item.year)}
      rating={item.rating != null && item.rating > 0 ? { source: "tmdb", value: item.rating } : null}
      marker={marker}
      note={reason}
      watched={state?.watched}
      inLists={state?.inLists}
      actions={quick?.cluster}
      onLongPress={quick?.onLongPress}
    >
      {quick?.overlays}
    </PosterCard>
  );
}
