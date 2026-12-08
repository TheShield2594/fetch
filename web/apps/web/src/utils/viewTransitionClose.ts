import { NAME, prefersReducedMotion, settle, TITLE_ART_ATTR, transitionState, waitFor, type ViewTransitionDocument } from "./viewTransition";

/** On screen, with some of it inside the viewport: a card scrolled away has nowhere to morph back to. */
function visibleInViewport(element: HTMLElement): boolean {
  const rect = element.getBoundingClientRect();
  if (rect.width === 0 || rect.height === 0) return false;
  return rect.bottom > 0 && rect.right > 0 && rect.top < window.innerHeight && rect.left < window.innerWidth;
}

/**
 * Closing a title (#1087): the panel's art morphs back into the card it was
 * opened from, the reverse of `openWithTransition`.
 *
 * Only when that card is still in the document and on screen, the browser has
 * the View Transitions API, motion is allowed and no other transition is
 * running. Otherwise `fallback` runs — by default `close` itself; the panel
 * passes its own animated close, so a panel opened from a link, or from a card
 * that has since scrolled away, fades out as it always has.
 *
 * The panel's art carries the name already (`.vt-title-hero`/`.vt-title-poster`
 * in index.css), so the old snapshot has it; the card takes the name only once
 * the panel has gone, since two elements named alike would abort the morph.
 */
export function closeWithTransition(close: () => void, fallback: () => void = close): void {
  const doc = document as ViewTransitionDocument;
  const source = transitionState.source?.deref() ?? null;
  const panelArt = document.querySelector(`[${TITLE_ART_ATTR}]`);
  if (
    !source ||
    !source.isConnected ||
    !panelArt ||
    transitionState.running ||
    typeof doc.startViewTransition !== "function" ||
    prefersReducedMotion() ||
    !visibleInViewport(source)
  ) {
    fallback();
    return;
  }
  transitionState.running = true;
  transitionState.source = null;
  const done = () => {
    source.style.removeProperty("view-transition-name");
    transitionState.running = false;
  };
  try {
    const transition = doc.startViewTransition(async () => {
      close();
      await waitFor(() => document.querySelector(`[${TITLE_ART_ATTR}]`) === null);
      if (document.querySelector(`[${TITLE_ART_ATTR}]`) === null) source.style.setProperty("view-transition-name", NAME);
    });
    settle(transition, done);
  } catch {
    done();
    close();
  }
}
