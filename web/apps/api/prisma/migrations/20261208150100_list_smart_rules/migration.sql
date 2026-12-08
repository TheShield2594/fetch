-- A smart list's rules and when they were last resolved (#1274). NULL for
-- every existing list, which are all other kinds.
ALTER TABLE "List" ADD COLUMN "rules" JSONB;
ALTER TABLE "List" ADD COLUMN "rulesResolvedAt" TIMESTAMPTZ(6);
