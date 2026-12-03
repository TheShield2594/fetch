-- Single sign-on (#645): the OpenID Connect identity an account linked, by the
-- provider's issuer and the person's stable subject id. One per account and
-- one account per identity; deleting the account deletes the link.
CREATE TABLE "OidcIdentity" (
    "id" UUID NOT NULL,
    "issuer" TEXT NOT NULL,
    "subject" TEXT NOT NULL,
    "label" TEXT,
    "createdAt" TIMESTAMPTZ(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "lastUsedAt" TIMESTAMPTZ(6),
    "accountId" UUID NOT NULL,

    CONSTRAINT "OidcIdentity_pkey" PRIMARY KEY ("id")
);

CREATE UNIQUE INDEX "OidcIdentity_accountId_key" ON "OidcIdentity"("accountId");
CREATE UNIQUE INDEX "OidcIdentity_issuer_subject_key" ON "OidcIdentity"("issuer", "subject");

ALTER TABLE "OidcIdentity" ADD CONSTRAINT "OidcIdentity_accountId_fkey"
    FOREIGN KEY ("accountId") REFERENCES "Account"("id") ON DELETE CASCADE ON UPDATE CASCADE;
