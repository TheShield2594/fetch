import type { ListItemWithMeta } from "../api";
import { itemName } from "./listArrangement";

/*
 * One list as a file another service reads (#1264), built from the items the
 * list view already has: an IMDb-style list export, which the app's own
 * `imdb-list` import reads back (Const and Title Type), a Letterboxd import
 * file, or plain text to paste. The caller passes the items in the order the
 * file should follow.
 */

/** A CSV field per RFC 4180: quoted when it holds a comma, a quote or a line break. */
export function csvField(value: string | number | null | undefined): string {
  const text = value == null ? "" : String(value);
  return /[",\r\n]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text;
}

const csv = (rows: readonly (readonly (string | number | null | undefined)[])[]) =>
  rows.map((row) => row.map(csvField).join(",")).join("\r\n") + "\r\n";

const yearOf = (item: ListItemWithMeta) => item.metadata?.year ?? null;

/** Only an IMDb id (`tt…`) means anything to IMDb or Letterboxd. */
const imdbIdOf = (item: ListItemWithMeta) => (/^tt\d+$/.test(item.imdbId) ? item.imdbId : "");

/** `Position,Const,Title,Title Type,Year`, Title Type `movie` or `tvSeries`. */
export function toImdbCsv(items: readonly ListItemWithMeta[]): string {
  return csv([
    ["Position", "Const", "Title", "Title Type", "Year"],
    ...items.map((item, index) => [
      index + 1,
      imdbIdOf(item),
      itemName(item),
      item.type === "series" ? "tvSeries" : "movie",
      yearOf(item),
    ]),
  ]);
}

/**
 * `imdbID,Title,Year`, Letterboxd's import format. Shows go in too: Letterboxd
 * skips what it can't match, and a title without an IMDb id is matched on its
 * name and year.
 */
export function toLetterboxdCsv(items: readonly ListItemWithMeta[]): string {
  return csv([["imdbID", "Title", "Year"], ...items.map((item) => [imdbIdOf(item), itemName(item), yearOf(item)])]);
}

/** One title a line: `Name (Year)`, or the name alone when the year isn't known. */
export function toPlainText(items: readonly ListItemWithMeta[]): string {
  return items
    .map((item) => {
      const year = yearOf(item);
      return year ? `${itemName(item)} (${year})` : itemName(item);
    })
    .join("\n");
}

/** A file name from the list's name: what a file system refuses taken out. */
export function exportFileName(listName: string, extension: string): string {
  const base = listName
    // eslint-disable-next-line no-control-regex -- control characters are what is being removed
    .replace(/[\\/:*?"<>|\u0000-\u001f\u007f]/g, "")
    .replace(/\s+/g, " ")
    .trim()
    .replace(/^\.+/, "")
    .slice(0, 100)
    .trim();
  return `${base || "list"}.${extension}`;
}

/** Hands `contents` to the browser as a download named `fileName`. */
export function downloadFile(contents: string, fileName: string, type: string): void {
  const url = URL.createObjectURL(new Blob([contents], { type }));
  const a = document.createElement("a");
  a.href = url;
  a.download = fileName;
  a.click();
  URL.revokeObjectURL(url);
}
