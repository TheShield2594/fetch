import { Poster } from "./Poster";

/** Faded out towards the bottom, so the header's text sits on the page, not on the art. */
const FADE = "linear-gradient(to bottom, rgba(0,0,0,0.9) 0%, rgba(0,0,0,0.5) 55%, transparent 100%)";

/**
 * A list's chosen backdrop (#1006) as a faded banner behind its header: the
 * list's own page and its shared page. The header it sits in is `relative
 * isolate`; this fills it from behind and draws nothing when no backdrop is
 * chosen, so a list without one looks as it always did.
 */
export function ListBackdrop({ src }: { src: string | null | undefined }) {
  if (!src) return null;
  return (
    <div
      aria-hidden="true"
      data-testid="list-backdrop"
      className="pointer-events-none absolute inset-x-0 -top-4 -z-10 h-[calc(100%+2rem)] min-h-40 overflow-hidden rounded-3xl opacity-40"
      style={{ maskImage: FADE, WebkitMaskImage: FADE }}
    >
      <Poster src={src} alt="" variant="backdrop" sizes="(min-width: 1024px) 1200px, 100vw" className="h-full w-full" />
    </div>
  );
}
