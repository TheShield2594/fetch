import { describe, expect, it } from "vitest";
import type { ListItemWithMeta } from "../api";
import { csvField, exportFileName, toImdbCsv, toLetterboxdCsv, toPlainText } from "./listExport";

const item = (
  imdbId: string,
  name: string | null,
  { type = "movie", year = 2001, title }: { type?: "movie" | "series"; year?: number | null; title?: string } = {}
): ListItemWithMeta => ({
  listId: "l-1",
  type,
  imdbId,
  addedAt: "2026-01-01T00:00:00.000Z",
  ...(title !== undefined ? { title } : {}),
  metadata: name === null ? null : { name, poster: null, year, genres: [], rating: null },
});

describe("csvField", () => {
  it("leaves a plain field alone and quotes commas, quotes and line breaks", () => {
    expect(csvField("Alien")).toBe("Alien");
    expect(csvField("Crouching Tiger, Hidden Dragon")).toBe('"Crouching Tiger, Hidden Dragon"');
    expect(csvField('The "Burbs"')).toBe('"The ""Burbs"""');
    expect(csvField("Line\nbreak")).toBe('"Line\nbreak"');
    expect(csvField(null)).toBe("");
    expect(csvField(1979)).toBe("1979");
  });
});

describe("toImdbCsv", () => {
  it("writes IMDb's list header, a 1-based position and the title type", () => {
    const csv = toImdbCsv([item("tt0078748", "Alien", { year: 1979 }), item("tt0903747", "Breaking Bad", { type: "series", year: 2008 })]);

    expect(csv).toBe(
      "Position,Const,Title,Title Type,Year\r\n" +
        "1,tt0078748,Alien,movie,1979\r\n" +
        "2,tt0903747,Breaking Bad,tvSeries,2008\r\n"
    );
  });

  it("quotes a name with a comma or a quote, and leaves a missing year empty", () => {
    const csv = toImdbCsv([item("tt0190332", 'Crouching Tiger, "Hidden" Dragon', { year: null })]);

    expect(csv.split("\r\n")[1]).toBe('1,tt0190332,"Crouching Tiger, ""Hidden"" Dragon",movie,');
  });

  it("falls back to the title kept when the title was added", () => {
    const csv = toImdbCsv([item("tt0000001", null, { title: "Still loading" })]);

    expect(csv.split("\r\n")[1]).toBe("1,tt0000001,Still loading,movie,");
  });
});

describe("toLetterboxdCsv", () => {
  it("writes Letterboxd's import header, shows included", () => {
    const csv = toLetterboxdCsv([item("tt0078748", "Alien", { year: 1979 }), item("tt0903747", "Breaking Bad", { type: "series", year: 2008 })]);

    expect(csv).toBe("imdbID,Title,Year\r\ntt0078748,Alien,1979\r\ntt0903747,Breaking Bad,2008\r\n");
  });

  it("leaves out an id that isn't IMDb's, so Letterboxd matches on name and year", () => {
    const csv = toLetterboxdCsv([item("kitsu:1", "Cowboy Bebop", { type: "series", year: 1998 })]);

    expect(csv.split("\r\n")[1]).toBe(",Cowboy Bebop,1998");
  });
});

describe("toPlainText", () => {
  it("puts one title a line as Name (Year), with the name alone when the year is missing", () => {
    expect(toPlainText([item("tt1", "Alien", { year: 1979 }), item("tt2", "Mystery", { year: null })])).toBe(
      "Alien (1979)\nMystery"
    );
  });
});

describe("exportFileName", () => {
  it("names the file after the list, without what a file system refuses", () => {
    expect(exportFileName("Sci-Fi Night", "csv")).toBe("Sci-Fi Night.csv");
    expect(exportFileName('Films: "best" / worst?', "csv")).toBe("Films best worst.csv");
    expect(exportFileName("../..", "csv")).toBe("list.csv");
  });
});
