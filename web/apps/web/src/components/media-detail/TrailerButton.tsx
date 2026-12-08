import { useCallback, useEffect, useState } from "react";
import { Clapperboard, X } from "lucide-react";
import { api, type MediaType, type TitleVideo } from "../../api";
import { useFocusTrap } from "../../hooks/useFocusTrap";
import { useEscapeKey } from "../../hooks/useEscapeKey";
import { useExitAnimation } from "../../hooks/useExitAnimation";
import { useHistoryOverlay } from "../../hooks/useHistoryOverlay";

/**
 * A title's trailers (#1093), asked for once the panel's bundle is in — the
 * button is the least of what the panel opens with. Keyed on the title, so a
 * hop shows nothing until the new title's own answer is in. A failure, like no
 * trailers, is no button.
 */
export function useTitleVideos(type: MediaType, imdbId: string, ready: boolean): TitleVideo[] {
  const key = `${type}:${imdbId}`;
  const [found, setFound] = useState<{ key: string; videos: TitleVideo[] } | null>(null);
  useEffect(() => {
    if (!ready) return;
    const controller = new AbortController();
    api.getVideos(type, imdbId, controller.signal).then(
      ({ videos }) => {
        if (!controller.signal.aborted) setFound({ key, videos });
      },
      () => undefined
    );
    return () => controller.abort();
  }, [key, type, imdbId, ready]);
  return found?.key === key ? found.videos : [];
}

/**
 * The trailer, played on request: nothing from YouTube is fetched until the
 * button is pressed, and then only from its no-cookie host, the one frame
 * source the site's CSP allows. Open as a history entry, so Back closes the
 * trailer and leaves the panel.
 */
export function TrailerButton({ video, titleName }: { video: TitleVideo; titleName: string }) {
  const trailer = useHistoryOverlay("trailer");
  return (
    <>
      <button
        type="button"
        onClick={trailer.open}
        aria-label="Play trailer"
        title="Play trailer"
        className="btn-secondary h-[3.125rem] w-[3.125rem] flex-none rounded-2xl px-0"
      >
        <Clapperboard className="h-[1.125rem] w-[1.125rem]" aria-hidden="true" />
      </button>
      {trailer.isOpen && <TrailerOverlay video={video} titleName={titleName} onClose={trailer.close} />}
    </>
  );
}

function TrailerOverlay({ video, titleName, onClose }: { video: TitleVideo; titleName: string; onClose: () => void }) {
  const dialogRef = useFocusTrap<HTMLDivElement>();
  const { exiting, requestClose, onExitAnimationEnd } = useExitAnimation(onClose);
  useEscapeKey(requestClose);

  // A click on the scrim itself, not one bubbling out of the dialog, closes
  // it. Listened for through a ref: Escape and the close button are the
  // keyboard's ways out, so the scrim is a pointer convenience only.
  const scrimRef = useCallback(
    (node: HTMLDivElement | null) => {
      if (!node) return;
      const onClick = (event: MouseEvent) => {
        if (event.target === node) requestClose();
      };
      node.addEventListener("click", onClick);
      return () => node.removeEventListener("click", onClick);
    },
    [requestClose]
  );

  return (
    <div
      ref={scrimRef}
      className={`overlay-scrim overlay-fade fixed inset-0 z-overlay-nested flex items-center justify-center p-3 sm:p-8 ${exiting ? "overlay-exit" : ""}`}
    >
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-label={`${titleName}: ${video.name}`}
        tabIndex={-1}
        onAnimationEnd={onExitAnimationEnd}
        className={`overlay-dialog relative w-full max-w-5xl ${exiting ? "overlay-exit" : ""}`}
      >
        <button
          type="button"
          onClick={requestClose}
          aria-label="Close trailer"
          className="tap-target bar-glass absolute -top-12 right-0 flex h-9 w-9 items-center justify-center rounded-full"
          style={{ color: "var(--text)" }}
        >
          <X className="h-4 w-4" />
        </button>
        <div className="aspect-video w-full overflow-hidden rounded-2xl bg-black shadow-e3">
          <iframe
            src={`https://www.youtube-nocookie.com/embed/${encodeURIComponent(video.key)}?autoplay=1`}
            title={`${titleName}: ${video.name}`}
            className="h-full w-full"
            allow="autoplay; encrypted-media; picture-in-picture; fullscreen"
            allowFullScreen
            referrerPolicy="strict-origin-when-cross-origin"
          />
        </div>
      </div>
    </div>
  );
}
