# Privacy on the Fetch website

This covers the Fetch website: the server someone in your household (or a friend) runs, and
the pages it serves. The TV and desktop apps have [their own policy](../PRIVACY.md).

There is no central Fetch service holding your data. Whoever runs the server you sign in to
can read its database. The Fetch project doesn't receive what the server holds.
There are no analytics and no ads.

## What the server keeps

- **Your account:** your username, a hash of your password, any two-factor and single sign-on
  setup, and the profiles in the account with their settings and PINs (hashed).
- **What you watch:** history, resume points, ratings, lists, tags and notes, for each profile.
- **Your setup:** addons, Home rows, folders and their covers, TV settings, and the names of
  paired TVs and computers.
- **Keys and sign-ins you give it,** such as Trakt, Plex, TMDB or an AI provider. These are
  encrypted in the database; the [README](README.md) says how, and what that doesn't protect.
- **Sign-ins:** the browser and IP address of each sign-in, until it expires or is signed out.
  Account activity (such as failed sign-ins and password changes), with the same details, is
  deleted after 90 days.
- **"Ask a helper" reports:** when someone presses Get help on a TV, its Check everything
  report and addon names are sent here. A signed-in person given the code can read them, and
  change that profile's TV settings and addons, for up to an hour or until the TV stops it.
  The last report stays in the database until that TV or profile is removed.

## Who the server talks to

These are used for everyone on a server:

- **TMDB** receives searches and the IDs of titles, to fetch details and artwork. Your browser
  loads posters straight from `image.tmdb.org`, which sees your IP address and which picture.

These are used only once someone sets them up:

- **OMDb and MDBList ratings** receive title IDs. **RPDB** supplies posters, which your
  browser loads from `api.ratingposterdb.com`: it sees your IP address, the title's ID and the
  server's RPDB key.
- **Trakt, Simkl and MDBList** exchange history, ratings and lists with the account a profile
  signs in to.
- **Plex, Jellyfin and Emby** servers are read for what you watched. Plex sign-in also uses
  `plex.tv`.
- **Stremio** is contacted when you import from it, along with its Cinemeta addon for episode
  lists. **Addons** you add are contacted at their own addresses.
- **Your AI provider,** if your account adds one:
  - Recommendations send a profile's recently watched titles, highest ratings and favourite
    genres. They are made about once a week, and again after the server restarts or once you have
    watched one of the last picks.
  - The Home folders assistant sends the same, with your request and your folder names.
  - The other assistants send your request, with the row names or settings they work on.
  - Cover images send the folder's name and its row's name.
  - **A kids profile's viewing and ratings are never sent.** Requests a parent types for one are.
- **Notifications** go through the service you choose (ntfy, Gotify, Discord, a webhook) or your
  browser's push service. They name the show and episode.
- **Sentry,** only if whoever runs the server sets `SENTRY_DSN`. It receives errors, with the
  browser's name and the page's address. Title IDs, searches, invite and setup codes are
  taken out of addresses first, and clicks and request contents aren't sent. An error's own
  wording could still mention a title.

Each of these services has its own privacy policy.

## What you share

A list or setup you share by link can be read by anyone with the link until you turn it off
(a shared setup also ends after a week). A calendar feed's address works the same way.

## Deleting it

- **A profile:** Settings › Profiles. **Your whole account:** Settings › Account › Delete
  account. Both remove the history, lists, ratings and settings that go with them.
- The admin's account can't be deleted while it runs the server; whoever runs it can delete
  the database.
- Backups the server's owner made, and anything already sent to the services above, aren't
  reached by this. Ask them.

## Contact

Ask whoever runs your server about your data on it. For Fetch itself, open an issue at
https://github.com/TheShield2594/fetch/issues.
