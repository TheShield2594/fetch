-- A film's franchise (#1015): TMDB's `belongs_to_collection`, filled when the
-- film's details are next fetched. Existing rows stay null until then.
ALTER TABLE "Metadata" ADD COLUMN "collectionId" INTEGER;
ALTER TABLE "Metadata" ADD COLUMN "collectionName" TEXT;
