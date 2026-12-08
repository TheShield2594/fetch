-- A list's chosen cover and backdrop (#1006): a member title's poster and
-- background. NULL, as every existing list starts, is the automatic cover and
-- no backdrop, so nothing looks different until one is picked.
ALTER TABLE "List" ADD COLUMN "coverUrl" TEXT;
ALTER TABLE "List" ADD COLUMN "backdropUrl" TEXT;
