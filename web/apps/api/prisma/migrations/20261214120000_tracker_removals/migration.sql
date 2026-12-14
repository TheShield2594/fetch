-- What the website removed that Simkl or MDBList may still hold, so their
-- imports don't put it back (#1524).
-- CreateTable
CREATE TABLE "TrackerRemoval" (
    "id" UUID NOT NULL,
    "profileId" UUID NOT NULL,
    "kind" TEXT NOT NULL,
    "key" TEXT NOT NULL,
    "removedAt" TIMESTAMPTZ(6) NOT NULL,

    CONSTRAINT "TrackerRemoval_pkey" PRIMARY KEY ("id")
);

-- CreateIndex
CREATE UNIQUE INDEX "TrackerRemoval_profileId_kind_key_key" ON "TrackerRemoval"("profileId", "kind", "key");

-- AddForeignKey
ALTER TABLE "TrackerRemoval" ADD CONSTRAINT "TrackerRemoval_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES "Profile"("id") ON DELETE CASCADE ON UPDATE CASCADE;

