# Notifications (channels)

Settings › "This profile" › "Notifications" (`/settings?section=notifications`,
`components/settings/NotificationChannelsSettings.tsx`): where a profile's
episode alerts go besides browser push. Each channel is a single POST from the
server. API: `GET|POST /notifications/channels`, `PATCH|DELETE
/notifications/channels/:id`, `POST /notifications/channels/:id/test`; sending
in `api/src/lib/notify.ts`.

## Sub-features

- **Add:** combobox "Channel":
  - ntfy: "Topic URL", "Access token (optional)";
  - Gotify: "Server URL", "Application token";
  - Discord: "Webhook URL";
  - Webhook: "URL", "Bearer token (optional)";
  - Apprise: "Notify URL" plus an optional URL list.
  Then "Name (optional)" → "Add channel".
- **Per channel** (a list item showing the name, kind and Enabled/Disabled, and
  the URL cut to its origin + "…"):
  - "Send a test notification to <name>" → status "Sent — check the device." or
    the reason. A non-2xx answer gives "Reached it, but it did not accept the
    request — check the path and token. …";
  - "Disable <name>" / "Enable <name>";
  - "Remove <name>" (confirm "Remove <name>?" → "Remove channel");
  - for the admin, the checkbox "Also send server alerts here: a sync that keeps
    failing, a TV that can't sync" (`adminAlerts`).
- **What arrives:**
  - Webhook: `POST`, `application/json` `{event:"test", title:"Fetch test
    notification", message, url, data}`, with `Authorization: Bearer <token>`
    when one was given;
  - ntfy: `POST` to the topic URL, `text/plain` body = the message, `Title`
    header = the title.
- **Reach:** an admin's profiles may send to private and loopback addresses. A
  member's are refused when the channel is added: "url must be a public address:
  only the admin account's profiles can notify a server on this network".
- The browser-push part ("Checking notification status…") needs https and a
  service worker. The stack serves http, so it stays at its notice.

## How to get to it (user POV)

Settings → Notifications; or /profile → "Notifications for <name>".

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/notifications.cjs
```

A stand-in HTTP server on 127.0.0.1 records every request, and answers 500 on
`/fail…`. As the admin, the journey:
- adds a Webhook with a made-up bearer token and tests it. One POST arrives,
  with the token;
- adds ntfy and tests it. It arrives at the topic path with the `Title` header;
- adds a Webhook at `/fail` and tests it: the "did not accept" message;
- Disable and server alerts (in the API);
- Remove (gone from the API).

Then a member, in a fresh browser, adds the same loopback webhook. It is refused
at Add, and nothing reaches the stand-in. Cleanup removes the channels and the
member.

## Gotchas

- In `filter({ has })`, give a locator from the page (`page.getByRole(...)`),
  not one chained from the region: a chained one never matches inside the item.
- "Also send server alerts here" ticks only after the server answers, so
  `check()` fails ("did not change its state"). Click it and wait for
  `toBeChecked`.
- While a member account exists, the API token's profile routes answer 400 "x-profile-id
  header is required" (with one account there's only one profile to default to).
  The journey removes the member first, then its channels, or the channels
  stay and the next run fails its precondition.
- The token is a secret: the journey never prints it, blanks it before a proof,
  and blanks it in a catch before the run's own failure proof.
- Episode alerts themselves need TMDB (new episodes come from TMDB's air dates)
  and are not driven. Neither are Gotify, Discord and Apprise; they are the same
  form with another payload.
