import { describe, expect, it } from "vitest";
import type { CatalogList } from "../api";
import { isShownList, LIST_TINTS, listDisplayName, listTint, orderListsForRail } from "./sidebar-data";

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
  it("leads with the watchlist and the collection, then keeps the server's order for the rest", () => {
    // The server's order is the one arranged on the Lists index (#1005), so
    // Zombies before Anime stays that way rather than going by name.
    const ordered = orderListsForRail([
      list({ id: "z", name: "Zombies", kind: "custom" }),
      list({ id: "c", name: "Collection", kind: "collection" }),
      list({ id: "a", name: "Anime", kind: "custom" }),
      list({ id: "w", name: "Watchlist", kind: "watchlist" }),
    ]);

    expect(ordered.map((l) => l.name)).toEqual(["Watchlist", "Collection", "Zombies", "Anime"]);
  });

  it("does not reorder the array it was handed", () => {
    const input = [list({ id: "z", name: "Zombies" }), list({ id: "w", kind: "watchlist" })];
    orderListsForRail(input);
    expect(input.map((l) => l.id)).toEqual(["z", "w"]);
  });
});

describe("isShownList", () => {
  // The rule the rail and the Lists index share (#991): the collection is
  // nobody's to make or fill by hand, so while it is empty there is nothing
  // to show on it — every other list is someone's, at any count.
  it("hides the collection only while it is empty", () => {
    expect(isShownList(list({ kind: "collection", itemCount: 0 }))).toBe(false);
    expect(isShownList(list({ kind: "collection", itemCount: 1 }))).toBe(true);
  });

  it("shows the lists someone made or adds to, whatever their count", () => {
    expect(isShownList(list({ kind: "watchlist", itemCount: 0 }))).toBe(true);
    expect(isShownList(list({ kind: "custom", itemCount: 0 }))).toBe(true);
    expect(isShownList(list({ kind: "custom", itemCount: 5 }))).toBe(true);
  });
});

describe("listDisplayName", () => {
  // "Collection" also names TV Home folders and franchises; the built-in
  // list holds what you've marked owned, so under its default name that is
  // what it is called (#991). A renamed name is the owner's words.
  it("calls the default collection Owned", () => {
    expect(listDisplayName(list({ name: "Collection", kind: "collection" }))).toBe("Owned");
  });

  it("shows a renamed collection and every other list as named", () => {
    expect(listDisplayName(list({ name: "My discs", kind: "collection" }))).toBe("My discs");
    expect(listDisplayName(list({ name: "Movie Night", kind: "custom" }))).toBe("Movie Night");
    expect(listDisplayName(list({ name: "Watchlist", kind: "watchlist" }))).toBe("Watchlist");
  });
});
