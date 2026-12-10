-- Share my setup can carry Home folders (folder rows on the TV's Home), and a
-- link can be only those. The rows travel in the encrypted snapshot; this is
-- the count the sharer's list of open links shows.
-- AlterTable
ALTER TABLE "SetupShare" ADD COLUMN "homeFolderCount" INTEGER NOT NULL DEFAULT 0;
