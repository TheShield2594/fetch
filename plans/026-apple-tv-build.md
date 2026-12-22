# 026 — Apple TV 4K build, shipped as a sideloadable IPA

- **Status**: IN PROGRESS: phases 1 to 5 done; phase 6 done except the player's device trial (#1543); phase 7 tracked in #1544 (profiles and Fetch website sync done)
- **Commit**: d14239e
- **Category**: New platform
- **Estimated scope**: large. Phases 1–3 are a few weeks and change no behaviour on Android or
  desktop. Phases 4–6 (a first sideloadable build) are a few months part-time. Phase 7 (parity)
  is open-ended, mostly player work.

Each phase ends at a point where the repo builds, every existing test passes, and Android and
desktop behave exactly as before. If the code has drifted from what this plan quotes (file
names, line counts, dependencies), stop and report rather than improvise.

## Goal

A native tvOS app for Apple TV 4K that behaves like the Android TV app, built in CI into an
**unsigned `.ipa`** that Sideloadly or ATVLoadly can re-sign with the user's Apple ID and
install. No App Store submission.

## Decisions already made

- **Same repo.** The app lives in `tvos/` next to `app/`, `desktop/` and `web/`. It consumes
  `:shared` built from source, so a change to stream parsing or ranking reaches Android,
  desktop and tvOS in one commit, and CI catches tvOS breakage on the same PR.
- **Shared logic in Kotlin, UI in Swift.** `:shared` becomes Kotlin Multiplatform and is
  exported to Swift as an XCFramework. The UI is SwiftUI, using tvOS's own focus engine.
  Compose Multiplatform has no tvOS UI target, and the Android UI (Compose for TV, ~277k lines
  in `:app`) and the desktop UI (JVM Compose) are not reusable.
- **Same version and release.** The tvOS app uses `versionName` from `app/build.gradle.kts`,
  like the desktop app, and the release workflow attaches `Fetch-<version>-tvos.ipa` next to
  the APK and the Linux packages.
- **Android and desktop stay untouched by the tvOS work.** Contributors without a Mac keep
  building with `./gradlew` as today: Apple targets are only switched on when building on
  macOS.

## Out of scope

- The App Store, TestFlight, and anything that needs a paid developer account to build.
- iPhone/iPad builds. The KMP work would make them cheaper later, but they're not planned.
- Rewriting the Android app or the desktop app on the new shared layer beyond what each phase
  says. Only the desktop's addon client moves (phase 3), as proof that the common code works.

## What carries over today

| Layer | Where | Reusable on tvOS? |
|---|---|---|
| Addon protocol DTOs, domain models, stream title parsing and ranking, badge rules, auto-play selection, parental rules | `:shared` (~12.4k lines, Kotlin/JVM, 17 test files) | Yes, after phase 2 |
| Addon fetching, catalogs, meta, streams, subtitles, watch progress (repositories) | `:app` `data/repository/*Impl.kt` (Hilt, `Context`, `Log`, SharedPreferences) and, separately, `desktop/.../data/` (`AddonClient.kt` 227 lines, pure JVM) | Desktop's version is in `:shared` since phase 3; Android's can't be as is |
| UI, navigation, focus | `:app` (Compose for TV), `:desktop` (JVM Compose) | No |
| Player | `:app` (Media3/ExoPlayer, FFmpeg audio, libass, mpv), `:desktop` (libmpv over JNA) | No |

## Phase 1 — Make `:shared` a Kotlin Multiplatform module, JVM only

No code changes; only the build and the source-set layout.

1. In `shared/build.gradle.kts`, swap `kotlin.jvm` for `kotlin("multiplatform")` with a single
   `jvm()` target, JVM 11 bytecode as today (`:app` targets Java 11).
   - KSP for Moshi codegen becomes `add("kspJvm", libs.moshi.codegen)`.
   - Keep the `fetch.updateStreamFixtures` system property on the `jvmTest` task.
2. Move `shared/src/main/kotlin` → `shared/src/jvmMain/kotlin` and `shared/src/test/{kotlin,resources}` →
   `shared/src/jvmTest/...` with `git mv`, so history follows.
3. Update the places that point at the old paths. At aa1f88b these were:
   - Build and tests: `desktop/build.gradle.kts` (test resources),
     `app/build.gradle.kts:289` (`TvSyncDefaults.kt` as a test input) and
     `SyncedSettingsSchemaTest.kt` (`codeFiles()`, `DEFAULTS_PATH`).
   - Scripts: `scripts/stream_fixtures.py` and `scripts/youtube_fixtures.py` (`--out` defaults).
   - CI and docs that run `:shared:test`, which a KMP module doesn't have (it's `:shared:jvmTest`):
     `.github/workflows/desktop.yml`, `.github/workflows/youtube-responses.yml`,
     `CONTRIBUTING.md`, `docs/desktop.md`, `docs/architecture/watch-sync.md` and the comment in
     `StreamTitleParserFixturesTest.kt`.
   - Comments naming the paths: `YouTubeFakeHttp.kt`, `web/apps/web/.../jsonMerge.ts`,
     `web/packages/shared/src/{stream-badges,tv-settings}.ts`, `docs/ROADMAP.md`,
     `docs/FETCH_PRODUCT_AUDIT.md`, `docs/architecture/watch-sync.md`.
   - The workflows' `shared/**` path filters need no change.
4. **Gate:** `:app` (Android) still resolves `:shared`. Android consumers accept a KMP `jvm`
   variant; confirm with `./gradlew :app:compileDebugKotlin`. If attribute matching fails, add
   an `androidTarget()` instead of reworking the consumer.
   - The KMP `jvm` variant publishes no `org.gradle.jvm.version` attribute, so a `java {
     targetCompatibility }` block does nothing here. The bytecode level comes from the `jvm`
     target's `jvmTarget`; check it with `javap -v` on a class from `shared-jvm.jar` (major
     version 55 is Java 11).

**Verify:** `./gradlew :shared:jvmTest :desktop:test -Pfetch.desktopOnly=true`,
`./gradlew :app:compileDebugKotlin :app:testDebugUnitTest`.

**Done.** `:shared:jvmTest` 598 tests and `:desktop:test` 876 tests pass, the same counts as
before; KSP still generates the 98 Moshi adapters; `shared-jvm.jar` is Java 11 bytecode; and
`:app:compileDebugKotlin` succeeds. `:app:testDebugUnitTest` couldn't run in the session
(Maven Central rate-limited a Robolectric jar), so CI's run on the pull request is its check.

## Phase 2 — Lift the platform-free code into `commonMain`

Move files from `jvmMain` to `commonMain` one package at a time, replacing JVM-only APIs. Tests
move to `commonTest` with them where they use no JVM APIs, so they also run on tvOS later.

### Progress

Each step is its own commit, with `:shared:compileKotlinTvosArm64`, `:shared:jvmTest`,
`:desktop:test` and `:app:compileDebugKotlin` green. Moving a file between source sets changes
no code; replacing an API is a separate step from the move.

- [x] **2a. Move what needs no change.** `tvosArm64()`/`tvosSimulatorArm64()` added (see
  phase 4), the three multiplatform dependencies (Compose runtime annotations, coroutines,
  kotlinx.serialization) moved to `commonMain`, and the 66 files that compile for tvOS as they
  are moved there; 67 stay in `jvmMain`. Found by moving every file without a JVM import, then
  moving back whatever failed to compile for tvOS until it settled (four rounds). Includes
  watch-sync files (`data/website/FetchWebsite{CollectionsMerge,ContentIds,ListMerge,TrackingModels}.kt`,
  `WatchProgress.kt`), with no code changes; `docs/architecture/watch-sync.md` names both source sets.
- [x] **2b. Small replacements.** `core/util/Platform.kt` adds `expect` `currentTimeMillis()`,
  `formatOneDecimal()` and `formatWhole()`. The JVM actuals are the exact calls they replace
  (`System.currentTimeMillis()`, `"%.1f".format`, `"%d".format`), so Android and desktop output
  is unchanged, including the locale's decimal comma. The Apple actuals (`appleMain`, using
  `NSNumberFormatter` with half-up rounding and no grouping) compile but are untested until
  CI has a Mac. Also: `kotlin.concurrent.Volatile` in `YouTubeModels`, `lowercase()` for
  `lowercase(Locale.ROOT)` (identical), and `YouTubeSignInId` moved out of `YouTubeApiClient.kt`
  into its own file. The move loop then moved `StreamDescriptor`, `PlainSpecLine`,
  `YouTubeModels` and `YouTubeFeedFilter`. Not, as hoped, `StreamTitleParser`, `PreferNextTime`
  or the models: they cascade from 2d and 2e, so those two unblock the core.
- [x] **2c. `java.time` → kotlinx-datetime (0.8.0).** The parsing and printing primitives
  are `expect` functions in `core/util/IsoTime.kt` (plus MDBList's local timestamp). On the
  JVM each is the java.time call it replaced, so what Android and desktop accept and write is
  unchanged, the watch-sync timestamps included. The tvOS versions are plain kotlinx-datetime in
  `commonMain` (`IsoTimePortable.kt`, `MdbListTimestampPortable.kt`), so `IsoTimeParityTest`
  runs them on the JVM against java.time over 70-odd inputs; they match on every one. It found
  two gaps that the portable code now covers: java.time reads a `+01` offset, and its SMART
  resolver clamps a day past the month's end, reads `24:00:00` as the next midnight, and
  rejects year 0.
  - The rules moved to `commonMain` on kotlinx types: `releaseLocalDate`, `releaseInstant`,
    `isReleaseAired` (`EpisodeReleaseDates.kt`), `WatchedOn.kt`, `MdbListValues.kt`.
  - The java.time functions the apps call (`parseEpisodeReleaseLocalDate`,
    `isEpisodeReleaseAired`, `parseEpisodeReleaseInstant`) stay in `jvmMain` as one-line
    wrappers, so no TV or desktop call site changed. The exception is `WatchedWhen.On`, now
    holding a kotlinx `LocalDate`, which `MarkWatchedOnDialog` converts.
  - `ReleaseInfoUtils.kt` followed in 2d, the same way: the rules are in `commonMain`
    (`ReleaseInfo.kt`, kotlinx types) and the java.time signatures the apps call are wrappers.
  - One edge is now more lenient: `releaseWatchedAt` with a date whose epoch milliseconds
    overflow a Long clamps (kotlinx) where java.time threw. No real release date is that far out.
- [x] **2d. DTOs: Moshi → kotlinx.serialization**. The five addon DTO files (manifest,
  catalog, meta, stream, subtitles) are `@Serializable` and in `commonMain`, read with
  `addonJson` (`AddonJson.kt`).
  - Its serializers reproduce what Moshi's codegen accepted and refused: a number where a
    string is expected gives its text, a whole-valued double fills an Int or a Long, a boolean
    is only `true`/`false`, NaN and infinities are refused, and an untyped field (`Any?`) gives
    the same String, Double, Boolean, map and list values.
  - One deliberate difference: a JSON `null` inside a list or map whose elements can't be null
    is dropped. Moshi let the null through, and it broke the first time a mapper touched it.
  - `AddonDtoParityTest` (jvmTest) decodes every case with both readers and compares the
    results. Moshi's side is a frozen copy of the old DTOs in `dto/legacy`. Its inputs are
    hand-written edge cases plus real responses from public addons (Cinemeta, Kitsu,
    OpenSubtitles, Torrentio and Comet manifests) in `jvmTest/resources/addons`, and the 18
    stream fixtures. The only differences it allows are the null-dropping cases and a bare
    `null` document, which kotlinx refuses and Moshi read as no response.
  - Retrofit reads `AddonApi` through `addonConverterFactory()`, in the TV app
    (`NetworkModule.provideRetrofit`; that Retrofit serves only `AddonApi`) and on desktop
    (`AddonClient`). Every addon call site catches `Exception`, so a `SerializationException`
    in place of Moshi's `JsonDataException` changes nothing.
  - With the DTOs moved, the mappers and the domain models followed: `Meta`, `MetaPreview`,
    `Stream`, `Subtitle`, `CatalogRow` and the library models. `ServerModels` and the two
    website-tracking files that use them (`FetchWebsiteTrackingEdits`, `...Projection`) went
    too, unchanged.
  - Two small JVM uses moved with them. `HashMap.getOrDefault` became `map[key] ?: 0`.
    `LanguageNames` now has an `expect` `localeDisplayName`: the JVM actual is the old
    `java.util.Locale` code, and the Apple one asks `NSLocale`, whose wording can differ.
  - The Trakt DTOs followed for phase 7 (#1544, item 6), the same way: `@Serializable` in
    `commonMain`, read and written with `traktJson`, which keeps Moshi's rules and, for request
    bodies, its writing (defaults in, nulls out). The Android TV app's Trakt Retrofit uses
    `traktConverterFactory()`. `TraktDtoParityTest` (jvmTest) builds cases from every DTO's own
    shape (each field missing, null or an awkward value) and holds kotlinx to the frozen Moshi
    copy (`legacy/trakt`), reading and writing; it allows only the null-in-a-list and bare
    `null` differences the addon DTOs have.
  - The desktop's `TraktClient` and the tracking models it returns moved to `commonMain`
    (`data/tracking`) on `HttpTransport`, so the desktop and the Apple TV share one client. Its
    Trakt registration is a `TraktConfig`; the desktop makes one from `TrackingCredentials`.
- [x] **2e. `SafeRegex` as `expect`/`actual`** (#1541). `RegexGuard`, `StreamBadgeRules`,
  `StreamBadgeSettings`, `AutoPlayPattern` and `StreamAutoPlaySelection` are in `commonMain`,
  with `RegexGuardTest` and `StreamBadgeRulesTest` in `commonTest`.
  - JVM `actual`: RE2/J, unchanged. tvOS `actual`: Google's C++ RE2 through cinterop
    (`shared/src/nativeInterop`): a three-function C API, `fetch_re2.h`, over `RE2::PartialMatch`.
  - RE2's source is the last release before it needed Abseil, as vendored in the `re2` npm
    package 1.19.2 (npm is reachable from CI; the tarball's SHA-256 is checked).
    `build-re2.sh` builds `libfetch_re2.a` with Xcode's clang for each target, with no CMake.
  - Kotlin won't cross-compile a library with a cinterop, so the tvOS targets now build only
    on a Mac (`tvos.yml`); Linux skips them.
  - `RegexGuard.quote` is common code; `RegexQuoteParityTest` (JVM) holds it to RE2/J's.
  - New tests in `RegexGuardTest` hold both engines to the same Unicode case folding, `\p{Han}`,
    empty input and embedded NUL.
  - Done ahead of it: `StreamTitleParser`, `StreamRanker`, `RankingExplanation` and
    `PreferNextTime` are in `commonMain`. They use only our own built-in patterns, never a
    user's or an addon's, so Kotlin `Regex` is safe for them. The parser's LRU cache uses
    `SyncLock`. `SyncedRankingRules` reads `player_settings.stream_ranking_rules` from a synced
    settings document the way Android reads its copy.
- [x] **2f. The rest.** Each JVM call is now an `expect` in `core/util` (or `core/inject`). As
  before, the JVM `actual` is the exact call it replaced, and the Apple one either uses a
  portable copy in `commonMain`, which a jvmTest checks against the JDK or OkHttp, or calls
  Foundation directly.
  - Hashing (`Crypto.kt`): SHA-256, PBKDF2-HMAC-SHA256 and secure random. The portable
    SHA-256, HMAC and PBKDF2 match the JDK byte for byte (`CryptoParityTest`), including the
    JDK's quirks: the key length is `keyBits / 8` rounded down, an empty salt is refused, and
    an unpaired surrogate is hashed as `?`. One test verifies a real `ProfilePinHasher` hash
    with the portable code, so PIN hashes stay valid. Apple's random bytes come from
    `SecRandomCopyBytes`.
  - Text codecs (`TextCodecs.kt`), checked by `TextCodecsParityTest`: Base64, `URLEncoder` and
    `URLDecoder`, and `String.format("%.Nf")`. The decoder keeps the JDK's quirks (`%+4` is
    byte 4, `%-0` is byte 0). The formatter rounds half-up on the shortest decimal, as the JDK
    does (0.15 gives 0.2). NFD normalization uses Foundation on Apple, untested here.
  - `java.net.URI` (`UriParts.kt`): a port of the JDK's RFC 2396 parser, reduced to the
    scheme, host, raw path and raw query that the deep-link parser and `SourceHostFailures`
    read. `UriPartsParityTest` runs it against the JDK over about 700,000 inputs: fixed edge
    cases plus seeded random ones covering registry authorities, IPv4/IPv6 and escapes.
  - OkHttp's `HttpUrl` (`WebUrl.kt`): a small interface (parse, resolve, rebuild with a new
    path, port, query or fragment). On the JVM it wraps OkHttp. On Apple it's a port of OkHttp
    4.12's parser and printer. `WebUrlParityTest` compares them on about 400,000 inputs,
    resolves and rebuilds. The one allowed difference: OkHttp turns a non-ASCII host into
    Punycode with `java.net.IDN`, and the port refuses such a host. Typed server addresses
    don't need that.
  - `ConcurrentHashMap` became `ConcurrentMap` (`Concurrency.kt`): the real thing on the JVM,
    and a locked map on Apple whose `forEach` walks a snapshot. `PendingWebsiteWatches`
    (watch-sync) and the poster pattern cache use it. `watch-sync.md` says so, and a new
    `PendingWebsiteWatchesTest` case removes entries during a read.
  - `EpisodeShuffle`:
    - `@Inject`/`@Singleton` are `expect` annotations whose JVM `actual`s are typealiases of
      `javax.inject`'s, so Hilt sees the same annotations.
    - `@Synchronized` became a `SyncLock`, because Kotlin/Native ignores `@Synchronized`.
    - The JVM-only access-ordered `LinkedHashMap` became a move-to-end on each use.
  - Also: `lowercase(Locale.ROOT)` became `lowercase()`, `toByteArray(UTF_8)` became
    `encodeToByteArray()`, and `"%02x".format` became `toLowerHex()`. Each gives the same output.
  - Moved to `commonMain`:
    - `ProfilePinHasher`, `FetchProviderKeys`, `AddonUrls`, `DeepLinkParser`
    - `SourceHostFailures`, `MpvAudioDynamicsFilter`, `CustomPosterUrlResolver`
    - `ServerAddress`, `FetchServerAddress`, `PendingWebsiteWatches`
    - `YouTubeDetails`, `YouTubeResponseParser`, `SettingsSearchMatcher`, `EpisodeShuffle`
  - What stays in `jvmMain`, on purpose:
    - Code that does HTTP, for phase 3 to put on a common client: the YouTube API and
      community clients (captions are common now), `FetchPairingHub`, and Retrofit's `AddonApi`.
    - The java.time wrappers.
- [x] **2g. Tests to `commonTest`** (JUnit → `kotlin.test`). 49 of the 80 test files moved.
  `:shared:jvmTest` still runs them on JUnit, so CI runs the same 631 tests as before. Once CI
  has a Mac, `:shared:tvosSimulatorArm64Test` runs them on tvOS. (Linux could compile them for
  tvOS until RE2's cinterop arrived; it needs macOS, so now only CI's Mac checks tvOS.)
  - The conversion was scripted. JUnit puts an assertion's message first and kotlin.test puts
    it last, so the script split each call's arguments properly (strings, templates, lambdas,
    generics). `@Test(expected)` became `assertFailsWith`.
  - Kotlin/Native refuses `,`, `(`, `)` and `#` in a function name, so those test names now
    use ` - ` (`(#1276)` became `- issue 1276`).
  - `PendingWebsiteWatchesTest` (watch-sync) builds its timestamps with
    `epochMillisToIsoInstant`, which on the JVM is the `Instant.ofEpochMilli(ms).toString()`
    it used before. The test commands in `watch-sync.md` match by class name, so they're
    unchanged.
  - What stays in `jvmTest`, each for a reason:
    - Tests of code still in `jvmMain`: the YouTube captions and community clients (phase 3). The parser and ranker tests are in
      `commonTest`, except `StreamTitleParserFixturesTest`, which reads JVM resources.
    - The parity tests and the frozen Moshi DTOs, which compare against JDK or OkHttp code.
    - Tests that read fixture files or mock OkHttp.
    - Tests of the java.time wrappers (`EpisodeReleaseDateParserTest`,
      `ReleaseInfoUtilsTest`, `WatchedOnTest`).
    - `MpvAudioDynamicsFilterTest`, which sets the JVM's default locale.
  - `CONTRIBUTING.md` now says new shared tests go in `commonTest`, and gives the rules.

Moving a file to `commonMain` must not hide it from tests that read sources by path.
`SyncedSettingsSchemaTest.codeFiles()` already scans both `commonMain` and `jvmMain`; if
`TvSyncDefaults.kt` moves, update its `DEFAULTS_PATH` and the matching input in
`app/build.gradle.kts`. Grep for `shared/src/jvmMain` before each move.

### API replacements

| JVM API | Files (at d14239e) | Replacement |
|---|---|---|
| `androidx.compose.runtime.Immutable` | 14 | Keep if `runtime-annotation` publishes tvOS artifacts (check); otherwise an `expect annotation class Immutable` with a JVM `actual typealias`, so the Compose stability config still sees the real one |
| `javax.inject.Inject` | 1 | `expect annotation` + JVM `actual typealias` |
| `java.time.*` | 5 (`EpisodeReleaseDateParser`, `ReleaseInfoUtils`, `WatchedOn`, `FetchWebsiteTracking*`) | `kotlinx-datetime` (`Instant`, `LocalDate`, `TimeZone`, `Clock`) |
| `java.util.Base64` | 3 | `kotlin.io.encoding.Base64` |
| `java.security.MessageDigest`, `SecureRandom` | `ProfilePinHasher`, `FetchPairingHub`, `YouTube*` | `expect`/`actual` (JVM: as now; tvOS: CommonCrypto `CC_SHA256`, `SecRandomCopyBytes`). **`ProfilePinHasher` output must stay byte-identical**: PIN hashes are synced and backed up. `ProfilePinHasherTest` must pass unchanged on both targets |
| `java.text.Normalizer` | `SettingsSearchMatcher` | `expect fun normalizeNfd(String)` (tvOS: `NSString.decomposedStringWithCanonicalMapping`) |
| `java.util.Locale` | `LanguageNames`, `StreamTitleParser`, others | `lowercase()`/`uppercase()` without a locale where it's only case folding; `expect` for display names in `LanguageNames` |
| `java.net.URI`, `URLEncoder` | `AddonUrls`, `FetchServerAddress`, YouTube | Ktor `Url` / `encodeURLParameter`, or a small common helper. `AddonUrlsTest` is the guard |
| `java.util.UUID`, `java.util.concurrent`, `java.io` | `EpisodeShuffle`, `FetchPairingHub`, YouTube | `kotlin.uuid.Uuid`, coroutine primitives / `kotlinx.atomicfu`, `kotlinx-io` |
| `String.format` | grep at execution time | `padStart` / manual formatting |

### Networking and JSON

- **DTOs** (`data/remote/dto/*`, 5 files on Moshi): move them to kotlinx.serialization in
  `commonMain`. Configure `Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false; isLenient = true }`
  to match Moshi's leniency. Addons send loose JSON (numbers as strings, missing fields), so this
  is the riskiest step in the phase:
  - Run every saved response in `jvmTest/resources/streams/**` and `youtube/**` through the new
    decoders and compare the mapped domain objects with the Moshi output **before** deleting
    the Moshi adapters. Keep that comparison as a test until phase 3 lands.
  - `:app` keeps Retrofit for now, with `retrofit2:converter-kotlinx-serialization` replacing
    `converter-moshi` for these DTOs only. Other Moshi use in `:app` is untouched.
- **`AddonApi` (Retrofit)** stays in `jvmMain`. Its common replacement comes in phase 3.

### Regular expressions (`RegexGuard`, `StreamBadgeRules`, `AutoPlayPattern`)

RE2/J is Java, and Kotlin `Regex` on Native backtracks. That would reopen #1025: a published
badge pattern like `(a+)+$` could hang the app. `SafeRegex` becomes an `expect class`:

- JVM `actual`: RE2/J, exactly as today.
- tvOS `actual`: Google's RE2 (C++) through cinterop with a small C shim (the `cre2` approach),
  compiled into the XCFramework.
- `RegexGuardTest` moves to `commonTest`, including its pathological-pattern cases, so both
  engines are held to the same syntax (no lookaround, no backreferences) and the same
  linear-time behaviour.

If the RE2 build in cinterop proves too costly, the fallback is to refuse user-authored badge
and auto-play patterns on tvOS and keep only the built-in ones. That's a product decision:
stop and ask rather than ship Kotlin `Regex` for these patterns.

**Verify:** as phase 1, plus `./gradlew :shared:allTests` once there's more than one target.

## Phase 3 — A common addon client

1. Add a `commonMain` addon client on Ktor (`ktor-client-core` in common; OkHttp engine on JVM,
   Darwin engine on tvOS) with kotlinx.serialization content negotiation. Start from
   `desktop/src/main/kotlin/com/fetch/desktop/data/AddonClient.kt`: it's already free of
   Android, uses `channelFlow` to stream results per addon, and has per-addon timeouts.
2. Switch the desktop app to it and delete its `AddonClient.kt`. The desktop app is the proof
   that the common client handles real addons. `:app` keeps its own repositories.
3. Consider lifting more of the desktop's platform-free logic the same way, each with its
   tests: `playback/AutoPlayPicker.kt`, `NextEpisodeRules.kt`, `UpNextCardRules.kt`,
   `PostPlayRecommendation.kt`, `data/WatchHistory.kt`. Only what tvOS's first version needs
   (see phase 6); the rest can wait.

**Verify:** `./gradlew :shared:jvmTest :desktop:test -Pfetch.desktopOnly=true`, and a manual
check of the desktop app against a few real addons (Cinemeta, a debrid stream addon).

### Progress

- [x] **1. The client.** `shared/src/commonMain/kotlin/com/fetch/tv/data/remote/addon/AddonClient.kt`,
  the desktop's client with the same rules: per-addon timeouts, answers streamed as they come,
  subtitles and meta falling through broken addons, "HTTP <code>" for a non-2xx answer.
  It decodes with `addonJson`, as Retrofit's converter did.
  - **Changed from the plan.** It makes requests through `AddonTransport`, a one-method interface,
    not Ktor in `commonMain`. Every Ktor OkHttp engine since 3.3 needs OkHttp 5. Putting Ktor
    on the JVM would have moved the Android app and the desktop from OkHttp 4.12 to 5 as a side
    effect.
  - **On the JVM** the transport is OkHttp (`OkHttpAddonTransport`, as Retrofit's suspend calls:
    enqueued, cancelled with the coroutine, body in its charset).
  - **On tvOS** it is Ktor 3.6.2's Darwin engine (`KtorAddonTransport`, `appleMain` only; 15 s to
    connect, 30 s between reads, as the desktop).
  - The health callback is `AddonRequestObserver`. Its outcome and kind enums moved to
    `:shared`, and the desktop keeps their old names as type aliases.
  - Tests: `AddonClientTest` (`commonTest`, 8, fake transport) and `OkHttpAddonTransportTest`
    (`jvmTest`, 3).
- [x] **2. The desktop on it.** `desktop/.../data/AddonClient.kt` is deleted. `AddonHealthTracker`
  is the client's observer. The desktop's own tests of the client, which go through OkHttp,
  pass unchanged. The check against real addons is #1540.
- [x] **3. What tvOS's first version needs.**
  - **Moved:** `WatchHistory` (local progress, Continue Watching, Next Up, caught-up shows) and
    its stored types (`ProgressFile`, `ProgressEntry`, `CaughtUpShow`, `FinishedTitle`,
    `PlaybackTarget`) are now in `com.fetch.tv.data.history`, with `WatchHistoryTest` and
    `AiringRulesTest` in `commonTest`.
    - Dates are kotlinx-datetime `LocalDate`, so desktop callers convert with
      `toKotlinLocalDate()`.
    - `resumeStart`'s "42.5%" uses `formatFixed`, Java's HALF_UP; there is a new test for it.
  - **Not moved:**
    - `AutoPlayPicker`: its parts (`StreamAutoPlaySelection`, the ranker) are common now; it
      moves when the Apple TV gets auto-play.
    - `NextEpisodeRules`, `UpNextCardRules` and `PostPlayRecommendation` belong to phase 7's
      next-episode and up-next work, and read desktop settings and skip segments.
    They move with that work.

## Phase 4 — tvOS targets and the XCFramework

1. ~~Add `tvosArm64()` and `tvosSimulatorArm64()` to `:shared`, Mac only.~~ Done in phase 2,
   on every host at the time: Kotlin compiled Apple libraries on Linux, and only linking and the
   tvOS tests needed a Mac. Since RE2's cinterop (#1541) they build on a Mac only. Phase 2
   needed them early. With the JVM target alone, `commonMain` is compiled
   only for the JVM, so nothing stops a JVM-only API landing there. Only the framework and
   link tasks below should be Mac-only.
2. Produce `FetchShared.xcframework` with the Kotlin `XCFramework` DSL. Export only a narrow
   façade (addon client, ranking, parsing, models), not every class, to keep Swift's view and
   the binary small.
3. Evaluate SKIE for Swift-friendly `Flow`s (as `AsyncSequence`), sealed classes and suspend
   functions. Check its tvOS support at the time. Without it, write thin Kotlin wrappers that
   take callbacks.
4. Add a `tvosSimulatorArm64Test` run to CI so `commonTest` (including `RegexGuardTest` and
   `ProfilePinHasherTest`) runs on Native.

### Progress

All done. The first macOS run passed (Xcode 26.6).
- [x] **The framework module.** `:tvos-kit` (`tvos/kit`) builds the static `FetchShared.xcframework`
  for `tvosArm64` and `tvosSimulatorArm64`.
  - It is a module of its own, not `:shared`: Kotlin/Native puts the whole public API of the
    module it builds into the header.
  - So the Swift API is the kit's alone: `FetchKit`, `FetchRequest`, `FetchDefaults`, and the
    summary types (`AddonSummary`, `MetaDetail`, `ProgressSummary`, …).
  - `:shared` is an `implementation` dependency, never exported.
  - Linking runs only on a Mac; compiling runs anywhere.
- [x] **SKIE: not used.** It is a compiler plugin pinned to Kotlin versions, and it lags new
  releases.
  - `FetchKit` takes completions instead, called on the main queue with a result or a message.
    `tvos/Fetch/FetchKit+Async.swift` wraps them as `async`, and cancelling the task cancels
    the Kotlin call.
  - Sources arrive as an `AsyncStream`.
  - Two names avoid clashes in Swift: `FetchRequest`, because Combine has a `Cancellable`;
    and `MetaDetail.overview`, because `description` would collide with NSObject's.
- [x] **Tests on the simulator.** `tvos.yml` runs `:shared:tvosSimulatorArm64Test` (all of
  `commonTest`) and `:tvos-kit:tvosSimulatorArm64Test` (`FetchKitTest`). `RegexGuardTest`
  runs there on C++ RE2 since 2e.

## Phase 5 — The `tvos/` app shell and an IPA in CI

1. `tvos/project.yml` (XcodeGen) generating `Fetch.xcodeproj`, which isn't checked in. One
   app target, no extensions yet. Settings:
   - Bundle id `com.fetch.tv` (as Android), deployment target tvOS 17 (needed for the public
     `AVDisplayCriteria` initializer used for frame-rate matching).
   - A "Run Script" build phase calls `./gradlew :shared:assembleFetchSharedXCFramework` (the
     task the XCFramework DSL generates).
   - `Info.plist`:
     - `NSAppTransportSecurity` → `NSAllowsArbitraryLoads` (addons and media servers are often
       plain HTTP on the LAN).
     - `NSLocalNetworkUsageDescription` and `NSBonjourServices` (phone config server, Jellyfin
       discovery).
     - `CFBundleShortVersionString` from `versionName`; a pre-release such as `1.3.0-beta.2`
       becomes `1.3.0`, with the full string in a custom key for About. `CFBundleVersion` from
       `versionCode`.
   - Asset catalog: the layered tvOS app icon (Brand Assets with App Icon – Small/Large and
     Top Shelf images) made from `assets/brand/`. `actool` fails without it.
2. A SwiftUI shell that calls into `FetchShared`: list the user's addons, show one catalog.
   Enough to prove the framework links and runs on a device.
3. `.github/workflows/tvos.yml` on `macos-latest`, path-filtered to `shared/**`, `tvos/**`,
   `gradle/**`, `*.gradle.kts`, the workflow file and `app/build.gradle.kts` (version):

   ```bash
   xcodebuild archive -project tvos/Fetch.xcodeproj -scheme Fetch -sdk appletvos -configuration Release -archivePath build/Fetch.xcarchive CODE_SIGNING_ALLOWED=NO
   ```

   then zip `Products/Applications/Fetch.app` into `Payload/` as `Fetch-<version>-tvos.ipa` and
   upload it as an artifact.
4. `release.yml`: build the IPA in a macOS job and attach it to the GitHub release.
5. `tvos/README.md`: how to install with Sideloadly and ATVLoadly, the 7-day re-sign with a
   free Apple ID (ATVLoadly refreshes automatically), and the one-year signature with a paid one.

**Verify:** sideload the CI artifact onto a real Apple TV 4K with Sideloadly and a free Apple ID (#1542).

### Progress

All done except the check on a device (#1542). CI builds `Fetch-<versionName>-tvos.ipa`
(1.7 MB) with no Swift or asset-catalog warnings.
- [x] **The Xcode project.** `tvos/project.yml`, generated with XcodeGen.
  - Differences from the list above:
    - The build script runs `:tvos-kit:assembleFetchSharedReleaseXCFramework`, with
      `-Pfetch.desktopOnly=true` so a Mac without the Android SDK can configure Gradle.
    - `ENABLE_USER_SCRIPT_SANDBOXING` is off for it.
    - `-lc++` is passed for Kotlin/Native's runtime.
    - `NSBonjourServices` is left out until something browses for services. Jellyfin and Plex
      discovery would also need the multicast entitlement, which free Apple IDs can't use.
  - The version comes from `tvos/scripts/version.sh`: 2.0.0 (2004), with `FetchVersionName`
    = `2.0.0-beta.4`.
- [x] **Icon and Top Shelf.** The layered icon (red gradient behind, the white glyph in front)
  and the Top Shelf images, from `assets/brand/` by `tvos/scripts/make_icons.py`.
- [x] **The SwiftUI shell**, grown into phase 6's app.
- [x] **CI.** `tvos/build-ipa.sh` does the whole build (Gradle, XcodeGen, an unsigned
  `xcodebuild archive`, then zipping `Payload/`).
  - `tvos.yml` runs it on every branch that changes the app's inputs and uploads
    `fetch-tvos-ipa`.
  - `release.yml`'s `tvos` job attaches the IPA to the release without gating it.
- [x] **`tvos/README.md`.**

## Phase 6 — The first usable version

Scope it to the core loop. Every item reads or writes through `FetchShared` where the logic
exists there.

- Add, remove and reorder addons; the phone-config QR flow can wait (see phase 7).
- Home: catalogs from addons, with Continue Watching first.
- Search across addon catalogs.
- Detail page for movies and series, with seasons and episodes.
- Sources: parsed chips and Best match, ranked by the shared `StreamRanker` with the same rules
  as Android, against what the Apple TV can decode.
- The player (below).
- Local watch progress and Continue Watching, stored on the device.
- Profiles and parental PIN, if the shared rules are ready; otherwise phase 7.

### Progress

- [x] Add, remove and reorder addons (Addons tab). Each profile's list is kept by the kit
  (`DeviceAccount`) and synced with the website; Cinemeta is the default. Lists kept in
  UserDefaults by earlier builds are adopted once. The phone-config QR is #1544.
- [x] **Home:** Continue Watching (progress bars, Next Up labels), then the first page of each
  catalog that can be browsed without picking a filter, in addon order. View all under a row
  pages through the whole catalog, with a Genre menu of the genres the addon declares, loaded
  as its `genre` extra (`catalogGenres`, `catalog(…, genre:)`), as the Android TV's See all.
  Year, Rating, Sort and Hide watched work on the titles loaded, as the Android TV's
  `applyDiscoverFilters` (`DiscoverRules.filterLoaded`, JVM-tested; kit `seeAllFilter`).
  Home's All · Movies · Shows (· Anime) filter (done: kit `HomeFilter`, the Android TV's
  HomeContentFilter, kept in the synced `layout_settings.home_content_filter`).
- [x] **Search** across every catalog that takes "search", waiting for typing to pause.
- [x] **Detail page:** backdrop, facts, plot, and Play/Continue. Shows have a season picker
  (specials last) and episodes with watched ticks.
  - Shuffle for shows, as the Android TV's, while the profile's synced
    `layout_settings.random_episode_enabled` is on: the shared `EpisodeShuffle` and
    `RandomEpisodePicker` pick (`shufflePick`), and each show's choice is kept per profile in
    `shuffle/<profile>.json` (`shuffleSettings`, `setShuffle`). While on, Play is the visit's
    shuffled episode unless one is part-watched. In the player, Up Next and autoplay go on to a
    shuffled episode while the show shuffles (`nextEpisode`, the `PLAYBACK` surface), as the
    Android TV's `EpisodeShufflePlayback`. On Home, a shuffling show's Continue Watching card
    has the shuffle badge (`ProgressSummary.shuffle`). As on the Android TV's Home (#1639, shared
    `ShuffleContinueWatching`): its Next Up card names Home's own shuffled pick for the visit
    (the `HOME` surface, a new visit each time Home shows; `ProgressSummary.shufflePick`) and
    plays it, once the show's episodes are known (else it says Shuffle and opens the page, which
    plays its own pick); and a caught-up show keeps a card in Continue Watching while it
    shuffles, until it is removed from there (back once watched again). Display only: the saved
    progress is unchanged (`docs/architecture/watch-sync.md`).
- [~] **Sources.** Every addon's sources in one list, ranked as each answer arrives by the
  shared `StreamRanker` with the profile's Stream Selection rules (synced from the website;
  defaults while unpaired). "Play best match" on top; each source has its parsed chips (4K,
  DV P8, HEVC, DD+ Atmos, size, Cached), why auto-play would skip it, and why it can't play
  (torrent, external, YouTube). Addons that failed are listed with why.
  - The Apple TV's capabilities (`AppleTv4K` in the kit): every codec FFmpeg decodes, 4K,
    HDR10, HDR10+, HLG, Dolby Vision 5 and 8; no audio passthrough (tvOS sends PCM), FFmpeg
    decodes TrueHD and DTS-HD. AV1 4K is software-decoded: #1543 checks it keeps up.
  - Stream badges, as on the Android TV app: the profile's badge packs and display switches
    synced from the website (`SyncedStreamBadges`, read like `StreamBadgeSettingsDataStore`,
    the defaults while unpaired). Each source shows the image badges its packs match, on their
    fill and outline; the "SIZE 4.2 GB" chip; and the addon's logo and name, each behind its
    switch, with badges above or below the row. Patterns run on RE2 (2e).
  - A source's menu offers "Prefer this addon" and "Never play <group> releases", saved
    in the profile's rules on the website (`sourceRules`, `addSourceRule`). The rest of the
    rules are edited in Settings › Playback › Stream ranking (shared `RankingRuleRows`,
    `RankingRulesView`); the badge packs are read here but edited on the website.
- [~] **The player.** Two engines; #1543 confirms the choice on a real Apple TV.
  - AVPlayer for HLS and MP4/MOV (by the address); a source it can't open goes to mpv.
  - mpv through MPVKit 1.1.1 (LGPL product), `vo=gpu-next` with Vulkan over MoltenVK into a
    `CAMetalLayer`, `hwdec=videotoolbox`, as MPVKit's tvOS demo does (`MPVPlayer.swift`).
    Controls: play/pause; skip back 10 s and forward 30 s while playing; scrubbing while paused
    (accelerating steps from 10 s to 5 min, confirmed with play); an Audio & subtitles panel
    (down or up; tracks from mpv's `track-list`, labelled by language, title, codec and
    channels; subtitle size, colour, outline or box and position kept in UserDefaults;
    `sub-delay` in quarter seconds per video); Menu to close.
  - Both resume, save the position every 10 s and on exit, and report start, pause and stop
    for watch sync. The end of a file records the finish, then goes on to the next episode or
    closes.
  - Addon subtitles in mpv (#1544): the addons' subtitles listed under the file's own, the
    profile's synced languages first (`SubtitlePicks`, `commonMain`, JVM-tested), and the
    Android TV's automatic choice from the synced "Subtitle language", "Second choice", "Use
    forced subtitles" and "Subtitles turn on" (file track first, then an addon's, forced only
    when the audio is in your language). A chosen one is loaded with `sub-add`. Apple's player
    doesn't take them: it can't add a subtitle file to a progressive stream.
  - Frame-rate and dynamic-range matching in mpv: `video-params` and `container-fps` give
    `AVDisplayCriteria(refreshRate:formatDescription:)` (`DisplayMatch`), reset on close; tvOS
    applies it when Match Content is on.
  - Swipe-distance scrubbing (a pan recognizer for the remote's indirect touches on the
    window), thumbnails while scrubbing (`MPVThumbnails.swift`: a second mpv with `vo=libmpv`
    and the software render API, keyframe seeks, not for live, HLS or DASH), and HDR output
    behind a device switch (`target-colorspace-hint` and an EDR layer; off by default until
    #1543 checks it on real TVs).
- [x] **Player extras** (#1544, item 8 and the sleep timer from item 9).
  - Skip segments: the desktop's IntroDB, AniSkip and Anime-Skip clients ported to
    `commonMain` on `HttpTransport` (`data/skip`), with Simkl's anime ids (`SimklAnimeIds`, now
    with the IMDb id and TVDB numbering) and the same best-of merge.
  - `PlaybackExtras` puts the shared `SkipSegmentRules` and `NextEpisodeCardRules` together
    per position: auto-skip, the Skip button and its wording, when Up Next shows and when its
    countdown may run.
  - Settings come from the website's copy of the Android TV's `player_settings` and
    `animeskip_settings` (`SyncedPlayerExtras`), with its defaults and limits; the Anime-Skip
    client id is a synced provider key.
  - Next-episode autoplay: `FetchKit.nextEpisode` and `nextEpisodePick`, by the shared
    `NextSourceRules` (#1642): the last episode's binge group as soon as it shows up ("Prefer the
    same group", with "Fall back" off nothing else), the next file of the same release, a best
    match good enough to start early ("Start early"), else the best match once every addon
    answered. `EpisodePlayback.swift` swaps in the next player and says "Same release as last
    episode" when that decided it.
  - The next episode's sources are asked for before this one ends (#1633,
    `preload_next_episode_sources`): `PlaybackExtras.State.preloadNext`, a source timeout's worth
    (10 to 30 seconds) before the Up Next card, kept in `SourcePreload` (`PlayerExtras.swift`).
    Not while the sleep timer stops at the end of the title.
  - Reused links and binge groups (#1642, shared `StreamLinkMemory`, per profile in
    `stream-links.json`): with "Reuse last link" the sources list offers "Plays your last link"
    within its cache hours; with "Reuse binge group" Play best match takes the release the show
    last played from. A link that didn't open is forgotten.
  - "Try the next stream when one fails": a source that doesn't open is followed by the next one
    Best match would take (`FetchKit.sourceAfterFailure`, at most 5 in a row); the error screen
    has "Choose another source" either way. With Auto stream selection, Play picks by itself
    too (below).
  - Sleep timer as on the Android TV (`SleepTimer` in `PlayerExtras.swift`).
  - mpv draws Skip and Up Next itself; AVPlayer uses `contextualActions` and
    `transportBarCustomMenuItems`.
  - Settings › Playback (`PlaybackSettingsView.swift`) edits the profile's skip, Up Next,
    autoplay, "Are you still watching?", post-play, best-match and ready-check switches on the
    website (`SyncedPlayerExtras.with`, through `DeviceAccount.editSettings`), stored as the
    Android TV stores them; its other player keys are kept.
  - The Up Next threshold and the movie recommendation timing are edited in Settings ›
    Playback too. Not done: Anime-Skip can't be changed on the Apple TV (change it on another
    device).
  - Play's own pick (the Android TV's direct auto-play, shared `DirectAutoPlay`): Auto stream
    selection's mode, wait, allowed addons and start-early switch (`SyncedStreamAutoPlay`,
    `stream_auto_play_*`), edited in Settings › Playback; `SourcesView` shows "Finding stream
    source" and plays the pick. Regex match runs on RE2 (`SafeRegex.apple.kt`), so #1541 no
    longer blocks it.
  - Audio language (shared `AudioLanguagePreference`, `preferred_audio_language`,
    `secondary_preferred_audio_language`), skip steps and control timings
    (`SyncedPlayerControls`), Night mode and Number of channels (kept on the device, as
    `keptOnDevice` on the Android TV); mpv no longer selects subtitles before Fetch does.
  - The Android TV's mpv startup and mid-playback stall watchdogs, ported to shared
    (`MpvStartupWatchdogPolicy`, `MpvMidPlaybackStallPolicy`) and run by the kit's
    `PlayerWatchdog` for mpv and AVPlayer.
  - **Stopgap for MKV: "Open in Infuse/VLC"** (#1544, item 1).
    - Implementation: `tvos/Fetch/ExternalPlayers.swift`, using `infuse://x-callback-url/play`
      and `vlc-x-callback://x-callback-url/stream`.
    - When a player is installed, picking a source asks where to play it. A link that looks
      like MKV, AVI or WebM gets a warning.
    - Addons › Playback sets a default.
    - The player's error screen offers the installed players.
    - Progress in another player isn't recorded.
- [x] **Media servers** (#1544, item 7).
  - The desktop's Jellyfin, Emby and Plex clients moved to `commonMain` on `HttpTransport`
    (`data/mediaserver/client`); the desktop and the Apple TV share them.
  - `DeviceMediaServers` keeps each profile's servers in the Keychain (`mediaservers.<slot>`,
    with the website profile that signed in, as tracker sign-ins are), asks every enabled
    server for a title's copies alongside the addons (12 s each, labelled "Jellyfin · Den",
    ranked first by "Prefer my own library"), opens server-only titles (`srv1:` ids) from
    their server, and reports the stop (and played, when finished) back to it.
  - Settings › Media servers: Jellyfin and Emby by address, user and password; Plex by a code
    at plex.tv/link; libraries picked per server; off or removed.
  - Home gets "Recently added" for each picked library.
  - The servers' resume points join Continue Watching (`FetchKit.refreshServerResume`, the
    desktop's `WatchHistory.mergeRemote`), and View all browses a whole library.
  - Filter rows (Settings › Filter rows): Home rows over a picked library (genre, years, watched,
    lowest rating, order, filtered by the server) or a genre-taking addon catalog, placed after
    their source's row, per profile on the device. The model and file format are shared with the
    desktop (`domain/filterrows/FilterRows.kt`).
  - Not yet: the transcoding quality choice (desktop only).
- Live TV, part 1 (addon channels): a Live TV tab, turned on in Settings, lists the `tv` catalogs'
  channels with what is on now and next from each channel's meta; shared rules in
  `domain/livetv/LiveTv.kt`. A channel played from it skips the watch hooks, as on the Android TV.
- Live TV, part 2 (Jellyfin and Emby): servers that answer with channels (asked as on the Android
  TV) are sources too; the shared client lists channels and the guide (`/LiveTv/Channels`,
  `/LiveTv/Programs`) and opens a channel through `PlaybackInfo` with `AutoOpenLiveStream`, and the
  stop report closes it.
- Live TV, part 3 (Plex): the shared Plex client lists the DVRs' enabled lineup channels and the
  EPG grid, and plays a channel by tuning it (`/livetv/dvrs/<dvr>/channels/<id>/tune`) and
  streaming the tuned session through the universal transcoder; the stop report ends that
  transcode. Ids are the Android TV's `livetv:<dvr>:<channel>`.
- Live TV, part 4 (XMLTV): an XMLTV address per live addon (Settings › Live TV), read by a plain
  scan in shared code (`domain/livetv/Xmltv.kt`, no regex or XML library) and matched to channels
  as on the Android TV; gzipped files are unpacked with Foundation. A day of programmes is kept
  for 6 h, and a failed read retried after 5 min.
- Live TV, part 5 (changing channel): in the mpv player, left and right while a channel plays
  step through the list it was picked from, wrapping at the ends; the old channel's player closes
  (its server stream is let go) and the new one's best source plays.
- Live TV, part 6 (recordings): a Recordings row under the guide lists each Live TV server's
  finished recordings (`/LiveTv/Recordings`; Plex's completed grabs from `/media/subscriptions`),
  as the Android TV does; a recording plays as the server's item, so it keeps a resume point.
- Live TV, part 7 (#1694): a grid guide with programme details, a channel number pad and Last
  channel; channel changes from Apple's player's transport bar; a change plays the first source
  that answers, tries the next when it won't start, and goes back to the channel before when
  nothing plays; episode titles in server guides; Home's Live now row (`FetchKit.liveNow`, over
  the shared `core/livetv/LiveSports.kt`).
- Live TV, part 8 (parity with #1700): the choices sync as `live_tv_settings` (shared
  `SyncedLiveTv`; `LiveTvChanges` holds those the website doesn't have yet, and moves what earlier
  builds kept here only); a channel's last stream first, then the first answer, and reconnects
  after 1, 2 and 4 s (shared `LiveStreamMemory`, `EpisodePlayback.channelStopped`); reminders
  (shared `LiveTvReminder`, `LiveReminderHost`), the one-time offer (`LiveTvOffer`), guide search
  (shared `LiveTvGuideSearch`), favourite teams and leagues in Live now, start on the last channel.
  Not yet: Live now's games coming up (#1679) and recording a programme (#1690), whose server
  calls only the Android TV has.
- [x] **Local watch progress and Continue Watching** on the device. The shared `WatchHistory`
  writes the desktop's `progress.json` in Application Support, so Next Up follows the same
  rules as the other apps.
- [x] **Profiles, the PIN and Fetch website sync** (#1544, items 4 and 5).
  - Pairing through the hub (code and QR) or a website's address; the sign-in and profile
    tokens in the Keychain.
  - The website's profiles by slot, PINs checked online and kept as a hash for offline use.
  - Each profile's addons (the TV's sync rules, in shared `DeviceAccount`), Home layout, and
    watch state through the desktop's tracker, now shared (`WebsiteWatchTracker`);
    `docs/architecture/watch-sync.md` covers the Apple TV.
  - Parental controls: the profile's age limit with TMDB's ratings (cached for 30 days) and the
    kids rules (approved titles, screen time, bedtime, hard stop, autoplay cap), in the kit's
    `Parental.kt` on shared `KidsRules` and `TmdbCertifications`.
  - Library tab: website lists (read with `lists`/`listItems`, not through the watch tracker,
    so watch sync is unchanged), Trakt and MDBList shelves, and the watch history from
    `progress.json`; type, watched and the Android TV's sorts (`arrangeLibrary`).
  - Library › Manage lists, as on the Android TV: the profile's Trakt lists (name, description,
    privacy, order) and MDBList's own static lists (name, private or public) created, edited and
    deleted (`managedLists`, `createLibraryList`, `updateLibraryList`, `deleteLibraryList`,
    `moveLibraryList`), each change edited into the `ShelfKeeper` shelf so Home and the Library
    show it without reading the service again. The website's lists (all but its watchlist;
    name and description) are created, renamed and deleted the same way, read from the website
    each time, and the title page's copy of them is dropped after each change.
  - Cast pages: shared `TmdbPeople` (person, combined credits, search by name, a credit's
    IMDb id) on `HttpTransport`; the detail page's cast row and `PersonView`; `tmdb:` ids
    resolve to IMDb for the addons, and are rated by TMDB id for parental limits.
  - Calendar tab: the website's calendar (shared `FetchWebsiteClient.calendar`) for the days
    ahead and the past week, grouped by local air day as on the Android TV (`groupCalendar`);
    a mark goes through the detail page's `setWatched`. A profile only on this Apple TV gets
    the Android TV's watch-history calendar (shared `LocalCalendar` and `TmdbCalendar`: its
    recent series from this Apple TV's history, each one's last and next episode from TMDB with
    the build's `TMDB_API_KEY` or the profile's key). Not yet there: the week's other episodes
    of a season, watchlist films and Trakt's air times, which the Android TV's adds.
  - Local lists (shared `data/lists/LocalLists.kt`, the Android TV's `LocalListsReducer`; kit
    `LibrarySources.LOCAL`, `local_lists.json` per profile) for a profile without the website:
    Manage lists, the Library and `localListMembership`/`setLocalListed` for the title page.
  - Collections on Home (read-only): the desktop's `CollectionsCodec`, its TMDB sources
    (`TmdbCollectionSources`, now on a `TmdbRawSource`) and the source helpers it shares
    (`CollectionSources`) moved to shared `data/collections`; the kit reads folder sources as
    the desktop's `CollectionSourceResolver` does, except local lists.
  - A source's long-press rules (prefer its addon, never its release group): the Android TV's
    `SourceRules` moved to shared, written to the website with `DeviceAccount.editSettings`
    (the settings read fresh and the rule applied to them, read again after a 412).
    `make_strings.py` now reuses the TV's translations of `%1$s` strings for `%@` keys.
  - A parent adding screen time at the limit (15 or 30 minutes, or no limit until midnight),
    behind the main profile's PIN, as the Android TV's `ScreenTimeLimitDialog` does.
  - A title's page puts it on or off the profile's website watchlist and lists (not smart
    lists), as the Android TV's list buttons do: the kit's `WebsiteShelf`, read once every five
    minutes and edited in place (`fetchListMembership`, `setFetchWatchlisted`, `setFetchListed`).
    A change in Library › Manage lists drops that copy, and a read of it begun before the change
    can't put it back (`websiteListRevision`). When the website takes a list change but the read
    after it fails, Manage lists shows its last read with the change edited in, so the change
    isn't made twice.
  - Collections are edited in Settings › Home folders, website lists in Library › Manage lists,
    and the synced settings in Settings › Layout, Details, TMDB, MDBList ratings, Anime Skip,
    Tracking and Playback (below).
- [x] **Trakt** (#1544, item 6). Settings › Trakt connects the open profile by Trakt's device
  code (and a QR code), as on the Android TV app; the tokens are kept in the Keychain by profile
  slot and website profile, and refreshed before they expire.
  - Playback scrobbles start, pause and stop to Trakt (100% once finished by the TV's rule), next
    to the website. A failed Trakt scrobble is dropped, as on the desktop.
  - Continue Watching takes Trakt's resume points, watched marks and Next Up as the desktop does
    (shared `TrackingProgress`), by the profile's synced watch progress source
    (`trakt_settings.watch_progress_source`); Trakt is read at most every five minutes.
  - `TRAKT_CLIENT_ID` (and `TRAKT_CLIENT_SECRET`) reach Info.plist from the repository secrets in
    `tvos.yml` and `release.yml`; without them Settings says this build has no Trakt.
  - Home has the profile's Trakt watchlist and lists (up to 20) as rows; a title's page adds it
    to or takes it off the watchlist and each list. Read at most every five minutes; a change made
    on the TV shows at once without reading Trakt again.
  - Mark watched by hand: a movie, an episode, a season, or every episode up to one. Shown at
    once, sent to the website when paired (its queue keeps a mark it doesn't take) and to Trakt's
    history when connected.
  - A title's page shows More like this and the most liked comments from Trakt (no sign-in
    needed), for titles with an IMDb id. More like this follows the profile's synced
    `more_like_this_source` (shared `MoreLikeThisChoice`, `FetchKit.moreLikeThis`): Trakt, Simkl
    while connected, else TMDB's recommendations when the profile uses them, as the Android TV.
- [x] **Simkl** (#1544, item 6). Settings › Simkl connects the open profile by Simkl's PIN (and a
  QR code to simkl.com/pin), as on the Android TV app, kept in the Keychain as `simkl.<slot>`.
  - The desktop's Simkl client moved to `:shared` (`SimklClient` on `HttpTransport`); the desktop
    keeps its names through typealiases.
  - The kit's Trakt sign-in became `TrackerLink`, with `TraktLink` and `SimklLink` on it (Trakt's
    Keychain key and format unchanged); `FetchKit` keeps one `TrackerSync` per tracker, so Simkl
    scrobbles, takes hand-made marks and fills Continue Watching by the same rules as Trakt.
  - `SIMKL_CLIENT_ID` reaches Info.plist like Trakt's id.
  - Simkl's status lists (Watching, Plan to watch, On hold, Completed, Dropped) are Library
    lists, and a title's page moves it between them (`SimklShelf` on the kit's `ShelfKeeper`, read
    with the shared `SimklClient.statusLists`). Removing asks first, as Simkl clears the watched
    history and rating with it; the Android TV app asks only when there is some, which the
    Apple TV doesn't read.
- [x] **MDBList ratings** (#1544, item 6). A title's page shows MDBList's ratings by the
  profile's synced `mdblist_settings` (on or off, which providers, their order), as on the
  Android TV app.
  - The MDBList key comes from the website's provider keys (`DeviceAccount.pullProviderKeys`,
    read-only, kept in the Keychain by website profile, gone with the sign-in).
  - `MdbListHttp` (now on `HttpTransport`, with a portable `Retry-After` date parse held to
    java.time by `IsoTimeParityTest`), `MdbListRatingsLookup` (named apart from the app's own `MdbListRatingsClient` in the same package) and the rating labels and
    formatting moved to `:shared`; the desktop uses them.
- [x] **MDBList lists** (#1544, item 6). Settings connects an MDBList account by its OAuth device
  sign-in (`MDBLIST_CLIENT_ID`, as on the Android TV app); Home shows its watchlist and lists as
  rows, and a title's page puts it on or off the watchlist and the profile's own static lists.
  - `MdbListAccountClient` and its models moved to `:shared`; the desktop uses them, keeping
    `MdbListCredentials` and its `mdblist.json` file.
  - The kit's sign-in base became `AccountLink` (Keychain, refresh, sign-out), with `TrackerLink`
    adding the watch state for Trakt and Simkl and `MdbListLink` on `AccountLink` alone. MDBList
    tokens refresh a minute before they expire, as on the Android TV and desktop apps; Trakt's
    and Simkl's keep the day's margin.
  - The Trakt watchlist and lists cache became `ShelfKeeper`, which MDBList's uses too, and the
    detail page's `ListMembership` and lists sheet serve both.
  - Library › Manage lists creates, renames and deletes the profile's own static lists (see
    the Library item). Library lists (`mdbListLibraryLists`, `MdbListShelf.without`) hides lists
    from Home, the Library and the Lists button, in the profile's `mdblist_hidden_lists.json`.
- [x] **MDBList watch sync** (#1544, item 6). Scrobbles, Mark watched and Continue Watching, as
  the desktop does: the desktop's MDBList sync client and models moved to `:shared`
  (`data/mdblist/sync`, the desktop keeping its names by typealias and its journal cache), and
  `MdbListLink` became a `TrackerLink`, read and written by the same `TrackerSync` as Trakt and
  Simkl. Resume points at 80% or past, in a dropped show or season, or without an IMDb id stay
  out; no Next Up of its own (its history has no times), as on the desktop.
- [x] **AniList** (#1544, item 6). Settings connects AniList with the token AniList shows after
  signing in on a phone (QR code; pasted from the iPhone's Apple TV keyboard), as the Android TV's
  phone page takes it (`ANILIST_CLIENT_ID`). Finishing an anime episode moves the entry forward.
  - The Android TV's progress rule (`AnimeList.kt`) and `AnimeTarget`/`flatAnimeEpisode` moved to
    `:shared` (same package; the app uses them unchanged). `AniListClient` (GraphQL on
    `HttpTransport`), `SimklAnimeIds` (Simkl's public id lookups, by `search/id` rather than the
    redirect the Android TV follows by hand) and `AnimeEntryLookup` (the Android TV's
    `AnimeEntryResolver` rules) are new there.
  - `AccountLink` takes a token sign-in (`signInWithTokens`), and a token past its end with
    nothing to renew it reads as signed out.
- [x] **MyAnimeList** (#1544, item 6). Settings connects MyAnimeList by its PKCE sign-in, begun
  by a QR code whose link carries the verifier and finished with the code pasted from the
  callback page (`MAL_CLIENT_ID`, `MAL_REDIRECT_URI`), as the Android TV's phone page does.
  Finishing an anime episode moves the entry forward; the sign-in renews before it expires.
  - `malStatusOf`, `malStatusName` and `parseMalCallback` moved to `:shared` (same package; the
    app uses them unchanged). `MalClient` (on `HttpTransport`) is new there.
  - AniList and MyAnimeList share one `AnimeEntryLookup` in the kit.
  - The callback page's wording also names the Apple TV.
- [x] **AniList and MyAnimeList imports** (#1544, item 6). Settings imports either list as
  watched marks on the profile, by the Android TV's rules (`buildAnimeListSnapshot`), shared as
  `animeListWatchedIds`; `AniListClient.animeLists` and `MalClient.animeList` read the lists.
  The marks stay on the Apple TV: the website, Trakt and Simkl take IMDb ids only.
- [x] **Import from another source** (parity round, item 5). Settings › Import from another source
  (`ImportView`) copies the watch history and resume points of the website, Trakt, Simkl,
  MDBList or this Apple TV into the profile's source of truth (its watch progress source while
  connected, else this Apple TV), by the Android TV's rules: `planTrackingImport` and its alias
  matching moved to `:shared` (`TrackingImportPlan.kt`, same package; the app uses it unchanged),
  and `TrackingImportSnapshots` reads and writes the snapshots. Marks are only added; a resume
  point is copied unless the target has a newer one; another profile opening stops the rest.
  - Importing from a Stremio account (done): `StremioImport.kt` moved to `:shared` (same
    package; the app uses it unchanged) with a common `zlibInflate` (the JDK's `Inflater`;
    Foundation's DEFLATE on tvOS) for the watched bitfield, and `StremioAccountClient` (on
    `HttpTransport`) for the link code, library and sign-out. Kit `stremioLinkCode` and
    `importFromStremio` wait for approval, fetch series episodes from the addons and write as the
    other imports do.

### Player

AVPlayer plays only HLS, MP4 and MOV. Most debrid links are MKV, so the main engine is an
FFmpeg-based one. Pick in a short spike at the start of this phase, on a real Apple TV 4K (#1543):

- **MPVKit** (libmpv for Apple platforms): closest to the existing mpv engines on Android and
  desktop, libass for ASS/SSA built in.
- **VLCKit for tvOS**: mature, broad format support.
- **KSPlayer**: FFmpeg plus AVFoundation rendering; HDR handling is its strength.
- **AetherEngine**: what MPVKit's README now recommends for production use.

On MPVKit (checked December 2026):
- It ships through SwiftPM as prebuilt xcframeworks, LGPL (`MPVKit`) or GPL (`MPVKit-GPL`).
- Its README says Metal is "only a patch version" and that it "will not be maintained too
  frequently".
- [NuvioMedia/MPVKit](https://github.com/NuvioMedia/MPVKit) is a fork. Its README badges show
  older mpv and FFmpeg than upstream (mpv 0.41 / FFmpeg 8.1 against 0.42 / 9.1), it lists no
  changes of its own, and Nuvio publishes no Apple app.
- Start from upstream; Nuvio's fork adds nothing we need.

Choose on: MKV with HEVC Main10 HDR10 and Dolby Vision profile 8 (does it fall back to the
HDR10 base layer?), E-AC3 with Atmos, TrueHD and DTS output, ASS subtitles, seeking speed on a
remote debrid link, licence (LGPL/GPL implications for distributing the IPA), and binary size.

Keep AVPlayer as a second engine for HLS/MP4, where it does Dolby Vision and Atmos best.
Expect these differences from Android, and say them in Settings:

| Android | tvOS |
|---|---|
| AC3/E-AC3/TrueHD/DTS passthrough | No general bitstream passthrough. Decode to multichannel LPCM; Atmos only through AVPlayer with E-AC3 |
| Refresh-rate matching | `AVDisplayManager.preferredDisplayCriteria` with `AVDisplayCriteria(refreshRate:formatDescription:)`; only works when the user has Match Content on |
| External player hand-off | URL schemes only (Infuse, VLC) |

## Phase 7 — Parity backlog

Unordered; each becomes its own plan when picked up. #1544 tracks them all. For each item it
gives what Android and the desktop have today, what's shared, what tvOS needs, what blocks
it, and a suggested order. It adds "Open in Infuse/VLC" as a first quick win.

- Phone-config QR server and backup/restore (done, #1631: Settings › Configure from phone, a
  Swift server on Network.framework, `tvos/Fetch/PhoneSetupServer.swift`, with the Android TV's
  pairing rules; the open profile's addons, each confirmed on the Apple TV, and the Android
  TV's `fetch-backup` file, written and read by the shared `TvBackupFormat` and the kit's
  `exportBackup`/`restoreBackup`. Not the Android TV's remote, keyboard, accounts or ranking pages).
- Fetch Sync with the self-hosted website, Trakt, Simkl, MDBList, AniList, MyAnimeList. Parity
  round (December 2026, watch-sync.md): Remove from Continue Watching removes the resume points on
  the website, Trakt, Simkl and MDBList as the Android TV's `removeProgress` does; finishes those
  trackers and AniList/MyAnimeList didn't take, and removals, wait in a per-profile outbox on disk
  (kit `Outbox.kt` over shared `TrackingOutbox`, the Android TV's `ScrobbleOutbox` limits); Trakt
  episode mapping moved to `:shared` (`TraktEpisodeMapping.kt`) for scrobbles, marks and reads;
  Jellyfin, Emby and Plex hear start, pause, resume and progress, take manual marks both ways
  (`DeviceMediaServers.setPlayed`, `playedStates`), and a catalog title's mark reaches each
  server's copy of it by IMDb id (`mirrorPlayed`, the Android TV's `ServerWatched.mirror`).
- Jellyfin, Emby and Plex libraries (done: "Media servers" above).
- Skip intro/recap (IntroDB, AniSkip, Anime-Skip), next-episode autoplay, up-next card (done:
  "Player extras" above).
- "Are you still watching?" (done: the synced `still_watching_*` settings and a kids profile's
  autoplay cap, by the shared `StillWatching`, the Android TV's effectiveStillWatching).
- Subtitle timing, style and size (done in mpv); sleep timer (done); addon subtitles (done in mpv).
- Not interested and Hide watched (done: kit `HiddenTitles`, the Android TV's synced
  `hidden_titles` feature, one `title:<kind>:<id>` key per title; on the device unpaired).
- Playback speed, audio delay (the device's, plus the addon's `behaviorHints.audioDelayMs`) and
  chapters (done in mpv). Chapters named like an intro, recap or credits give the Skip button its
  parts when IntroDB, AniSkip and Anime-Skip have none (done in mpv: the Android TV's
  `ChapterRules` moved to `:shared`, `PlaybackExtrasSession.withChapters`,
  `PlayerExtrasModel.useChapters`). The device's delay is kept per audio output, as the Android
  TV's "Remember audio delay per device" does (`AudioDelay`, by `AVAudioSession`'s current
  route; a route change mid-film applies the new output's delay).
- Player and playback parity (done, the Android TV's): Play's own pick (Auto stream selection),
  preferred and secondary audio language, the mpv startup and mid-playback stall watchdogs (for
  AVPlayer too), Night mode and Number of channels, skip steps and control timings, aspect modes
  (shared `AspectScale`), track memory per title (shared `RememberedTracks`), the sleep timer's
  Custom lengths and Stream info, all in mpv; mpv no longer picks subtitles before Fetch does.
  Then (done): Play manually where Play would pick a source; "Prefer this next time" (shared
  `PreferNextTime`, kit `recordManualPick`/`takePreferenceSuggestions`/`applyPreferenceSuggestion`);
  in AVPlayer an HLS Video quality menu (shared `HlsQuality`, read from the master playlist,
  applied as `preferredMaximumResolution`), Go live (the seekable window's end less
  `recommendedTimeOffsetFromLive`), aspect modes (`videoGravity`, plus a transform on its
  `AVPlayerLayer` for the zooms and fits), track memory (`AVMediaSelectionGroup`) and the
  Custom sleep timer; Infuse gets `sub` and `position`, as its x-callback API documents.
  Then (done): subtitle Sync Line in mpv, for an addon's subtitle file, read by the kit
  (`subtitleLines`) with the Android TV's parser and rules (`PlayerSubtitleCueParser`,
  `SubtitleSyncCue`, `selectAutoSyncVisibleCues` and the delay formula, `SubtitleLineSync`,
  moved to `:shared` in the same package).
  Then (done): Night mode in AVPlayer for files it reads itself (MP4, MOV), by an
  `MTAudioProcessingTap` running the Android TV's `AudioDynamics` (moved to `:shared`; its numbers
  reach the Swift tap through kit `NightModeDynamics`), attached only while it's on. A tap doesn't
  reach HLS audio, so with Night mode on an HLS stream opens in mpv.
  Not done: a subtitle or start position for VLC (its x-callback `stream`
  action documents only `url`, `x-success` and `x-error`).
- Trailers (YouTube): a Trailer button on the detail page (done: "Trailers" in
  `tvos/README.md`). The addon's YouTube id goes to YouTube's visionOS and iOS InnerTube clients
  (shared `YouTubeTrailers`, from the Android TV's InAppYouTubeExtractor), whose HLS manifest
  AVPlayer plays. Autoplay in place of the page or behind it follows the profile's synced
  `trailer_settings` (shared `SyncedTrailerAutoplay`; `AutoTrailer` in `TrailerPlayer.swift`, as
  the Android TV's `MetaDetailsViewModel` idle timer). TMDB's trailers come first, as the Android
  TV's `TrailerService` picks them (shared `TmdbTrailers`: the synced `tmdb_settings` language
  and Trailers switch, its best three, then the addon's; `FetchKit.trailerIds`). The Android TV's
  4K cap is a setting of that device alone, so it isn't followed here.
- Top Shelf extension in place of Android's Watch Next row (done). A second target needs its
  own App ID and an App Group, which free Apple IDs handle poorly (few App IDs per 7 days), so
  it is optional and the default IPA stays one target.
  - `project.yml` includes `topshelf.yml` when `FETCH_TOP_SHELF=true`. That file adds:
    - the `FetchTopShelf` tv-app-extension (`TopShelf/ContentProvider.swift`);
    - the App Group entitlement on both targets (`FETCH_APP_GROUP`, default `group.com.fetch.tv`);
    - the `fetchtv://` URL scheme.
  - The app writes Continue Watching to the group's UserDefaults when it changes
    (`TopShelfFeed.swift`, from `AddonStore.continueWatching`) and calls
    `topShelfContentDidChange`.
  - The extension shows one sectioned row of those cards. An item's display action opens the
    title's page; Play starts it, as a Home card does.
  - The app handles the links in `onOpenURL` (`AddonStore.openRequest`, opened on Home).
  - CI builds both IPAs: `-tvos.ipa` and `-tvos-topshelf.ipa`.
- Translations from `app/src/main/res/values-*/strings.xml` (done: "Language" in
  `tvos/README.md`). `tvos/scripts/make_strings.py` runs before XcodeGen and writes
  `Fetch/Localization/<lang>.lproj/Localizable.strings`: each English literal in the Swift app
  (and in the kit's and shared Kotlin) that the TV app has, exactly or loosely as the desktop's
  StringCatalog matches, mapped to that language's translation; `tr()` covers English that
  reaches a view as a `String`. Plain `.strings` rather than a String Catalog: nothing is
  checked in, so the catalog's editing features buy nothing. The Apple-TV-only wording is
  machine translated in `tvos/strings` (`source.json` plus one file per language, merged after
  the Android matches); text with names or numbers in it is a `%@` key filled by
  `tr(_:_:)`, numbered (`%1$@`) where a language reorders it. Counts take each language's
  plural forms (#1638): `trCount("%ld sources", n)` reads `Localizable.stringsdict`, which
  make_strings.py writes from the Android TV's `<plurals>` (its translations where it has them,
  `tvos/strings`' forms elsewhere) and stops the build on a count the TV has no plural for: the
  Sources button ("12 sources", "All 12 sources ruled out", the Android TV's), the sleep timer's
  minutes, a folder row's folders and the wait after too many wrong PINs (in words, as the
  Android TV's `pinWaitInWords`). The kit's own messages that reach the screen (its errors,
  through `FetchError`, the sources list's reasons and notes) are translated in `tvos/strings`
  too (#1638). Not yet: a human check of the machine translations, and an in-app language
  choice (the Apple TV sets one language for every app).
- "Because you watched" Home rows (done: shared `TmdbBecauseYouWatched`, ported from the
  Android TV's `BecauseYouWatchedRepository`: the last two titles finished, TMDB's
  recommendations each with a reason (same collection, director or creator, writer, or lead
  actor), released collection titles first; gated on the profile's TMDB key and the synced
  `tmdb_settings` TMDB and More like this switches; `FetchKit.becauseYouWatched`).
- Discover tab (done: shared `TmdbDiscover` and `DiscoverRules`, from the Android TV's
  `DiscoverTmdb.kt` and `DiscoverBrowse.kt`; `FetchKit.discover`, `DiscoverView.swift`). Movies and
  series browse TMDB's discover endpoint with the profile's TMDB on (Genre, Year, Rating, Sort);
  other types, or no TMDB, merge the type's addon catalogs a title from each at a time (Genre).
  Hide watched starts on; a Trending row from the first popular or trending addon catalog sits
  over the grid while nothing narrows it. Not interested titles are left out of both, and
  holding Select on a poster offers Not interested (`visibleSuggestions`, as the Android TV's
  `filterSuggestions`). The type last browsed and each type's filters are kept per profile on the
  device (shared `DiscoverMemory`, the Android TV's `DiscoverSelectionDataStore`; `discover.json`
  in the profile's folder). The anime and channel types browse their addon catalogs only, as on
  the Android TV, whose Discover has no TMDB browsing for them either (#1638 leaves it so).
- Recommendations after a movie (done: shared `PostPlayRules`, from the Android TV's
  `PostPlayRecommendationState`, `PostPlayRecommendationTiming` and
  `PostPlayRecommendationController`, timed in `PlaybackExtras` with the synced
  `post_play_recommendations_enabled` and `post_play_movie_threshold_percent`;
  `FetchKit.postPlay`; `RecommendationCard` and `PostPlayView` in `PlayerExtras.swift`). A movie,
  or a show's last aired episode, looks up to four titles ahead of the end (from the
  profile's More like this source, as the title page picks it, `MoreLikeThisChoice`: Trakt's or
  Simkl's related titles, or TMDB's recommendations as "Because you watched" gets them; watched, Not
  interested and blocked titles left out, a title with a backdrop first) and shows a card at the
  credits, after a post-credits scene, or at the movie threshold. Play and Details open the
  title's page in the tab beneath (Play starts it there, `Route.play`). MDBList's ratings show
  under the facts (`PostPlayView.ratingsOf`, the profile's providers in its order). With trailers
  on (the synced trailer settings), the suggestion's trailer plays behind the card after five
  seconds (`FetchKit.postPlayTrailerIds` and `postPlayTrailerDelayMs`, `PostPlayView.trailerOf`),
  once: Next suggestion stops it and plays no more, as the Android TV's
  `PostPlayRecommendationController` does. A Simple profile has none (`forSimpleProfile`).
- Sources and episodes in the player (done: the Android TV's `StreamSourcesSidePanel` and
  `EpisodesSidePanel`; `PlayerExtrasModel.loadSources`, `chooseSource` and `chooseEpisode`). Up in
  mpv opens a panel, Apple's player has transport-bar menus: another source of the video plays
  from the same point, another episode starts as Up Next would. Each addon's status (the
  Android TV's `SourceChipStatus` as shared `SourceStatusRules`, `FetchKit.sourceStatuses`): the
  addons still loading, failed, timed out, with torrents only or no results are named under the
  sources ("Torrentio · timed out"), in mpv's panel and in Apple's Sources menu. The chips filter
  the list to one addon (`PlayerExtrasModel.sourceFilter`), and Refresh asks every addon again
  (`refreshSources`); in Apple's player, a filter menu and Refresh head the Sources menu.
- Title page and Home actions (done, #1544): a show's Play with nothing to continue starts the
  Android TV's `nextToWatch` pick (shared `NextToWatch`, `FetchKit.nextToWatch`; "Play S1 E1",
  no unaired episode); Start from beginning on Play, episode rows and Continue Watching
  (`Route.playFromStart`, a 0 resume point for that playback); Continue Watching cards play
  directly (`Route.playVideo`), with Go to details and a six-second Undo after Remove; the poster
  menu (`posterActions` in `tvos/Fetch/PosterActions.swift`: Details, Manage lists, Mark watched,
  Rate, Not interested) on Home, View all, Discover and More like this; rating on Trakt and Simkl
  (shared `TraktClient.rating`/`setRating`, `SimklClient.rating`/`setRating`; `FetchKit.titleRating`,
  `rateTitle`); studio and network pages (`FetchKit.titleCompanies`, `companyPage`,
  `CompanyView.swift`); Read more; part-watched bars on episode rows; Play/Pause on a Home poster.
  Home's built-in Watchlist and New episodes rows and Top 10 charts (shared `NewEpisodes` and
  `HomeChartMemory`, the Android TV's `HomePersonalRows`; `FetchKit.homeWatchlist`, `newEpisodes`,
  `setChartRow`; kept per profile on the device, as the Android TV's local-only keys). The episode
  menu's Mark as watched on… (`FetchKit.setWatchedOn`, shared `watchedAtFor`), Open episode comments
  (`TraktClient.episodeComments`) and the Ratings section (shared `EpisodeRatingsClient`, the
  desktop's; its addresses from the build as `FetchImdbRatingsBaseUrl`/`FetchSeriesGraphBaseUrl`).
  Not applicable: Play manually (the Apple TV's sources list is always manual; it never auto-plays a
  source outside a Simple profile). Settings › Home rows lists every row
  (catalogs, folders, built-in rows) to turn off, move or pin, as the Android TV's Customise Home.
- Play queue (done: the Android TV's `EpisodeQueueStore` rules as shared `EpisodeQueue`, synced
  as `episode_queue.items`; `FetchKit.queue` and its edits; the Queue column in mpv's Up panel
  and a Queue menu in Apple's player; Add to queue on Continue Watching; `Route.playVideo`).
  The "Up next in queue" card (the Android TV's `UpNextQueueCard`) shows the queue's next entry
  over mpv's scrubber while the controls show and no other card is up; Up opens the queue on it.
  Apple's player keeps its Queue menu: it has no controls-shown moment to hang a card on (its
  contextual actions stay on screen the whole time). The desktop uses the shared copy too
  (its own `PlaybackQueue` is gone, #1638).
- Home hero and Spotlight (done: the Android TV's `HomeSpotlight.kt` as shared `SpotlightRules`,
  and its hero over `hero_section_enabled`; `FetchKit.spotlight` and `showsHomeHero`;
  `HomeHero.swift`). `MetaSummary` now carries a catalog's backdrop, logo, plot, genres, runtime
  and rating. The hero's trailer (the Android TV's focused-card trailer in `HERO_MEDIA`, from the
  synced `focused_poster_backdrop_trailer_*` layout settings as shared `SyncedHeroTrailer`;
  `FetchKit.heroTrailer` and `heroTrailerIds`; `HeroTrailerPlayer`): off unless turned on,
  muted unless turned up, after focus rests on a card for 1.2 s, only while Home is on screen.
  The hero's age rating (`MetaDetail.ageRating`) and MDBList ratings (with the synced
  `mdblist_show_on_hero`, `FetchKit.mdbListRatingsOnHero`) come from the title's page once focus
  rests. The synced `modern_hero_full_screen_backdrop` (`SpotlightRules.fullScreenBackdrop`,
  `FetchKit.heroFullScreenBackdrop`) keeps the backdrop to the hero's band, top right, when off.
  The trailer in the card (#1638, the Android TV's `EXPANDED_CARD`, shared
  `HeroTrailer.inCard`, `HeroTrailerSummary.inCard`): with Landscape posters, the focused catalog
  card plays it over its picture at the same size, as the Android TV's landscape card does, and
  the hero keeps its backdrop. With posters it plays nowhere: the Apple TV's posters don't grow
  into a backdrop (the Android TV's `focused_poster_backdrop_expand_enabled`).
- Simple profiles (done, #1632: the Android TV's `UserProfile.isSimple`). Kept on this Apple TV
  (`DeviceProfile.isSimple`, through website syncs until the slot's website profile changes),
  turned on or off by holding Select on a profile in the picker (its PIN first), never for a
  kids profile. Home is Continue Watching and the Watchlist (`FetchKit.simpleWatchlist`: Trakt's,
  else MDBList's, else the website's) on cards 1.4 times the size, with no hero, Spotlight,
  filter, catalogs or collections, and "Nothing here yet" when both are empty. Play shows
  "Getting it ready…" and starts the last link or Best match's pick (after every addon answered
  or the auto-play timeout), with no sources list; leaving the player goes Home (the Home tab,
  with nothing open over it: `AddonStore.goHome`, `CloseRoutes`), as the Android TV does. The
  player follows the shared `PlayerExtrasSettings.forSimpleProfile` (next episode always on, the
  next source on failure, no "Are you still watching?", no post-play); Settings › Playback still
  edits the profile's own settings. The title page names Play's pick in plain words ("Best
  picture · Cinema sound · Starts now": the shared `SpecLine.inPlainWords`, through
  `FetchKit.plainSpecLine`), and text is two Dynamic Type sizes up (`SimpleProfileText`), for
  the Android TV's 1.2 font scale. The Watchlist row is read again on the way back to Home, so
  an edit made on a title's page shows (#1653).
- Ready tonight (done: the Android TV's `ReadyTonight.kt` and `BestMatchCacheDataStore` rules as
  shared `ReadyRules`; `HomeReadyChecker` as `FetchKit.checkReady`; the Best match kept per
  video in the profile's `best-match.json`, written whenever a video's sources are all in). The
  ready dot on Continue Watching and the Ready tonight row of watchlist movies. The Best match
  preview (the Android TV's `BestMatchPreviewLookup`): the title page names what Play starts
  ("4K · DV · Atmos · Cached") from a pick saved in the last day, else after 8 seconds on the
  page or 3 with Play focused (`FetchKit.previewBestMatch`). `best_match_preview_enabled` and
  `ready_check_enabled` are read from the synced `player_settings` (no Apple TV switch for them
  yet; the website's). The Sources button names how many sources the finished search found
  (`BestMatchPreviewSummary.sourceCount`, the Android TV's `sourcesLabel`), without plurals:
  "Sources (12)", "Sources ruled out: 12". The preview's "decided by" note (#1638, the Android
  TV's `BestMatchPreviewer.decider`): with "Reuse last link" and a link saved for the video, or
  with "Reuse binge group" and "Prefer the same group" and a release group remembered for the
  show, no addon is asked and the line says "Plays your last link" or "Same release as last
  episode" in place of the specs (`BestMatchPreviewSummary.decidedBy`). The row has the Android TV's explainer under its
  title (`PosterRow.subtitle`).
- Stats (done: the website's `watch/stats`, `watch/stats/detailed` and `watch/stats/year/:year`
  in the shared `FetchWebsiteApi`; badges and month comparison in shared `WebsiteStatsRules`, from
  the Android TV's `StatsPresentation.kt`; `FetchKit.stats`/`yearInReview`; `StatsView.swift`,
  opened from Library). For a profile that isn't on the website (#1637), worked out on the
  device as the Android TV's `LocalStatsSource` does: the shared `LocalWatchStats` (its rules,
  ported to kotlinx-datetime), from the profile's Trakt (`TraktClient.watchedHistory`, with
  genres, runtime and rating), Simkl or MDBList watched list, or with none of them what this
  Apple TV keeps (`LocalWatchHistories.fromProgress`: every video watched to the end, dated where
  `progress.json` still says when; the rest count in the totals only, and the screen says so).
  Titles without genres are looked up on TMDB when there is a key. Library's Stats link shows
  whether paired or not (it was hidden while unpaired, so local stats couldn't be reached).
- Search (done, parity track E): the Android TV's `SearchResultMerger` as shared
  `domain/search/SearchResultMerger` (top result, a row per type, the type filters and "In my
  library" through `libraryIdSet`), its recent-search and suggestion rules as shared
  `SearchHistory`/`SearchSuggestions`, its `TmdbPeopleSearch` as shared `TmdbPeople.search`.
  `FetchKit.searchResults`/`arrangeSearch`/`searchPeople`/`searchSuggestions` and
  `recentSearches`/`rememberSearch`/`forgetSearch`/`clearRecentSearches` (kept per profile in
  `search_history.json`); `SearchView.swift` keeps tvOS's `.searchable` field (dictation) and puts
  the suggestions in `.searchSuggestions`. The Android TV's own copy of the merger is unchanged
  (no Android SDK in the container this was written in); it can switch to the shared one. Media
  server search results aren't merged in yet (the Apple TV's servers have no search call).
- Library tabs (done, parity track E): Watchlist / In progress / History / Lists as the Android
  TV's `LibraryTab` (`LibraryListSummary.watchlist`, `LibrarySources.IN_PROGRESS` from
  `inProgressItems`), per-title menu (details, mark watched or unwatched through
  `FetchKit.setLibraryWatched` → `setWatched`, remove through `FetchKit.removeFromLibraryList`)
  and Select for several. The lists are read again on appear and whenever pairing, the profile or
  a tracker connection changes. Select also has the Android TV's Move to list and Add to
  list (`FetchKit.addToLibraryList`, then `removeFromLibraryList` for Move; Simkl takes only Plan
  to watch, and Move skips Simkl's lists, whose removal asks one title at a time). History is
  grouped by month while it is in date order; Upcoming opens the Calendar tab.
- Cast pages (done, parity track E): the Android TV's `PersonFilmography` as shared
  `data/tmdb/PersonFilmography` (Known for, rows ordered released → announced → undated, roles
  merged, appearances left out, age), crew-first by department or `FetchKit.personPage(credits:
  "crew")` (`PersonView(credits:)`; the title page's crew row can pass it).
- Servers (done, parity track E): the Android TV's Servers page as a **Servers** tab
  (`ServersView.swift`), shown while one of the profile's media servers is enabled (Home takes its
  place when the last one is turned off). `FetchKit.mediaServerShelves` gives a shelf per picked
  library (its first page through `DeviceMediaServers.browse`, View all as Home's row opens it) or
  what failed, sorted into the Android TV's actions by `ServerShelves.kt` (`serverShelfFailure`
  reads the device clients' HTTP status as `ServerFailure`; Retry, Sign in again or Open server
  settings). No library picked: "No libraries selected" with Choose libraries.
  Search searches each picked library too (`MediaServerClient.search`: Jellyfin/Emby
  `searchTerm`, Plex's section `title` filter), each a server row the shared merger folds into the
  addons' results on IMDb ids, as the Android TV's server search does.
- YouTube (done, parity track E): the Android TV's `YouTubeApiClient` moved from jvmMain to
  commonMain on `HttpTransport` (the Android TV and desktop pass `OkHttpTransport`; only captions
  and community calls stay JVM). The kit's `YouTube.kt`: the device-code sign-in per profile in the
  Keychain (`youtube.auth.<slot>`), settings and resume points in the profile's `youtube.json`,
  feeds, browse, search suggestions, YouTube Kids (kids rules' `youTubeKids`), SponsorBlock (shared
  `SponsorBlockApi`), watch-history reports, playback through `YouTubeTrailers.resolve`.
  `YouTubeView.swift` (tab, pages, player, Kids, Home's subscriptions row) and
  `YouTubeSettingsView.swift`.
  Then (done): captions, like/dislike, description and comments.
  - `YouTubeCaptions.kt` moved from jvmMain to commonMain:
    - `withFormat` is plain string work instead of OkHttp's URL builder.
    - The language name comes from `expect youTubeLanguageName` (Java's `Locale` on the JVM,
      `NSLocale` on Apple).
    - New suspending `loadCues` for the Apple TV.
  - The kit asks for the signed-in TV player response once per playback (`playerInfo`) and
    uses it for history and captions. When the profile is signed out (YouTube Kids always is),
    or that answer has no captions, the new shared `YouTubeApiClient.loadSignedOutCaptions`
    asks signed out.
  - `FetchKit.youTubeExtras` returns the tracks in menu order, the default track while captions
    are on, and the rating from `loadWatchNext().actions`.
  - Also new: `youTubeCaptions` (remembers the pick, or that captions are off, in `youtube.json`),
    `youTubeRate`, `youTubeDetails` and `youTubeComments`.
  - Swift: `YouTubePlayerExtras.swift` draws captions in `contentOverlayView` and adds the
    transport bar menu items and the About this video page.
  - Then (done): Up next and autoplay, subscribe, save to playlist, DeArrow, Return YouTube Dislike.
    - Shared `DeArrowApi` and `ReturnYouTubeDislikeApi` (`YouTubeCommunityApi.kt`) hold the parsers
      and requests over `HttpTransport`; the JVM clients keep their caches and use the same parsers.
    - `youTubeExtras` also gives the subscription and what plays next, from one watch-page read.
      New: `youTubeSubscribe`, `youTubePlaylists`, `youTubeSetInPlaylist`, `youTubeCreatePlaylist`,
      `youTubeVotes`. DeArrow names a page before it shows, waiting three seconds at most.
    - Swift: `YouTubeUpNextView` and `YouTubeSaveView`; the player checks and counts a kids
      profile's screen time, which it didn't before.
  - Not yet: quality choice, the queue, the cards' long-press menu.
- Kept on the device, never synced (#1644), each in Settings › This Apple TV:
  - Ambient Mode (`AmbientMode.swift`): after the profile's idle minutes with no remote input,
    the artwork slideshow from up to three chosen catalogs (else Home's first) or the clock with
    the next title to resume. Settings and slide picking are the shared `AmbientModeCodec` and
    `AmbientSlides`; `FetchKit.ambientSettings`/`ambientSlides`. Idle is read from a gesture
    recognizer on the window; the player and trailers hold it off. Off for a Simple profile.
  - Theme (`Appearance.swift`): the built-in themes and Custom (one colour or a gradient of
    three, from the Android TV's swatches, with its contrast rules in the shared
    `CustomThemeLook`), kept per profile in `theme.json`. On tvOS it sets the tint and the page
    ground; text size, bold text, contrast and motion follow tvOS's own Accessibility settings,
    so the Android TV's AMOLED, high-contrast, reduce-motion and font choices aren't repeated.
  - App icon (`AppIconView`): tvOS alternate icons, one per Android launcher style but the
    retired Rose gold, drawn from the primary icon by `tvos/scripts/make_app_icons.py`
    (`ASSETCATALOG_COMPILER_ALTERNATE_APPICON_NAMES` in project.yml).
  - Check everything (`CheckEverythingView.swift`): sources (each manifest asked again), website
    sync, media servers, trackers (each sign-in asked of its service), storage and the clock
    (a server's Date header; the shared `DeviceChecks` rules), with Copy diagnostics to your phone
    as a QR code of plain text. Get help (`HelpSession.swift`) is the website's
    `/devices/me/help` session, in the shared `FetchWebsiteClient`, with the banner while a
    helper is connected and a sync whenever they change something.
  - Settings search (`SettingsSearchView.swift`): the app's own pages and settings, the synced
    ones as the website has them, ranked by the shared `SettingsSearchMatcher` through
    `FetchKit.searchSettings`. It also opens Settings' sections on a page of their own (the
    website sign-in, Switch profile, hidden titles, media servers, Live TV, and each tracker).
- Parent-PIN gate (the Android TV's `ParentalGate` and `ParentalControls.guardPinProfileId`):
  shared `ParentPinGate` holds the rules (a kids profile or one with an age limit, when the main
  profile has a PIN; an unlock lasts 5 minutes for the profile it was entered on, and while a
  guarded screen is open; leaving the last one, opening another profile or leaving the app locks
  it). The kit's `parentGateNeeded`/`unlockParentGate` check the main profile's PIN with the
  website, as `checkParentPin` does. `ParentalGate.swift`'s `ParentGated` covers the Settings and
  Addons tabs, which hold the gate open while on screen (`AddonStore.tabChanged`), and
  `runGuarded` covers one-off actions (Switch profile, Sign out, a tracker's Connect and
  Disconnect).
- Synced settings editable on the Apple TV (shared `SyncedSettingRows`, `SyncedSettingsView`):
  Layout's hero, full-screen backdrop, Up Next from furthest episode and trailer crop; Details'
  Shuffle, episode ratings and trailer button; MDBList ratings (on, hero, providers and their
  order, `withMdbListRatingMoved`); Anime Skip; and Tracking's watch progress source, library
  source (each clearing the Android TV's remembered source, as `TrackingSourceController` does),
  More like this source, Continue Watching window and Simkl's anime id. API keys (TMDB, MDBList,
  Anime Skip) are typed in `ProviderKeyRow`: paired, `DeviceAccount.setProviderKey` saves them
  on the website (read again after a 412, never over keys it can't read); unpaired, the kit's
  `DeviceProviderKeys` keeps them in the Keychain. Unpaired, the settings themselves go to the
  kit's `DeviceSettingsStore` (`device-settings.json` per profile), read through
  `FetchKit.syncedJson` by layout, TMDB, MDBList, trailers, hero, More like this and Anime Skip;
  Tracking isn't offered unpaired, so the watch-sync rules for an unpaired Apple TV are unchanged.
  Playback's Player interface, Subtitles and Streams pages are `SyncedSettingRows` pages too; a
  choice with a unit (a language, seconds, hours, percent) is worded by the app. The player,
  subtitle, ranking and badge readers use `syncedJson`, so these work unpaired as well.
  Shows removed from Continue Watching stay off Next Up on every device (the synced
  `dismissed_next_up_keys`), restored in Settings › Layout › Hidden from Up Next.
  A season's button has the Android TV's season menu (`DetailView.seasonMenu`).
- Addon Configure: the kit's `addonConfigureUrl` (Stremio `behaviorHints.configurable`) and
  `replaceAddon` (the new link in the old one's place, here and on the website);
  `AddonConfigureView.swift` runs the phone setup server with a `ConfigureTarget`, whose page then
  links the addon's `/configure` and whose proposals replace rather than install.
- Home's order: shared `HomeRowOrder` (the Android TV's `rebuildCatalogOrder` and Customise Home
  moves, over the website's Home layout) arranges catalogs, folders and built-in rows together;
  `FetchKit.homeSections` gives Home its rows in that order, `moveHomeRow` and `toggleHomeRowPin`
  change it. Pins are the synced `pinned_home_catalog_keys` (shared `SyncedHomeRowPins`), the main
  profile's for a profile that uses its addons.
- Settings › Advanced (`AdvancedSettingsView.swift`): shared `AddonTimeout` (the Android TV's
  `AddonTimeoutPreferences`), kept in `addon-timeout.json` by the kit and used for stream
  requests; `clearContinueWatchingCache`. First run: `FirstRunSourcesView` in `PairingView.swift`.
- Profile editor (Settings › Manage profiles, behind the parent-PIN gate): shared `ProfileEdit`
  builds `PUT devices/me/profiles/:slot`'s body (with `expectedProfileId`, the kids preset, and
  the kids rules stamped for the website's last-writer rule) and `DeviceAccount.saveProfile`,
  `deleteProfile` (now sending `currentPin`) and `setProfilePin` send it as the open profile,
  answering a `ProfileChange`. Swift: `ProfileEditorView.swift`. Approved titles, the autoplay
  cap and YouTube Kids stay the website's to change.
- Addons can be disabled and enabled again (the Android TV's addon switch): the kit's
  `disableAddon`/`enableAddon` flip `DeviceAddon.enabled` in the profile's list, which syncs with
  the website as the order does; `disabledAddons` lists them under Addons › Disabled.
  - Not repeated, as tvOS has its own: the update channel (a sideloaded app updates by
    reinstalling).
- Not possible on tvOS for a sideloaded app: system-wide search integration (Android TV global
  search).

## Risks

- **Moshi → kotlinx.serialization differences** on loose addon JSON (phase 2). Guarded by the
  saved-response comparison test; keep it until the desktop has run on the common client for a
  release.
- **RE2 on Native** (phase 2). Built with Xcode's clang in CI (2e). If a later Xcode breaks it,
  that's a product decision, not a silent switch to a backtracking engine.
- **Player quality** decides whether the app is worth using. The phase 6 spike should be done
  before investing in the rest of the UI.
- **macOS CI cost.** Path filters on `tvos.yml`; full builds only on release.
- **Sideloading limits.** Free Apple IDs re-sign every 7 days and limit App IDs and
  entitlements. Keep the default IPA to one target with no special entitlements.
