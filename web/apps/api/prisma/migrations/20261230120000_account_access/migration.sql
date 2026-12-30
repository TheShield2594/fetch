-- Whose addons a setup link's snapshot holds: the profile's own, or the main
-- profile's when it uses those. Null for a link made before this was recorded.
ALTER TABLE "SetupShare" ADD COLUMN "addonsProfileId" UUID;

-- A TV paired before accounts existed was given to the admin when the admin
-- account was created, unless it finished pairing just after. One left without
-- an account was treated as the whole server's, every account's profiles
-- included, so any that remain go to the admin too.
UPDATE "Device"
SET "accountId" = (SELECT id FROM "Account" WHERE "isAdmin" ORDER BY "createdAt" ASC LIMIT 1)
WHERE "accountId" IS NULL;

UPDATE "DevicePairing"
SET "accountId" = (SELECT id FROM "Account" WHERE "isAdmin" ORDER BY "createdAt" ASC LIMIT 1)
WHERE "accountId" IS NULL AND "confirmedAt" IS NOT NULL;
