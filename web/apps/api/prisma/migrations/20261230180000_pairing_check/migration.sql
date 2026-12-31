-- The four characters a TV adds to its pairing code itself, hashed: only
-- whoever read the TV's screen knows them, so the pairing hub can't collect
-- the sign-in in the TV's place.
ALTER TABLE "DevicePairing" ADD COLUMN "checkHash" TEXT;

-- Posters a TV sent for titles only an addon's catalog knows. The row is shared
-- by every account, and a custom poster's address can hold its owner's key, so
-- only plain addresses on public artwork hosts stay (lib/public-artwork.ts).
UPDATE "Metadata" SET "poster" = NULL
WHERE "poster" IS NOT NULL
  AND "imdbId" !~ '^tt[0-9]+$'
  AND "imdbId" !~ '^tmdb:'
  AND "poster" !~ '^https?://(image\.tmdb\.org|(images|episodes)\.metahub\.space|m\.media-amazon\.com|ia\.media-imdb\.com|artworks\.thetvdb\.com|(www\.)?thetvdb\.com|assets\.fanart\.tv|static\.tvmaze\.com|media\.kitsu\.(app|io)|cdn\.myanimelist\.net|myanimelist\.cdn-dena\.com|s[1-4]\.anilist\.co|(walter|walter-r2|media)\.trakt\.tv|simkl\.in)/[^?#]*$';
