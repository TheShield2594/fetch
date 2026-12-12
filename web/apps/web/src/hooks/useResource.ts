import { type Dispatch, type SetStateAction, useCallback, useEffect, useMemo, useState } from "react";
import { userMessage } from "../utils/userMessage";

export type Resource<T> = {
  /** The last answer that arrived; kept while a reload runs and after a reload fails. */
  data: T | undefined;
  /** Why the newest request failed, for a person; null while it runs or once it answered. */
  error: string | null;
  /** True while the newest request is out, including a reload behind `data`. */
  loading: boolean;
  /** Asks again. Leaves `data` where it is until the new answer arrives. */
  reload: () => void;
  /**
   * Changes `data` in place, for a page that edits what it loaded (renames a
   * row, drops a deleted one) without asking again. A request still out lands
   * over it, as any newer answer does.
   */
  setData: Dispatch<SetStateAction<T | undefined>>;
};

/**
 * One fetch's loading, error and answer (#1438), for a page or panel that asks
 * one question when it opens.
 *
 * Each page used to keep its own `loading`, `error` and data with `useState`
 * and fetch in an effect, each a little differently: a retry that didn't clear
 * the error, an answer set on a component that had already gone. Here:
 *
 * - `load` runs on mount, whenever it changes (wrap it in `useCallback` with
 *   what it reads), and on `reload()`. It gets an `AbortSignal`, which is
 *   aborted when a newer request starts or the component unmounts; an answer
 *   to an aborted request is dropped, so nothing is set after unmount and an
 *   older answer never lands over a newer one.
 * - A failure is said with `userMessage(err, message)`, or by `message(err)`
 *   when it is a function (keep that one stable too, as for `load`).
 * - `data` is never cleared by a reload, so a page that has an answer keeps
 *   showing it. Draw the spinner and the error card only while `data` is
 *   undefined, and a background reload can't blank the page.
 *
 * Nothing is set synchronously in the effect: `loading` is worked out from
 * which request last settled, not kept as a flag of its own.
 */
export function useResource<T>(
  load: (signal: AbortSignal) => Promise<T>,
  message: string | ((err: unknown) => string)
): Resource<T> {
  const [attempt, setAttempt] = useState(0);
  // One object per question asked: a new `load` or a reload is a new one.
  const request = useMemo(() => ({ load, attempt }), [load, attempt]);
  const [data, setData] = useState<T | undefined>(undefined);
  const [settled, setSettled] = useState<{ request: object; error: string | null } | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    request.load(controller.signal).then(
      (value) => {
        if (controller.signal.aborted) return;
        setData(value);
        setSettled({ request, error: null });
      },
      (err: unknown) => {
        if (controller.signal.aborted) return;
        setSettled({ request, error: typeof message === "function" ? message(err) : userMessage(err, message) });
      }
    );
    return () => controller.abort();
  }, [request, message]);

  const reload = useCallback(() => setAttempt((n) => n + 1), []);
  const loading = settled?.request !== request;
  return { data, error: loading ? null : (settled?.error ?? null), loading, reload, setData };
}
