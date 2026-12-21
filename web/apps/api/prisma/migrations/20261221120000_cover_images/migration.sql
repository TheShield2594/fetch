-- Home folder covers kept by the website (#1647): uploaded, or made by the
-- account's image-generation provider. See CoverImage in schema.prisma.

-- CreateTable
CREATE TABLE "CoverImage" (
    "id" UUID NOT NULL,
    "profileId" UUID NOT NULL,
    "contentType" TEXT NOT NULL,
    "data" BYTEA NOT NULL,
    "width" INTEGER NOT NULL,
    "height" INTEGER NOT NULL,
    "source" TEXT NOT NULL,
    "pendingUntil" TIMESTAMPTZ(6),
    "unusedSince" TIMESTAMPTZ(6),
    "createdAt" TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "CoverImage_pkey" PRIMARY KEY ("id")
);

-- CreateIndex
CREATE INDEX "CoverImage_profileId_idx" ON "CoverImage"("profileId");

-- AddForeignKey
ALTER TABLE "CoverImage" ADD CONSTRAINT "CoverImage_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES "Profile"("id") ON DELETE CASCADE ON UPDATE CASCADE;

