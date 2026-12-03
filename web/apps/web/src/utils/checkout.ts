import type { ShowToast } from "../hooks/useToast";
import { userMessage } from "./userMessage";

/**
 * Ends the active check-in, and says so when it can't (#1107).
 *
 * Resolves `true` once the server has ended it. On a failure it shows an error
 * toast with a Retry that runs the same check-out again, and resolves `false`:
 * the check-in is still open, so the caller keeps showing it.
 */
export async function endCheckinOrToast(
  end: () => Promise<unknown>,
  logWatch: boolean,
  name: string,
  showToast: ShowToast,
  retry: () => void,
): Promise<boolean> {
  try {
    await end();
    return true;
  } catch (err) {
    const what = logWatch ? `Couldn't log ${name} as watched` : `Couldn't check out of ${name}`;
    showToast(`${what}: ${userMessage(err, "the server didn't answer")}`, "error", {
      action: { label: "Retry", onAction: retry },
    });
    return false;
  }
}
