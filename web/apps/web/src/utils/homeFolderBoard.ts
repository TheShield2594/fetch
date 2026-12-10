/**
 * The Home folders board's moves, kept pure so they can be tested without a
 * DOM: a folder tile moved within its row or into another one.
 */

import type { Collection } from "../api";

/** A place on the board: a row, and an index among its folders. */
export type BoardSpot = { rowId: string; index: number };

/**
 * `rows` with the folder at `from` moved to `to`. `to.index` is where it lands
 * in the target row as that row reads *before* the move, so dropping a tile on
 * the one after it in its own row leaves it where it was. Anything that names
 * no row or folder returns `rows` unchanged.
 */
export function moveFolder(rows: readonly Collection[], from: BoardSpot, to: BoardSpot): Collection[] {
  const source = rows.find((row) => row.id === from.rowId);
  const target = rows.find((row) => row.id === to.rowId);
  const folder = source?.folders[from.index];
  if (!source || !target || !folder) return [...rows];
  if (source.id === target.id) {
    let index = Math.max(0, Math.min(to.index, source.folders.length));
    if (index > from.index) index -= 1;
    if (index === from.index) return [...rows];
    const folders = source.folders.filter((_, i) => i !== from.index);
    folders.splice(index, 0, folder);
    return rows.map((row) => (row.id === source.id ? { ...row, folders } : row));
  }
  // A folder's id only has to be unique in its row; one moving in beside a
  // namesake gets a new one rather than two tiles answering to it.
  const moved = target.folders.some((f) => f.id === folder.id) ? { ...folder, id: `${folder.id}-${Date.now().toString(36)}` } : folder;
  const index = Math.max(0, Math.min(to.index, target.folders.length));
  return rows.map((row) => {
    if (row.id === source.id) return { ...row, folders: row.folders.filter((_, i) => i !== from.index) };
    if (row.id === target.id) {
      const folders = [...row.folders];
      folders.splice(index, 0, moved);
      return { ...row, folders };
    }
    return row;
  });
}

/** A tile shape's CSS aspect ratio, as the TV draws it. */
export const TILE_ASPECT: Record<"POSTER" | "LANDSCAPE" | "SQUARE", string> = {
  POSTER: "2 / 3",
  LANDSCAPE: "16 / 9",
  SQUARE: "1 / 1",
};
