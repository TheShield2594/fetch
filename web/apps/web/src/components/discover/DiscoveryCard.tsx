import { type ReactNode, useCallback, useLayoutEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { kindWord, metaRun, PosterCard } from "../PosterCard";
import { POSTER_CARD_SIZES } from "../Poster";
import { type CardActionsConfig, useCardActions } from "../CardQuickActions";
import { type AddToListProps, useAddToList } from "../AddToListControl";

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
  /** Names of the lists it is in. */
  inLists: readonly string[];
  actions: CardActionsConfig | null;
  /**
   * The every-list control, as Search's cards have it (#1009): a + over the
   * art and a panel of every list. Absent until the page has the lists.
   */
  addToList?: Omit<AddToListProps, "variant" | "panelClassName"> | undefined;
};

/**
 * A poster card in a discovery rail: the shared card with a TMDB score, and
 * the reason an AI pick was made when there is one.
 *
 * The title is said once, under the art. It used to be repeated on a scrim
 * over the poster as well, which on a phone (where the scrim never hid) put
 * the same words twice an inch apart.
 *
 * With `state` it also says what you have done with it — watched, in your
 * lists — and offers the quick actions: the hover cluster, whose bookmark is
 * the rail's quick add, the long-press sheet, and the + that adds it to any
 * list.
 */
type DiscoveryCardProps = {
  item: DiscoveryItem;
  /** Top-left of the art — the AI mark, on the rails that have one. */
  marker?: ReactNode | undefined;
  reason?: string | undefined;
  onSelect?: ((item: DiscoveryItem) => void) | undefined;
  eager?: boolean | undefined;
  state?: DiscoveryCardState | undefined;
};

export function DiscoveryCard(props: DiscoveryCardProps) {
  // The actions write through the page's toasts and lists; a card drawn with
  // none (a preview, a test) takes no part in either.
  if (!props.state?.actions) return <Card {...props} />;
  return props.state.addToList ? (
    <ListableCard {...props} actions={props.state.actions} addToList={props.state.addToList} />
  ) : (
    <ActionableCard {...props} actions={props.state.actions} />
  );
}

function ActionableCard({ actions, ...props }: DiscoveryCardProps & { actions: CardActionsConfig }) {
  const quick = useCardActions(actions);
  return <Card {...props} quick={quick} />;
}

const PANEL_WIDTH = 224;
const PANEL_MAX_HEIGHT = 320;
const EDGE = 8;

/**
 * Where the panel goes: under the +, or over it when there is no room below,
 * kept inside the window. Fixed to the window rather than hung off the card,
 * because a rail scrolls sideways and would clip anything that left it.
 */
function placePanel(anchor: DOMRect): { top?: number; bottom?: number; left: number } {
  const left = Math.max(EDGE, Math.min(anchor.right - PANEL_WIDTH, window.innerWidth - PANEL_WIDTH - EDGE));
  const below = window.innerHeight - anchor.bottom;
  if (below >= PANEL_MAX_HEIGHT + EDGE || below >= anchor.top) return { top: anchor.bottom + 4, left };
  return { bottom: window.innerHeight - anchor.top + 4, left };
}

function ListableCard({
  actions,
  addToList,
  ...props
}: DiscoveryCardProps & { actions: CardActionsConfig; addToList: NonNullable<DiscoveryCardState["addToList"]> }) {
  const quick = useCardActions(actions);
  const { trigger, panel, open } = useAddToList({ ...addToList, panelClassName: "w-56" });
  const anchorRef = useRef<HTMLSpanElement>(null);
  const [place, setPlace] = useState<ReturnType<typeof placePanel> | null>(null);

  const reposition = useCallback(() => {
    const rect = anchorRef.current?.getBoundingClientRect();
    if (rect) setPlace(placePanel(rect));
  }, []);

  // Placed before paint so it never flashes at the corner, and again as the
  // page or the rail scrolls under it.
  useLayoutEffect(() => {
    if (!open) return;
    reposition();
    window.addEventListener("scroll", reposition, true);
    window.addEventListener("resize", reposition);
    return () => {
      window.removeEventListener("scroll", reposition, true);
      window.removeEventListener("resize", reposition);
    };
  }, [open, reposition]);

  const floating =
    panel && typeof document !== "undefined"
      ? createPortal(
          // Transparent rather than hidden until placed: the panel moves focus
          // into itself on open, and a hidden element can't take it.
          <div className="fixed z-50" style={place ?? { opacity: 0, top: 0, left: 0 }}>
            {panel}
          </div>,
          document.body
        )
      : null;

  return (
    <Card
      {...props}
      quick={quick}
      quickAction={
        <span ref={anchorRef} className="flex">
          {trigger}
        </span>
      }
      extra={floating}
    />
  );
}

function Card({
  item,
  marker,
  reason,
  onSelect,
  eager,
  state,
  quick,
  quickAction,
  extra,
}: DiscoveryCardProps & {
  quick?: ReturnType<typeof useCardActions> | undefined;
  quickAction?: ReactNode | undefined;
  extra?: ReactNode | undefined;
}) {
  return (
    <PosterCard
      poster={item.poster}
      name={item.name}
      {...(onSelect ? { onOpen: () => onSelect(item) } : {})}
      eager={eager}
      sizes={POSTER_CARD_SIZES}
      className="w-poster-card flex-none"
      meta={metaRun(item.type ? kindWord(item.type) : null, item.year)}
      rating={item.rating != null && item.rating > 0 ? { source: "tmdb", value: item.rating } : null}
      marker={marker}
      note={reason}
      watched={state?.watched}
      inLists={state?.inLists}
      quickAction={quickAction}
      actions={quick?.cluster}
      onLongPress={quick?.onLongPress}
    >
      {quick?.overlays}
      {extra}
    </PosterCard>
  );
}
