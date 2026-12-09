-- Ask a helper: a TV lets someone signed in to the website look at its Check
-- everything report and fix one profile, for an hour at most. Goes with the
-- device or the profile; a helper account going away only ends their part.
-- CreateTable
CREATE TABLE "HelpSession" (
    "id" UUID NOT NULL,
    "codeHash" TEXT NOT NULL,
    "deviceId" UUID NOT NULL,
    "profileId" UUID NOT NULL,
    "createdAt" TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "expiresAt" TIMESTAMPTZ(6) NOT NULL,
    "endedAt" TIMESTAMPTZ(6),
    "helperAccountId" UUID,
    "joinedAt" TIMESTAMPTZ(6),
    "changedAt" TIMESTAMPTZ(6),
    "report" JSONB,
    "reportAt" TIMESTAMPTZ(6),

    CONSTRAINT "HelpSession_pkey" PRIMARY KEY ("id")
);

-- CreateIndex
CREATE UNIQUE INDEX "HelpSession_codeHash_key" ON "HelpSession"("codeHash");

-- CreateIndex
CREATE INDEX "HelpSession_deviceId_idx" ON "HelpSession"("deviceId");

-- CreateIndex
CREATE INDEX "HelpSession_helperAccountId_idx" ON "HelpSession"("helperAccountId");

-- AddForeignKey
ALTER TABLE "HelpSession" ADD CONSTRAINT "HelpSession_deviceId_fkey" FOREIGN KEY ("deviceId") REFERENCES "Device"("id") ON DELETE CASCADE ON UPDATE CASCADE;

-- AddForeignKey
ALTER TABLE "HelpSession" ADD CONSTRAINT "HelpSession_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES "Profile"("id") ON DELETE CASCADE ON UPDATE CASCADE;

-- AddForeignKey
ALTER TABLE "HelpSession" ADD CONSTRAINT "HelpSession_helperAccountId_fkey" FOREIGN KEY ("helperAccountId") REFERENCES "Account"("id") ON DELETE SET NULL ON UPDATE CASCADE;
