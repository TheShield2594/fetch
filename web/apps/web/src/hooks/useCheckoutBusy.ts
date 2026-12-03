import { useCallback, useRef, useState } from "react";

/**
 * Which check-out is in flight: `true` for "Finished" (log the watch), `false`
 * for checking out without logging, `null` for neither (#1107).
 *
 * Owned by the page or panel that ends the check-in, not by its buttons, so a
 * Retry from the failure toast goes through the same guard: while one
 * check-out runs, a press of either button or another Retry does nothing,
 * and the buttons show which one is working.
 */
export function useCheckoutBusy() {
  const [busy, setBusy] = useState<boolean | null>(null);
  const inFlight = useRef(false);
  const guard = useCallback(async (logWatch: boolean, run: () => Promise<void>) => {
    if (inFlight.current) return;
    inFlight.current = true;
    setBusy(logWatch);
    try {
      await run();
    } finally {
      inFlight.current = false;
      setBusy(null);
    }
  }, []);
  return { busy, guard };
}
