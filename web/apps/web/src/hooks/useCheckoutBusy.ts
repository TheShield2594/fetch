import { useCallback, useEffect, useRef, useState } from "react";

/**
 * Which check-out is in flight: `true` for "Finished" (log the watch), `false`
 * for checking out without logging, `null` for neither. While one runs both
 * buttons are disabled, so a second press can't send the request twice
 * (#1107).
 */
export function useCheckoutBusy(onCheckout: (logWatch: boolean) => Promise<void>) {
  const [busy, setBusy] = useState<boolean | null>(null);
  const inFlight = useRef(false);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  const run = useCallback(
    async (logWatch: boolean) => {
      if (inFlight.current) return;
      inFlight.current = true;
      setBusy(logWatch);
      try {
        await onCheckout(logWatch);
      } finally {
        inFlight.current = false;
        if (mounted.current) setBusy(null);
      }
    },
    [onCheckout],
  );
  return { busy, run };
}
