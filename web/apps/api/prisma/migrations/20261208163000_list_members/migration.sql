-- Collaborative lists (#1016): a custom list shared with another profile in
-- the owner's account, to view or to edit. Goes with the list and with
-- either profile.
-- CreateEnum
CREATE TYPE "ListMemberRole" AS ENUM ('view', 'edit');

-- CreateTable
CREATE TABLE "ListMember" (
    "listId" UUID NOT NULL,
    "profileId" UUID NOT NULL,
    "role" "ListMemberRole" NOT NULL,
    "createdAt" TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "ListMember_pkey" PRIMARY KEY ("listId","profileId")
);

-- CreateIndex
CREATE INDEX "ListMember_profileId_idx" ON "ListMember"("profileId");

-- AddForeignKey
ALTER TABLE "ListMember" ADD CONSTRAINT "ListMember_listId_fkey" FOREIGN KEY ("listId") REFERENCES "List"("id") ON DELETE CASCADE ON UPDATE CASCADE;

-- AddForeignKey
ALTER TABLE "ListMember" ADD CONSTRAINT "ListMember_profileId_fkey" FOREIGN KEY ("profileId") REFERENCES "Profile"("id") ON DELETE CASCADE ON UPDATE CASCADE;
