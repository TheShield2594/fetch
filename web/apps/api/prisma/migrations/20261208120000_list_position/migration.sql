-- The profile's own order for its lists (#1005). Every existing list is left
-- unarranged (NULL), which sorts after the arranged ones in creation order —
-- the order they were already served in.
ALTER TABLE "List" ADD COLUMN "position" INTEGER;
