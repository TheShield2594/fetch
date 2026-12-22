/*
 * When the page someone opened has what it opens with.
 *
 * Work nobody is waiting for (warming the title panel, the rail's status dots)
 * has to stay behind the page itself. "The browser is idle" doesn't say that:
 * it is idle while a page's chunk or its first answers are on the wire, and over
 * HTTP/1.1, which is what the web container speaks, a browser opens six
 * connections to a host. Started then, the background work took them and the
 * page's own requests queued behind it, for two seconds on a phone.
 *
 * So: no page chunk or API request has been out for a moment, and the artwork
 * marked as above the fold has arrived. A tap or a key ends the wait early,
 * since the panel may be the next thing asked for, and so does a time limit.
 */

/** Long enough to bridge an answer and the request, or the chunk, that follows from it. */
const QUIET_MS = 300;
/** A page that polls or waits on something slow doesn't hold the rest back for good. */
const LIMIT_MS = 10_000;

let inFlight = 0;
let quiet: ReturnType<typeof setTimeout> | undefined;
const waiting: Array<() => void> = [];

// Emptied as it runs, so settling again (a tap, then the limit) runs nothing twice.
function settle(): void {
  for (const run of waiting.splice(0)) run();
}

function check(): void {
  clearTimeout(quiet);
  if (inFlight > 0) return;
  quiet = setTimeout(() => {
    const art = document.querySelectorAll<HTMLImageElement>('img[fetchpriority="high"]');
    if ([...art].some((img) => !img.complete)) check();
    else settle();
  }, QUIET_MS);
}

/** Counts an API request, or a page's chunk, for as long as it is out. */
export function trackLoad<T>(load: Promise<T>): Promise<T> {
  inFlight += 1;
  clearTimeout(quiet);
  const done = () => {
    inFlight -= 1;
    check();
  };
  load.then(done, done);
  return load;
}

/** Runs `run` once the page on screen has settled. */
export function whenPageSettled(run: () => void): void {
  waiting.push(run);
  check();
  setTimeout(settle, LIMIT_MS);
  // The same listener added again is ignored.
  addEventListener("pointerdown", settle, true);
  addEventListener("keydown", settle, true);
}

/** Test seam: the state is process-wide. */
export function resetPageSettledForTests(): void {
  clearTimeout(quiet);
  waiting.length = 0;
  inFlight = 0;
}
