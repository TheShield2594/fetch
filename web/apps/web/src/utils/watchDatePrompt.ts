import { storageKeys } from "./cacheKeys";

/*
 * Whether Mark watched asks "When did you watch?" (#1213).
 *
 * Per browser rather than per account: it is about how this device is used
 * (a phone on the sofa marks things as they finish), and needs no request.
 * Off by default, which is to say the dialog asks, as it always has. With it
 * on, a single film or episode is logged as watched just now, and the toast
 * offers Undo and Change date; a whole season still asks.
 *
 * Only the read is here, as it is on every Mark watched in the first load;
 * changing it is Settings' (`watchDatePreference.ts`).
 */
export const SKIP_WATCH_DATE_KEY = storageKeys.skipWatchDate;

/** True unless the reader has chosen to skip the dialog. */
export function shouldAskWatchDate(): boolean {
  try {
    return localStorage.getItem(SKIP_WATCH_DATE_KEY) !== "1";
  } catch {
    return true;
  }
}

/**
 * The one way every single-title Mark watched decides: open the dialog, or
 * log the watch as just now.
 */
export function askOrLogNow(ask: () => void, logNow: (when: { watchedAt: string }) => void): void {
  if (shouldAskWatchDate()) ask();
  else logNow({ watchedAt: new Date().toISOString() });
}
