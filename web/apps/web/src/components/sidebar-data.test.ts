import { describe, expect, it } from "vitest";
import type { CatalogList } from "../api";
import { LIST_TINTS, listTint, orderListsForRail } from "./sidebar-data";
import { at } from "../test/present";

const list = (over: Partial<CatalogList> = {}): CatalogList => ({
  id: "l1",
  name: "Watchlist",
  kind: "custom",
  itemCount: 0,
  ...over,
});


describe("listTint", () => {
  /*
   * The two lists every profile has are the ones worth recognising across
   * installs — a green watchlist should be a green watchlist on someone else's
   * screen too.
   */
  it("gives the two built-in lists a fixed colour each", () => {
    expect(listTint(list({ kind: "watchlist" }))).toBe("var(--tint-green)");
    expect(listTint(list({ kind: "collection" }))).toBe("var(--tint-blue)");
    // And neither is in the pool the custom lists draw from, so a custom list
    // can never be mistaken for one of them.
    expect(LIST_TINTS).not.toContain("var(--tint-green)" as never);
    expect(LIST_TINTS).not.toContain("var(--tint-blue)" as never);
  });

  it("hashes a custom list to a stable colour out of the palette", () => {
    const a = listTint(list({ id: "abc", kind: "custom" }));
    expect(LIST_TINTS).toContain(a as (typeof LIST_TINTS)[number]);
    expect(listTint(list({ id: "abc", kind: "custom" }))).toBe(a);
  });

  /*
   * Hashing the id rather than the name is the whole point: the dot is the
   * list's identity, and renaming a list does not make it a different list.
   */
  it("keeps a renamed list's colour, because it is the same list", () => {
    const before = listTint(list({ id: "abc", name: "Movie Night", kind: "custom" }));
    const after = listTint(list({ id: "abc", name: "Friday Films", kind: "custom" }));
    expect(after).toBe(before);
  });
});

describe("orderListsForRail", () => {
  it("leads with the watchlist and the collection, then sorts the rest by name", () => {
    const ordered = orderListsForRail([
      list({ id: "z", name: "Zombies", kind: "custom" }),
      list({ id: "c", name: "Collection", kind: "collection" }),
      list({ id: "a", name: "Anime", kind: "custom" }),
      list({ id: "w", name: "Watchlist", kind: "watchlist" }),
    ]);

    expect(ordered.map((l) => l.name)).toEqual(["Watchlist", "Collection", "Anime", "Zombies"]);
  });

  it("does not reorder the array it was handed", () => {
    const input = [list({ id: "z", name: "Zombies" }), list({ id: "w", kind: "watchlist" })];
    orderListsForRail(input);
    expect(input.map((l) => l.id)).toEqual(["z", "w"]);
  });
});
