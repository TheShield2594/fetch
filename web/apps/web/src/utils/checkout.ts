import { ApiError } from "../api";
import type { ShowToast } from "../hooks/useToast";
import { userMessage } from "./userMessage";

/** How a check-out went: ended, failed (still open), or gone — ended or replaced elsewhere. */
export type CheckoutResult = "ended" | "failed" | "gone";

/**
 * Ends the check-in, and says so when it can't (#1107).
 *
 * `end` is bound to the check-in being shown (`api.endCheckin(log, startedAt)`),
 * so the server refuses with a 409 when another has replaced it since: here, on
 * the TV, in another tab. That one is left open, not ended and logged in this
 * one's place, and this resolves "gone" so the caller can show what is open now.
 *
 * On any other failure it shows an error toast with a Retry and resolves
 * "failed": the check-in is still open, so the caller keeps showing it.
 */
export async function endCheckinOrToast(
  end: () => Promise<unknown>,
  logWatch: boolean,
  name: string,
  showToast: ShowToast,
  retry: () => void,
): Promise<CheckoutResult> {
  try {
    await end();
    return "ended";
  } catch (err) {
    if (err instanceof ApiError && err.status === 409) {
      showToast(`You're no longer checked in to ${name}: it was ended or replaced elsewhere.`, "info");
      return "gone";
    }
    const what = logWatch ? `Couldn't log ${name} as watched` : `Couldn't check out of ${name}`;
    showToast(`${what}: ${userMessage(err, "the server didn't answer")}`, "error", {
      action: { label: "Retry", onAction: retry },
    });
    return "failed";
  }
}
