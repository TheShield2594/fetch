-- The browser sign-in that turned push on, so ending the sign-in ends its
-- alerts. Null for one from before this, or made with API_TOKEN. Not a foreign
-- key: a sign-in that runs out by itself leaves the alerts on.
ALTER TABLE "PushSubscription" ADD COLUMN "sessionId" UUID;
CREATE INDEX "PushSubscription_sessionId_idx" ON "PushSubscription"("sessionId");
