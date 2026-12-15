-- A client's id for one manual "mark watched" write (#1532): a retry of the
-- same write after its answer was lost is answered, not counted again.

-- AlterTable
ALTER TABLE "WatchEvent" ADD COLUMN "clientWriteId" TEXT;

-- CreateIndex
-- One write per client id, per profile: two profiles may mark the same title
-- with the same id (each client numbers its own writes).
CREATE UNIQUE INDEX "WatchEvent_profileId_clientWriteId_key" ON "WatchEvent"("profileId", "clientWriteId");
