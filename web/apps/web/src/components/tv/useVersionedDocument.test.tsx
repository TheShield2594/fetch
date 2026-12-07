import { act, renderHook, waitFor } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { ApiError } from "../../api";
import { mergeKeys, type MergePrefer, type MergeResult } from "./merge";
import { useVersionedDocument, type VersionedDocument } from "./useVersionedDocument";

type Doc = Record<string, unknown>;

const conflictError = () => new ApiError("changed", 412, "version_conflict");

function setup(
  load: () => Promise<VersionedDocument<Doc>>,
  save: (doc: Doc, version: number) => Promise<VersionedDocument<Doc>>,
  refuse?: (doc: Doc, base: Doc) => string | null,
  merge: (base: Doc, mine: Doc, theirs: Doc, prefer: MergePrefer) => MergeResult<Doc> = mergeKeys
) {
  const onSaved = vi.fn();
  const hook = renderHook(() =>
    useVersionedDocument<Doc>({
      resetKey: "p1",
      initial: {},
      load,
      save,
      merge,
      loadErrorMessage: "load failed",
      saveErrorMessage: "save failed",
      onSaved,
      refuse,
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

  it("drops work started before the edits were thrown away, but not work started before a save", async () => {
    const load = vi.fn(async () => ({ doc: { a: 1 }, version: 2 }));
    const save = vi.fn(async (doc: Doc, version: number) => ({ doc, version: version + 1 }));
    const { result } = setup(load, save);
    await waitFor(() => expect(result.current.loading).toBe(false));

    const beforeDiscard = result.current.edits;
    act(() => result.current.change({ a: 2 }));
    act(() => result.current.discard());
    act(() => result.current.changeSince(beforeDiscard, (d) => ({ ...d, b: 1 })));
    expect(result.current.doc).toEqual({ a: 1 });
    expect(result.current.dirty).toBe(false);

    const beforeSave = result.current.edits;
    act(() => result.current.change({ a: 3 }));
    await act(() => result.current.save());
    act(() => result.current.changeSince(beforeSave, (d) => ({ ...d, b: 1 })));
    expect(result.current.doc).toEqual({ a: 3, b: 1 });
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

  it("takes the stored time of the copy a conflict was settled on, even when the save after it fails", async () => {
    const load = vi
      .fn<() => Promise<VersionedDocument<Doc>>>()
      .mockResolvedValueOnce({ doc: { a: 1 }, version: 1, updatedAt: "2026-12-07T10:00:00.000Z" })
      .mockResolvedValueOnce({ doc: { a: 9 }, version: 2, updatedAt: "2026-12-07T10:05:00.000Z" });
    const save = vi
      .fn<(doc: Doc, version: number) => Promise<VersionedDocument<Doc>>>()
      .mockRejectedValueOnce(conflictError())
      .mockRejectedValueOnce(new Error("offline"));
    const { result } = setup(load, save);
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.change({ a: 5 }));
    await act(() => result.current.save());
    expect(result.current.conflict).toEqual({ labels: ["a"] });
    expect(result.current.updatedAt).toBe("2026-12-07T10:00:00.000Z");

    await act(() => result.current.resolveConflict("mine"));
    expect(result.current.saveError).toBe("offline");
    expect(result.current.version).toBe(2);
    expect(result.current.updatedAt).toBe("2026-12-07T10:05:00.000Z");
  });

  it("asks again when a new conflict reads the same as one already shown (#1229)", async () => {
    // Every conflict gets the same label, as two dropped badge packs whose
    // addresses differ only in a hidden query can; the identities differ.
    const sameLabel = (base: Doc, mine: Doc, theirs: Doc, prefer: MergePrefer): MergeResult<Doc> => {
      const { merged, conflicts } = mergeKeys(base, mine, theirs, prefer);
      return { merged, conflicts: conflicts.map(() => "Stream badges: “example.com #00000000” left out"), conflictIds: conflicts };
    };
    const load = vi
      .fn<() => Promise<VersionedDocument<Doc>>>()
      .mockResolvedValueOnce({ doc: { a: 1, b: 1 }, version: 1 })
      .mockResolvedValueOnce({ doc: { a: 9, b: 9 }, version: 2 });
    const save = vi
      .fn<(doc: Doc, version: number) => Promise<VersionedDocument<Doc>>>()
      .mockRejectedValueOnce(conflictError())
      .mockImplementation(async (doc, version) => ({ doc, version: version + 1 }));
    const { result } = setup(load, save, undefined, sameLabel);
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.change({ a: 5, b: 1 }));
    await act(() => result.current.save());
    expect(result.current.conflict?.labels).toHaveLength(1);

    // A second conflict, named exactly like the first: still asked about, not saved unseen.
    act(() => result.current.change((d) => ({ ...d, b: 5 })));
    await act(() => result.current.resolveConflict("mine"));
    expect(result.current.conflict?.labels).toHaveLength(2);
    expect(save).toHaveBeenCalledTimes(1);

    await act(() => result.current.resolveConflict("mine"));
    expect(save.mock.calls[1]).toEqual([{ a: 5, b: 5 }, 2]);
    expect(result.current.conflict).toBeNull();
  });

  it("asks again, naming them, when edits made while it asked clash too", async () => {
    const load = vi
      .fn<() => Promise<VersionedDocument<Doc>>>()
      .mockResolvedValueOnce({ doc: { a: 1, b: 1 }, version: 1 })
      .mockResolvedValueOnce({ doc: { a: 9, b: 9 }, version: 2 });
    const save = vi
      .fn<(doc: Doc, version: number) => Promise<VersionedDocument<Doc>>>()
      .mockRejectedValueOnce(conflictError())
      .mockImplementation(async (doc, version) => ({ doc, version: version + 1 }));
    const { result } = setup(load, save);
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.change({ a: 5, b: 1 }));
    await act(() => result.current.save());
    expect(result.current.conflict).toEqual({ labels: ["a"] });

    // While the question is up, `b` is edited too, which the other device also changed.
    act(() => result.current.change((d) => ({ ...d, b: 5 })));
    await act(() => result.current.resolveConflict("mine"));
    expect(result.current.conflict).toEqual({ labels: ["a", "b"] });
    expect(save).toHaveBeenCalledTimes(1);

    await act(() => result.current.resolveConflict("mine"));
    expect(save.mock.calls[1]).toEqual([{ a: 5, b: 5 }, 2]);
    expect(result.current.conflict).toBeNull();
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

  it("keeps edits made while a save is in flight, on top of what was saved", async () => {
    const load = vi.fn(async () => ({ doc: { a: 1, b: 1 }, version: 1 }));
    let finish!: () => void;
    const save = vi.fn(
      (doc: Doc, version: number) =>
        new Promise<VersionedDocument<Doc>>((resolve) => {
          finish = () => resolve({ doc, version: version + 1 });
        })
    );
    const { result } = setup(load, save);
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.change({ a: 2, b: 1 }));
    let saving!: Promise<void>;
    act(() => {
      saving = result.current.save();
    });
    act(() => result.current.change((d) => ({ ...d, b: 3 })));
    await act(async () => {
      finish();
      await saving;
    });

    expect(save).toHaveBeenCalledWith({ a: 2, b: 1 }, 1);
    expect(result.current.version).toBe(2);
    expect(result.current.doc).toEqual({ a: 2, b: 3 });
    expect(result.current.dirty).toBe(true);
    // The newer edit isn't saved yet, so neither is the form.
    expect(result.current.saved).toBe(false);
  });

  // #1022: editors keyed on `loadedAt` start again when it moves, dropping
  // what is half typed in them; a save that changes nothing on screen
  // mustn't move it.
  it("leaves loadedAt alone after a save that changes nothing on screen, and moves it when one does", async () => {
    const load = vi.fn(async () => ({ doc: { a: 1 }, version: 1 }));
    let answer: (doc: Doc) => Doc = (doc) => doc;
    const save = vi.fn(async (doc: Doc, version: number) => ({ doc: answer(doc), version: version + 1 }));
    const { result } = setup(load, save);
    await waitFor(() => expect(result.current.loading).toBe(false));
    const loaded = result.current.loadedAt;

    act(() => result.current.change({ a: 2 }));
    await act(() => result.current.save());
    expect(result.current.loadedAt).toBe(loaded);

    // The server tidies what it was sent: the screen changes, so editors start again.
    answer = (doc) => ({ ...doc, normalised: true });
    act(() => result.current.change({ a: 3 }));
    await act(() => result.current.save());
    expect(result.current.doc).toEqual({ a: 3, normalised: true });
    expect(result.current.loadedAt).toBe(loaded + 1);
  });

  it("merges edits made during a request that met a 412 into the retry", async () => {
    const load = vi
      .fn<() => Promise<VersionedDocument<Doc>>>()
      .mockResolvedValueOnce({ doc: { a: 1, b: 1 }, version: 1 })
      .mockResolvedValueOnce({ doc: { a: 1, b: 1, tv: true }, version: 2 });
    let reject!: () => void;
    const save = vi
      .fn<(doc: Doc, version: number) => Promise<VersionedDocument<Doc>>>()
      .mockImplementationOnce(
        () =>
          new Promise((_resolve, rejectSave) => {
            reject = () => rejectSave(conflictError());
          })
      )
      .mockImplementation(async (doc, version) => ({ doc, version: version + 1 }));
    const { result } = setup(load, save);
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.change({ a: 2, b: 1 }));
    let saving!: Promise<void>;
    act(() => {
      saving = result.current.save();
    });
    act(() => result.current.change((d) => ({ ...d, b: 3 })));
    await act(async () => {
      reject();
      await saving;
    });

    expect(save.mock.calls[1]).toEqual([{ a: 2, b: 3, tv: true }, 2]);
    expect(result.current.doc).toEqual({ a: 2, b: 3, tv: true });
    expect(result.current.dirty).toBe(false);
  });

  it("doesn't send a merge the form would refuse, and keeps it on screen", async () => {
    // This device turns the mode on; another blanked the pattern meanwhile. Each is fine alone.
    const load = vi
      .fn()
      .mockResolvedValueOnce({ doc: { mode: "best", pattern: "1080p" }, version: 1 })
      .mockResolvedValueOnce({ doc: { mode: "best", pattern: "" }, version: 2 });
    const save = vi.fn().mockRejectedValueOnce(conflictError());
    const refuse = (doc: Doc) => (doc.mode === "regex" && doc.pattern === "" ? "Fix the pattern first." : null);
    const { result } = setup(load, save, refuse);
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.change((d) => ({ ...d, mode: "regex" })));
    await act(() => result.current.save());
    expect(save).toHaveBeenCalledTimes(1);
    expect(result.current.saveError).toBe("Fix the pattern first.");
    expect(result.current.doc).toEqual({ mode: "regex", pattern: "" });
    expect(result.current.dirty).toBe(true);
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
