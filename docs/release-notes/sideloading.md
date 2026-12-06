## Installing from outside the Play Store

<!-- The release-notes text for path B of the developer-verification decision (#661). The
     "Write the release notes" step in .github/workflows/release.yml appends this file to
     notes.md under the heading above. If Fetch ever registers `com.fetch.tv`, switch to the
     path A paragraph in architecture/developer-verification.md and rewrite this file. -->

As of late 2026, Google requires apps installed on Android phones and tablets to come from a
registered developer, and has said this will widen in 2027. TVs aren't included so far. Fetch
isn't registered. If your TV starts refusing to install or update Fetch, install it with ADB
as the README describes, which Google exempts, or turn on Android's "advanced flow" for
unverified apps once (it involves developer mode, a restart and a 24-hour wait). Without it,
updates to an unregistered app fail too, including Fetch's in-app updater. A fork distributed
to other people must use its own package name and signing key. The advanced flow, the ADB
route and what forks need to do are described in
[the README's install section](../../README.md#android-sideloading--developer-verification).
