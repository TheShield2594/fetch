-- Browsers signed in through single sign-on, so unlinking the identity signs
-- them out. Ones signed in before this are not marked, and end as they did.
ALTER TABLE "Session" ADD COLUMN "singleSignOn" BOOLEAN NOT NULL DEFAULT false;
