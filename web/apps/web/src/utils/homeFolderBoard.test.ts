import { describe, expect, it } from "vitest";
import type { Collection } from "../api";
import { moveFolder } from "./homeFolderBoard";

const folder = (id: string) => ({ id, title: id, sources: [] }) as unknown as Collection["folders"][number];
const rows = [
  { id: "a", title: "A", folders: [folder("1"), folder("2"), folder("3")] },
  { id: "b", title: "B", folders: [folder("4"), folder("1")] },
] as unknown as Collection[];
const ids = (list: Collection[], rowId: string) => list.find((r) => r.id === rowId)!.folders.map((f) => f.id);

describe("moveFolder", () => {
  it("moves a folder forwards and backwards within its row", () => {
    expect(ids(moveFolder(rows, { rowId: "a", index: 0 }, { rowId: "a", index: 3 }), "a")).toEqual(["2", "3", "1"]);
    expect(ids(moveFolder(rows, { rowId: "a", index: 2 }, { rowId: "a", index: 0 }), "a")).toEqual(["3", "1", "2"]);
  });

  it("leaves a row alone when a tile is dropped on the one after it", () => {
    expect(ids(moveFolder(rows, { rowId: "a", index: 0 }, { rowId: "a", index: 1 }), "a")).toEqual(["1", "2", "3"]);
  });

  it("moves a folder into another row, renaming an id it would share there", () => {
    const moved = moveFolder(rows, { rowId: "a", index: 0 }, { rowId: "b", index: 0 });
    expect(ids(moved, "a")).toEqual(["2", "3"]);
    const b = ids(moved, "b");
    expect(b).toHaveLength(3);
    expect(b[0]).toMatch(/^1-/);
    expect(b.slice(1)).toEqual(["4", "1"]);

    const plain = moveFolder(rows, { rowId: "a", index: 1 }, { rowId: "b", index: 99 });
    expect(ids(plain, "b")).toEqual(["4", "1", "2"]);
  });

  it("returns the rows unchanged for a spot that names nothing", () => {
    expect(moveFolder(rows, { rowId: "x", index: 0 }, { rowId: "a", index: 0 })).toEqual(rows);
    expect(moveFolder(rows, { rowId: "a", index: 9 }, { rowId: "b", index: 0 })).toEqual(rows);
  });
});
