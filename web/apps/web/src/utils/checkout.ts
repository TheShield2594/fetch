import type { CheckIn } from "../api";
import type { ShowToast } from "../hooks/useToast";
import { userMessage } from "./userMessage";

/** Whether two check-ins are the same one: same title and episode, started at the same time. */
export const sameCheckin = (a: CheckIn | null, b: CheckIn | null): boolean =>
  a !== null &&
  b !== null &&
  a.imdbId === b.imdbId &&
  (a.season ?? null) === (b.season ?? null) &&
  (a.episode ?? null) === (b.episode ?? null) &&
  a.startedAt === b.startedAt;

/**
 * Ends the active check-in, and says so when it can't (#1107).
 *
 * Resolves `true` once the server has ended it. On a failure it shows an error
 * toast with a Retry, and resolves `false`: the check-in is still open, so the
 * caller keeps showing it.
 *
 * `DELETE /checkin` ends whatever is open, so Retry first asks which check-in
 * that is now: one started on another title since (here, the TV, another tab)
 * is left alone rather than ended, and logged, in this one's place.
 */
export async function endCheckinOrToast(
  end: () => Promise<unknown>,
  logWatch: boolean,
  name: string,
  showToast: ShowToast,
  retry: () => void,
  original: { checkin: CheckIn | null; current: () => Promise<CheckIn | null> } | null = null,
): Promise<boolean> {
  try {
    await end();
    return true;
  } catch (err) {
    const what = logWatch ? `Couldn't log ${name} as watched` : `Couldn't check out of ${name}`;
    const onAction = !original
      ? retry
      : () => {
          void original.current().then(
            (now) => {
              if (sameCheckin(original.checkin, now)) retry();
              else showToast(`You're no longer checked in to ${name}, so there was nothing to retry.`, "info");
            },
            () => retry()
          );
        };
    showToast(`${what}: ${userMessage(err, "the server didn't answer")}`, "error", {
      action: { label: "Retry", onAction },
    });
    return false;
  }
}
