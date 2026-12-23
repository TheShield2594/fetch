import { createElement, lazy, type ComponentProps, type ComponentType, type LazyExoticComponent } from "react";
import { storageKeys } from "./cacheKeys";
import { trackLoad } from "./pageSettled";

/**
 * A page's code failed to arrive: a dropped connection, or a chunk an upgrade
 * replaced (its old name now answers 404). Tagged so the error boundary can
 * tell it from a page that threw while rendering (#1060).
 */
export class ChunkLoadError extends Error {
  constructor(cause: unknown) {
    super(cause instanceof Error ? cause.message : "A part of the app failed to load", { cause });
    this.name = "ChunkLoadError";
  }
}

export const isChunkLoadError = (error: unknown): error is ChunkLoadError => error instanceof ChunkLoadError;

/** Each wrapper whose import failed, and how to give it a fresh one. */
const failed = new Set<() => void>();

/**
 * `React.lazy`, but one whose failed import can be tried again.
 *
 * `lazy()` keeps a rejected import for good: every later render throws the
 * same error, so an error boundary's "Try again" could never bring a page
 * back after its chunk failed once (#1060). This wrapper swaps in a fresh
 * `lazy()` when `retryFailedImports` is called, and only then: swapping on
 * the failure itself would make the next render import again at once, a
 * loop of requests instead of an error the user can see.
 */
// `any`, as `React.lazy`'s own signature has it: the props of a component
// type are contravariant, so nothing narrower accepts every page.
// eslint-disable-next-line @typescript-eslint/no-explicit-any
export function lazyWithRetry<T extends ComponentType<any>>(load: () => Promise<{ default: T }>): T {
  const fresh = (): LazyExoticComponent<T> =>
    lazy(() =>
      trackLoad(load()).catch((error: unknown) => {
        failed.add(reset);
        throw new ChunkLoadError(error);
      })
    );
  let current = fresh();
  const reset = () => {
    current = fresh();
  };
  function Retrying(props: ComponentProps<T>) {
    return createElement(current, props);
  }
  return Retrying as unknown as T;
}

/**
 * Gives every wrapper whose import failed a fresh one, so the next render
 * imports it again. Whether anything was waiting for that.
 */
export const retryFailedImports = (): boolean => {
  if (failed.size === 0) return false;
  for (const reset of failed) reset();
  failed.clear();
  return true;
};

const RELOAD_KEY = storageKeys.chunkReloadAt;
/** A reload for a missing chunk within this long of the last one is a loop, not a fix. */
const RELOAD_GUARD_MS = 60_000;

/**
 * Reloads the page to fetch the current build, unless that was just done for
 * the same reason. A chunk that is still missing after a reload is a broken
 * deploy, and reloading again would only spin. Whether it reloaded.
 */
export const reloadForChunkOnce = (now = Date.now()): boolean => {
  try {
    const last = Number(window.sessionStorage.getItem(RELOAD_KEY));
    if (Number.isFinite(last) && now - last < RELOAD_GUARD_MS) return false;
    window.sessionStorage.setItem(RELOAD_KEY, String(now));
  } catch {
    // No storage (a private window, blocked site data): no way to tell a
    // loop from a first reload, so leave it to the Reload button.
    return false;
  }
  window.location.reload();
  return true;
};
