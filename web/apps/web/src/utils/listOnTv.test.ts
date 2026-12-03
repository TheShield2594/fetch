import { describe, expect, it } from "vitest";
import type { Collection } from "../api";
import { isListOnHome, withListOnHome, withoutListOnHome, withStremioCatalog } from "./listOnTv";

const LIST = { id: "44444444-4444-4444-8444-444444444444", name: "Family night" };

const row = (id: string, folders: Collection["folders"]): Collection => ({ id, title: id, folders });

const BUILT_ON_TV = row("tv", [
  { id: "f1", title: "Mixed", sources: [{ provider: "fetch", listId: LIST.id }, { provider: "trakt", traktListId: 7 }] },
  // The TV may write the provider in capitals; the type only knows the lower-case form.
  { id: "f2", title: "Just it", sources: [{ provider: "FETCH" as "fetch", listId: LIST.id }] },
  { id: "f3", title: "Empty on purpose", sources: [] },
]);

describe("listOnTv", () => {
  it("adds the list as a folder row named after it, the way the Home folders editor builds one", () => {
    const before = [row("other", [])];
    const after = withListOnHome(before, LIST);

    expect(after).toHaveLength(2);
    expect(after[0]).toBe(before[0]);
    expect(after[1]).toMatchObject({
      title: "Family night",
      viewMode: "TABBED_GRID",
      folders: [{ title: "Family night", sources: [{ provider: "fetch", listId: LIST.id, title: "Family night" }] }],
    });
    expect(isListOnHome(after, LIST.id)).toBe(true);
  });

  it("adds nothing when the list is already on Home, however it got there", () => {
    const before = [BUILT_ON_TV];
    expect(isListOnHome(before, LIST.id)).toBe(true);
    expect(withListOnHome(before, LIST)).toBe(before);
  });

  it("removes the row it added whole", () => {
    const added = withListOnHome([row("other", [])], LIST);
    expect(withoutListOnHome(added, LIST.id)).toEqual([row("other", [])]);
  });

  it("takes only the list out of a row someone built around it", () => {
    const after = withoutListOnHome([BUILT_ON_TV, row("other", [])], LIST.id);

    expect(isListOnHome(after, LIST.id)).toBe(false);
    // The folder left empty by it goes; one that was empty already, and the other sources, stay.
    expect(after).toEqual([
      row("tv", [
        { id: "f1", title: "Mixed", sources: [{ provider: "trakt", traktListId: 7 }] },
        { id: "f3", title: "Empty on purpose", sources: [] },
      ]),
      row("other", []),
    ]);
  });

  it("switches the list's Stremio catalog without touching the others", () => {
    const enabled = ["popular-movies", `list:${LIST.id}`, "list:someone-else"];
    expect(withStremioCatalog(enabled, LIST.id, false)).toEqual(["popular-movies", "list:someone-else"]);
    expect(withStremioCatalog(["popular-movies"], LIST.id, true)).toEqual(["popular-movies", `list:${LIST.id}`]);
    // On twice is still one entry.
    expect(withStremioCatalog(enabled, LIST.id, true)).toEqual(["popular-movies", "list:someone-else", `list:${LIST.id}`]);
  });
});
