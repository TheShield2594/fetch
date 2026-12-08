-- Smart lists (#1274): a list filled from saved TMDB Discover rules. On its
-- own in this migration: a new enum value can't be used in the transaction
-- that adds it.
ALTER TYPE "ListKind" ADD VALUE IF NOT EXISTS 'smart';
