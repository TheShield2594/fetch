import { act, renderHook, waitFor } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { ApiError } from "../../api";
import { mergeKeys } from "./merge";
import { useVersionedDocument, type VersionedDocument } from "./useVersionedDocument";

type Doc = Record<string, unknown>;

const conflictError = () => new ApiError("changed", 412, "version_conflict");

function setup(load: () => Promise<VersionedDocument<Doc>>, save: (doc: Doc, version: number) => Promise<VersionedDocument<Doc>>) {
  const onSaved = vi.fn();
  const hook = renderHook(() =>
    useVersionedDocument<Doc>({
      resetKey: "p1",
      initial: {},
      load,
      save,
      merge: mergeKeys,
      loadErrorMessage: "load failed",
      saveErrorMessage: "save failed",
      onSaved,
    })
  );
  return { ...hook, onSaved };
}

describe("useVersionedDocument", () => {
  it("loads, tracks unsaved edits, and saves against the loaded version", async () => {
    const load = vi.fn(async () => ({ doc: { a: 1 }, version: 2 }));
    const save = vi.fn(async (doc: Doc, version: number) => ({ doc, version: version + 1 }));
    const { result, onSaved } = setup(load, save);
    await waitFor(() => expect(result.current.loading).toBe(false));

    expect(result.current.doc).toEqual({ a: 1 });
    act(() => result.current.change((d) => ({ ...d, a: 2 })));
    expect(result.current.dirty).toBe(true);
    act(() => result.current.change({ a: 1 }));
    expect(result.current.dirty).toBe(false);

    act(() => result.current.change({ a: 3 }));
    await act(() => result.current.save());
    expect(save).toHaveBeenCalledWith({ a: 3 }, 2);
    expect(result.current.version).toBe(3);
    expect(result.current.dirty).toBe(false);
    expect(result.current.saved).toBe(true);
    expect(onSaved).toHaveBeenCalledTimes(1);
  });

  it("discards back to what was loaded without asking the server", async () => {
    const load = vi.fn(async () => ({ doc: { a: 1 }, version: 1 }));
    const { result } = setup(load, vi.fn());
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => result.current.change({ a: 5 }));
    act(() => result.current.discard());
    expect(result.current.doc).toEqual({ a: 1 });
    expect(load).toHaveBeenCalledTimes(1);
  });

  it("merges and retries on a 412, then asks only about keys changed on both sides", async () => {
    const load = vi
      .fn<() => Promise<VersionedDocument<Doc>>>()
      .mockResolvedValueOnce({ doc: { a: 1, b: 1 }, version: 1 })
      .mockResolvedValueOnce({ doc: { a: 1, b: 2, tv: true }, version: 2 })
      .mockResolvedValueOnce({ doc: { a: 9, b: 2, tv: true }, version: 3 });
    const save = vi
      .fn<(doc: Doc, version: number) => Promise<VersionedDocument<Doc>>>()
      .mockRejectedValueOnce(conflictError())
      .mockRejectedValueOnce(conflictError())
      .mockImplementation(async (doc, version) => ({ doc, version: version + 1 }));
    const { result } = setup(load, save);
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.change({ a: 5, b: 1 }));
    await act(() => result.current.save());

    // First retry merged cleanly (b and tv are theirs), second met a change to `a` itself.
    expect(save.mock.calls[1]).toEqual([{ a: 5, b: 2, tv: true }, 2]);
    expect(result.current.conflict).toEqual({ labels: ["a"] });
    expect(result.current.doc).toEqual({ a: 5, b: 2, tv: true });
    expect(save).toHaveBeenCalledTimes(2);

    await act(() => result.current.resolveConflict("theirs"));
    expect(save.mock.calls[2]).toEqual([{ a: 9, b: 2, tv: true }, 3]);
    expect(result.current.conflict).toBeNull();
    expect(result.current.version).toBe(4);
  });

  it("gives up, keeping the edits, when every retry meets yet another save", async () => {
    let version = 1;
    const load = vi.fn(async () => ({ doc: { a: 1, n: version }, version: version++ }));
    const save = vi.fn(async () => {
      throw conflictError();
    });
    const { result } = setup(load, save);
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.change((d) => ({ ...d, a: 2 })));
    await act(() => result.current.save());

    expect(save).toHaveBeenCalledTimes(4);
    expect(result.current.saveError).toMatch(/kept changing/);
    expect(result.current.doc.a).toBe(2);
  });

  it("shows any other failure as it is", async () => {
    const { result } = setup(
      async () => ({ doc: {}, version: 0 }),
      async () => {
        throw new ApiError("Too big", 413);
      }
    );
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => result.current.change({ a: 1 }));
    await act(() => result.current.save());
    expect(result.current.saveError).toBe("Too big");
    expect(result.current.doc).toEqual({ a: 1 });
  });
});
