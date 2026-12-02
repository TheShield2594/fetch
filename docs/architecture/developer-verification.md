# Android developer verification and Fetch (#661)

From 2026, Google requires apps installed on certified Android devices to come from a developer
who has registered the app's package name and signing key. This note records what that means
for Fetch, the two ways it can go, and the text the 2.0 release notes and README use. The
decision to register or not is the maintainer's; until it is made, both paths are written up here.

Sources, read 2026-12-02 (the docs' own dates have partly passed, so their future tense may be
stale):
- https://developer.android.com/developer-verification/guides
- https://developer.android.com/developer-verification/guides/faq
- https://developer.android.com/developer-verification/guides/android-developer-console
- https://android-developers.googleblog.com/2026/03/android-developer-verification-rolling-out-to-all-developers.html
- https://android-developers.googleblog.com/2026/03/android-developer-verification.html

## What Google has said

- **When and where.** Enforcement started on 30 September 2026 in Brazil, Indonesia, Singapore
  and Thailand, on certified devices running Android 8 or later. It goes global in 2027.
- **TVs are not covered yet.** The FAQ says enforcement "will only apply to mobile and tablet form
  factors in the selected regions". Android TV and Google TV aren't named either way. Fetch is a
  TV-only app, so as announced, nothing changes for its users today. Google can widen that, so
  this note plans for it.
- **ADB is exempt.** "You are free to install apps without verification with ADB", with no wait.
- **The advanced flow** is how a user installs apps from an unregistered developer without ADB.
  It's a one-time setup: turn on developer mode, pass a check that nobody is coaching them, restart
  and sign in again, wait 24 hours, then confirm with the device PIN or biometrics, choosing to
  allow unverified installs for 7 days or indefinitely. Each install still shows a warning with
  "Install Anyway". With the advanced flow off, **updates to an unregistered app fail too**, and
  that includes Fetch's in-app updater, which installs through `PackageInstaller`
  (`updater/ApkInstaller.kt`). The docs don't treat self-updating apps differently.
- **Registering** happens in the Android Developer Console (or the Play Console for Play
  developers):
  - *Full distribution*: $25 once, with identity verification (a D-U-N-S number for an
    organisation). The app can then be installed from anywhere: GitHub, downloader apps, the
    in-app updater.
  - *Limited distribution*: free, no ID, but capped at 20 or 50 devices (Google's pages
    disagree), and it can't be moved back from full. That doesn't fit a public release.
  - Per package: the package name, plus the SHA-256 fingerprint of the signing certificate, and an
    APK signed with that key uploaded as proof. A package can have more than one key. **A lost
    signing key can't be registered**, which is one more reason to keep the keystore safe
    (see [releasing.md](../releasing.md#signing)).
- **Package-name conflicts.** If someone else has already registered a package name, a different
  key may be refused. Priority goes to the key with over 50% of known installs, then any key with
  50+ installs, then first come, first served.

## Path A: register `com.fetch.tv`

1. Create an Android Developer Console account (full distribution, $25, identity verification).
2. Register `com.fetch.tv` with the SHA-256 fingerprint of the release key in the
   `FETCH_RELEASE_KEYSTORE_BASE64` secret:
   `keytool -list -v -keystore release.jks -alias <alias>` prints it. Upload a release APK when
   the console asks for proof.
3. Check on a Google TV device, once TVs are enforced (or under any test mode Google offers),
   that a fresh install from a downloader app and an in-app update both go through without the
   advanced flow.
4. Change the README's install section from "Fetch isn't registered" to "Fetch is registered".

Users see no change. Forks still need their own package name (below).

## Path B: don't register

Nothing changes for TVs while Google enforces phones and tablets only. If TVs are brought in:

- **ADB keeps working**, with no wait. It's already the README's documented install route.
- **Downloader-app installs and the in-app updater** need the advanced flow, set up once per TV.
  Until it is, an in-app update fails at the install step; the update can still be installed with
  ADB.
- Fetch should then tell users why an update failed. This is a code change to make if and when
  TVs are enforced; the install error the platform returns for an unregistered package isn't
  documented yet.

## Forks

A fork that's built and signed with its own key can't install over, or update, an official
install whatever happens here. Under verification it also can't register `com.fetch.tv` once the
official key holds it. So a fork that's distributed to other people should change `applicationId`
in `app/build.gradle.kts` to a package it owns, and register that package itself (or rely on ADB
and the advanced flow). [releasing.md](../releasing.md#package-names) says the same.

## Text for the 2.0 release notes

Pick the paragraph for the path taken.

> **Installing from outside the Play Store (path A).** Google now requires apps installed on
> Android devices to come from a registered developer. Fetch is registered, so installing and
> updating it works as before.

> **Installing from outside the Play Store (path B).** Google now requires apps installed on
> Android phones and tablets to come from a registered developer, and has said this will widen in
> 2027. TVs aren't included so far. Fetch isn't registered. If your TV starts refusing to install
> or update Fetch, install it with ADB as the README describes, which Google exempts, or turn on
> Android's "advanced flow" for unverified apps once (it involves developer mode, a restart and a
> 24-hour wait).
