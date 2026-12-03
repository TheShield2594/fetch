-- A list's sort is the list's (#1190), not the browser's: the TV row, the
-- list's Stremio catalog and Home-folder rows read it too. Every existing list
-- keeps the arranged order they were already served in.
CREATE TYPE "ListSortMode" AS ENUM ('manual', 'added', 'name', 'year', 'rating');

ALTER TABLE "List" ADD COLUMN "sortMode" "ListSortMode" NOT NULL DEFAULT 'manual';
