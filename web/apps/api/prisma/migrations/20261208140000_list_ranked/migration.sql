-- A ranked list (#1268): numbered in its own order on the list view and its
-- shared page. Every existing list starts unranked, so nothing looks different
-- until the flag is turned on.
ALTER TABLE "List" ADD COLUMN "ranked" BOOLEAN NOT NULL DEFAULT false;
