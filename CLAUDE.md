# Working in this repo

## Git commit authorship

Author and commit all commits as the repo owner, not as Claude:

```bash
git config user.name "TheShield2594"
git config user.email "82059300+TheShield2594@users.noreply.github.com"
```

Run this once at the start of a session before committing (local git config isn't
persisted between sessions in this environment). Do not add a `Co-Authored-By:
Claude` trailer, or any other Claude/Anthropic attribution, to commit messages.

## Watch sync is settled: don't change it without a reason

How plays, resume points, Continue Watching and Next Up stay in step between the TV app, the
desktop app and the website was reviewed end to end and fixed (December 2026). The contract is
in `docs/architecture/watch-sync.md`: what "in sync" means, the thresholds and keys, the rule
for each surface and why each exists, the known limits, and the tests that guard it.

- Read that document before touching anything it lists under "Where it lives" (scrobble,
  playback and watch routes; the website's service worker cache tiers, Shelf and Discover
  refresh; the TV's website tracking, pending watches, scrobble outbox and Continue Watching
  Next Up logic; the desktop's website tracking).
- Don't "tidy", "align" or "simplify" those rules (the 80%/90% thresholds, the 15-minute
  same-finish window, network-first watch reads, pending watches, `replay: true`) unless a
  user-visible bug or a new requirement calls for it. Each one fixes a bug that came back
  when it was removed.
- A change there must keep every rule in the document true, or update the document in the same
  change and say why. Run every test command the document lists, and add a test for the case
  you changed.
