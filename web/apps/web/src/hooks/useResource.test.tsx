import { act, renderHook, waitFor } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { useResource } from "./useResource";

type Deferred<T> = { promise: Promise<T>; resolve: (value: T) => void; reject: (error: unknown) => void };
const deferred = <T,>(): Deferred<T> => {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
};

describe("useResource", () => {
  it("loads on mount, then holds the answer", async () => {
    const load = async () => "answer";
    const { result } = renderHook(() => useResource(load, "Couldn't load"));

    expect(result.current).toMatchObject({ data: undefined, loading: true, error: null });
    await waitFor(() => expect(result.current).toMatchObject({ data: "answer", loading: false, error: null }));
  });

  it("says a failure in people's words, and clears it while a retry runs", async () => {
    const answers = [deferred<string>(), deferred<string>()];
    let call = 0;
    const load = () => answers[call++]!.promise;
    const { result } = renderHook(() => useResource(load, "Couldn't load"));

    // A programming error is not shown as it is: the fallback is.
    await act(async () => answers[0]!.reject(new TypeError("x is undefined")));
    vi.spyOn(console, "error").mockImplementation(() => {});
    expect(result.current).toMatchObject({ data: undefined, loading: false, error: "Couldn't load" });

    act(() => result.current.reload());
    expect(result.current).toMatchObject({ loading: true, error: null });

    await act(async () => answers[1]!.resolve("second"));
    expect(result.current).toMatchObject({ data: "second", loading: false, error: null });
  });

  it("words a failure with the caller's own function when given one", async () => {
    const load = async () => {
      throw new Error("429");
    };
    const word = (err: unknown) => `Couldn't load: ${(err as Error).message}`;
    const { result } = renderHook(() => useResource(load, word));

    await waitFor(() => expect(result.current).toMatchObject({ loading: false, error: "Couldn't load: 429" }));
  });

  it("keeps the last answer on screen while a reload runs, and after it fails", async () => {
    const answers = [deferred<string>(), deferred<string>()];
    let call = 0;
    const load = () => answers[call++]!.promise;
    const { result } = renderHook(() => useResource(load, "Couldn't load"));
    await act(async () => answers[0]!.resolve("first"));

    act(() => result.current.reload());
    expect(result.current).toMatchObject({ data: "first", loading: true });

    await act(async () => answers[1]!.reject(new Error("The server is down")));
    expect(result.current).toMatchObject({ data: "first", loading: false, error: "The server is down" });
  });

  it("drops an older answer that arrives after a newer question was asked", async () => {
    const first = deferred<string>();
    const second = deferred<string>();
    const signals: AbortSignal[] = [];
    const { result, rerender } = renderHook(
      ({ load }) => useResource(load, "Couldn't load"),
      {
        initialProps: {
          load: (signal: AbortSignal) => {
            signals.push(signal);
            return first.promise;
          },
        },
      }
    );

    rerender({ load: () => second.promise });
    expect(signals[0]!.aborted).toBe(true);

    await act(async () => second.resolve("new"));
    await act(async () => first.resolve("old"));
    expect(result.current.data).toBe("new");
  });

  it("lets the page change what it loaded without asking again", async () => {
    const load = vi.fn(async () => ["a", "b"]);
    const { result } = renderHook(() => useResource(load, "Couldn't load"));
    await waitFor(() => expect(result.current.data).toEqual(["a", "b"]));

    act(() => result.current.setData((prev) => prev?.filter((item) => item !== "a")));
    expect(result.current).toMatchObject({ data: ["b"], loading: false, error: null });
    expect(load).toHaveBeenCalledTimes(1);
  });

  it("aborts on unmount and sets nothing afterwards", async () => {
    const answer = deferred<string>();
    let signal: AbortSignal | undefined;
    const load = (s: AbortSignal) => {
      signal = s;
      return answer.promise;
    };
    const { unmount } = renderHook(() => useResource(load, "Couldn't load"));

    unmount();
    expect(signal?.aborted).toBe(true);
    const errors = vi.spyOn(console, "error").mockImplementation(() => {});
    await act(async () => answer.resolve("late"));
    expect(errors).not.toHaveBeenCalled();
  });
});
