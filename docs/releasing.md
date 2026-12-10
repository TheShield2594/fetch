# Releasing Fetch

## Version numbers

`versionName` and `versionCode` live in `app/build.gradle.kts`.

- **versionName** is semantic: `MAJOR.MINOR.PATCH`, with `-beta.N` for pre-releases
  (`1.2.0-beta.8`). The in-app updater compares release tags by this, so a tag must match it
  with a leading `v` (`v1.2.0-beta.8`).
- **versionCode** is `MAJOR × 1000 + MINOR × 100 + N`, where `N` counts every build of that
  minor line in order: its betas, then the stable release, then patch releases.

| versionName    | versionCode |
|----------------|-------------|
| 1.2.0-beta.1   | 1201        |
| 1.2.0-beta.8   | 1208        |
| 1.2.0          | 1209        |
| 1.2.1          | 1210        |
| 1.3.0-beta.1   | 1301        |

`N` must stay below 100. If a minor line ever needs more builds than that, move to the next
minor version. `scripts/release-metadata.sh` refuses a versionCode that doesn't go up.

The fork did not restart at `0.1.0`. Testers already have `1.2.0-beta.x` installed. Android
won't install a lower versionCode over a higher one, and the updater would treat `0.1.0` as
older than what they have.

## Signing

The release build signs with the key from these repository secrets:

| Secret                           | Contents                                  |
|----------------------------------|-------------------------------------------|
| `FETCH_RELEASE_KEYSTORE_BASE64`  | The `.jks` keystore, base64-encoded       |
| `FETCH_RELEASE_KEY_ALIAS`        | Key alias                                 |
| `FETCH_RELEASE_KEY_PASSWORD`     | Key password                              |
| `FETCH_RELEASE_STORE_PASSWORD`   | Keystore password                         |

Without them the Release workflow stops at the "Release signing" step. Ticking
"allow_debug_signing" when starting it signs with the debug key instead, for test builds only: an
install signed with the debug key can't be updated in place by one signed with the release key.
Local `./gradlew :app:assembleRelease` builds without the `FETCH_RELEASE_*` values still use the
debug key. Keep a copy of
the keystore outside GitHub: if it is lost, every user has to uninstall to move to a new key.

## Publishing a release

The TV app, the desktop app and the website (its Docker images) are released together, under one
version, by one run of the Release workflow. 1.9.7 was the first; the website was on its own
`0.x` line up to 0.6.1.

1. Set the version for all of them, and close the website's changelog:

   ```bash
   scripts/set-version.sh 1.9.8        # versionName, versionCode and every web package.json
   ```

   Then rename `## [Unreleased]` in `web/CHANGELOG.md` to `## [1.9.8] - YYYY-MM-DD` and open a
   fresh `[Unreleased]` above it. The script works out `versionCode` from the scheme above; pass
   it as a second argument when the scheme doesn't fit (a minor version of 10 or more).
   Write the TV's "What's new" card in `app/src/main/res/values/whats_new.xml`: set
   `whats_new_version` to the new versionName and write up to three lines, in plain words, about
   what a household will notice. No issue numbers. The card opens once, over Home, the first time
   Fetch starts after the update (never on a fresh install), and its "See everything" opens the
   full release notes. Leave the lines out for a release with nothing worth announcing: the card
   only appears when `whats_new_version` matches, so last release's lines are never repeated.
2. Commit and merge to `main`.
3. Go to **Actions → Release → Run workflow**. Enter the tag (`v1.9.8`, or `v2.0.0-beta.1`), and
   tick "pre-release" for betas.
4. The workflow:
   - checks the tag is `v<versionName>`, that `versionCode` went up, that the website's packages
     carry the same version and that `web/CHANGELOG.md` has a section for it;
   - checks that CI's "Unit tests and debug APK" and "Lint" passed on the commit being released
     (they aren't run again; release a commit CI has finished on);
   - builds the per-ABI APKs and a universal APK, named `fetch-<tag>-<abi>.apk`;
   - runs the website's verification (migrations included) and publishes its `api`, `migrate`,
     `addon` and `web` images tagged `v<version>`;
   - only then publishes one GitHub release with the APKs, generated notes and the website's
     changelog section;
   - builds and attaches the desktop packages.

   If the APKs fail, nothing is published. If the images fail part-way, the images pushed before
   the failure stay in the registry under the version, but there is no GitHub release or tag yet.
   Either way, fix it and run the workflow again with the same tag from the same commit: the rerun
   pushes the remaining images (and the same ones again) before publishing the release. Once the
   tag exists, a run for it from any other commit is refused.

## Desktop packages

The desktop app is a personal tool, not part of the TV release, and nothing on it gates one:
there is no desktop step above or in the device smoke test. After the APK release is
published, a separate job in the same workflow builds the Linux packages
(`fetch-<tag>-linux-amd64.deb`, `fetch-<tag>-linux-x86_64.rpm`, the Arch Linux
`fetch-<tag>-linux-x86_64.pkg.tar.zst` and `fetch-<tag>-linux-x64.tar.gz`) and adds them to that
release. If it fails, the TV release stands as published; fix the desktop and attach its
packages later. The desktop app takes its version from `versionName`, so there is nothing else
to bump.

The job also attaches `SHA256SUMS` for those packages; the desktop's one-click update checks its
download against it (and against GitHub's own asset digest). For a stable release (not marked
pre-release) it then:

- starts the **Pages** workflow, which rebuilds the APT and RPM repositories on GitHub Pages from
  the two newest stable releases (`scripts/build-package-repos.sh`). They're signed with the key in
  the `FETCH_REPO_GPG_PRIVATE_KEY` secret (armored; `FETCH_REPO_GPG_PASSPHRASE` if it has one).
  Without it, Pages publishes only `site/`. Make the key once, keep it, and never change it
  casually: every apt and dnf install trusts that key.

  ```bash
  gpg --quick-gen-key "Fetch packages" ed25519 sign never
  ```

  ```bash
  gpg --armor --export-secret-keys "Fetch packages"
  ```

- updates the AUR's `fetch-desktop-bin` (`scripts/publish-aur.sh`, from
  `desktop/packaging/aur/PKGBUILD.in`) when the `AUR_SSH_PRIVATE_KEY` secret holds the SSH key of
  the AUR account that maintains it. Without it, that job does nothing.

Pre-releases reach desktop users only through the app's own update check, with "Include beta
releases" on.

## Device smoke test

Run this on an Android TV, a Fire TV and a Google TV device before marking a release stable.
Install the release APK over the previous release, not on a clean device, so an update that
won't install in place shows up here.

- [ ] First launch: first-run setup opens and finishes with Back and OK only.
- [ ] Install Cinemeta and a debrid stream addon from Sources, then from the phone QR page.
- [ ] Play a movie with Best match: the Play button names the file, and playback starts.
- [ ] Bare torrent results don't appear in Sources.
- [ ] External player hand-off: with mpv or Just Player installed, "Ask every time" offers it,
  and the external player starts the same stream.
- [ ] Trakt sign-in completes with the device code, and a finished episode scrobbles.
- [ ] The Watch Next row on the launcher shows the title you just stopped.
- [ ] QR phone config: the page opens on a phone on the same network, and a change made there
  shows on the TV.

## Package names

The TV build is `com.fetch.tv` (the `playstore` flavour and its `com.fetch.app` package were
removed in #431). As of 2026-10-26 it has no public Play Store listing. Check again before a store submission, since an
unlisted or removed app can still hold a package name.

A fork distributed to other people should use its own package: change `applicationId` in
`app/build.gradle.kts`. A build signed with another key can't update an official install anyway,
and under Android developer verification it can't register `com.fetch.tv` once the official key
holds it. See [architecture/developer-verification.md](architecture/developer-verification.md).

## Release notes

The release notes include the sideloading paragraph from
[release-notes/sideloading.md](release-notes/sideloading.md), appended by the "Write the release
notes" step in `.github/workflows/release.yml`. If the registration decision in #661 changes,
that file is the one to edit.
