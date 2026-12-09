-- Share my setup: a profile's addons and TV settings as a link any Fetch
-- website can open for a week. The snapshot and code are encrypted.
-- CreateTable
CREATE TABLE "SetupShare" (
    "id" UUID NOT NULL,
    "codeHash" TEXT NOT NULL,
    "code" TEXT NOT NULL,
    "accountId" UUID NOT NULL,
    "profileId" UUID NOT NULL,
    "label" TEXT NOT NULL,
    "snapshot" TEXT NOT NULL,
    "addonCount" INTEGER NOT NULL,
    "hasSettings" BOOLEAN NOT NULL,
    "createdAt" TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "expiresAt" TIMESTAMPTZ(6) NOT NULL,
    "revokedAt" TIMESTAMPTZ(6),

    CONSTRAINT "SetupShare_pkey" PRIMARY KEY ("id")
);

-- CreateIndex
CREATE UNIQUE INDEX "SetupShare_codeHash_key" ON "SetupShare"("codeHash");

-- CreateIndex
CREATE INDEX "SetupShare_accountId_idx" ON "SetupShare"("accountId");

-- AddForeignKey
ALTER TABLE "SetupShare" ADD CONSTRAINT "SetupShare_accountId_fkey" FOREIGN KEY ("accountId") REFERENCES "Account"("id") ON DELETE CASCADE ON UPDATE CASCADE;

-- AddForeignKey
ALTER TABLE "SetupShare" ADD CONSTRAINT "SetupShare_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES "Profile"("id") ON DELETE CASCADE ON UPDATE CASCADE;
