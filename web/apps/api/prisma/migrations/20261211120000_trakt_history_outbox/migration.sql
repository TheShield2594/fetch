-- Trakt history changes kept until Trakt has them (#1409, #1410), and when
-- each Trakt sign-in was made, so a queued change only goes to the account it
-- was queued for.
-- AlterTable
ALTER TABLE "TraktToken" ADD COLUMN "connectedAt" TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP;

-- CreateTable
CREATE TABLE "TraktHistoryOutbox" (
    "id" UUID NOT NULL,
    "profileId" UUID NOT NULL,
    "connectedAt" TIMESTAMPTZ(6) NOT NULL,
    "action" TEXT NOT NULL,
    "state" TEXT NOT NULL DEFAULT 'pending',
    "cancelled" BOOLEAN NOT NULL DEFAULT false,
    "watchEventId" UUID,
    "itemType" TEXT,
    "imdbId" TEXT,
    "season" INTEGER,
    "episode" INTEGER,
    "watchedAt" TIMESTAMPTZ(6),
    "historyIds" BIGINT[],
    "snapshotTaken" BOOLEAN NOT NULL DEFAULT false,
    "attempts" INTEGER NOT NULL DEFAULT 0,
    "nextAttemptAt" TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "lastError" TEXT,
    "createdAt" TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "TraktHistoryOutbox_pkey" PRIMARY KEY ("id")
);

-- CreateIndex
CREATE INDEX "TraktHistoryOutbox_profileId_nextAttemptAt_idx" ON "TraktHistoryOutbox"("profileId", "nextAttemptAt");

-- CreateIndex
CREATE INDEX "TraktHistoryOutbox_watchEventId_idx" ON "TraktHistoryOutbox"("watchEventId");

-- AddForeignKey
ALTER TABLE "TraktHistoryOutbox" ADD CONSTRAINT "TraktHistoryOutbox_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES "Profile"("id") ON DELETE CASCADE ON UPDATE CASCADE;
