import java.util.Properties
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// Fetch for desktop: a Compose Multiplatform (JVM) app built on :shared. Linux only for now:
// besides the .deb/.rpm packaging below, the code assumes Linux (libmpv and EGL loaded by their
// Linux names, XDG paths, a Unix-domain socket for deep links, the updater's package formats).
// Windows and macOS would need those ported as well as their own packaging.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.multiplatform)
}

// The desktop app ships with the TV app under the same version, read from app/build.gradle.kts
// (see docs/releasing.md). Packages need a plain MAJOR.MINOR.PATCH, so a pre-release such as
// 1.3.0-beta.2 becomes 1.3.0 with package release 0.beta.2, which sorts before the stable 1.3.0-1.
val appVersionName: String = rootProject.file("app/build.gradle.kts").readText()
    .let { Regex("""versionName\s*=\s*"([^"]+)"""").find(it)?.groupValues?.get(1) }
    ?: error("Could not read versionName from app/build.gradle.kts")
val desktopVersion = appVersionName.substringBefore('-')
val desktopPackageRelease = appVersionName.substringAfter('-', missingDelimiterValue = "")
    .takeIf { it.isNotEmpty() }
    ?.let { "0." + it.replace('-', '.') }
    ?: "1"
version = appVersionName

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// Trakt and Simkl client IDs, as for the TV app: an environment variable (the release workflow
// passes the repository secrets) or the root local.properties. Blank leaves that sign-in hidden.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}
fun credential(name: String, default: String = ""): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: localProps.getProperty(name)?.takeIf { it.isNotBlank() } ?: default

val resourceValues = mapOf(
    "version" to appVersionName,
    "traktClientId" to credential("TRAKT_CLIENT_ID"),
    "traktClientSecret" to credential("TRAKT_CLIENT_SECRET"),
    "traktRedirectUri" to credential("TRAKT_REDIRECT_URI"),
    "simklClientId" to credential("SIMKL_CLIENT_ID"),
    "simklAppName" to credential("SIMKL_APP_NAME", "fetch"),
    "anilistClientId" to credential("ANILIST_CLIENT_ID"),
    "malClientId" to credential("MAL_CLIENT_ID"),
    "malRedirectUri" to credential("MAL_REDIRECT_URI"),
    "tmdbApiKey" to credential("TMDB_API_KEY"),
    "mdblistClientId" to credential("MDBLIST_CLIENT_ID"),
    // The TV's episode ratings services (IMDb by IMDb id, SeriesGraph by TMDB id).
    "imdbTapframeApiBaseUrl" to credential("IMDB_TAPFRAME_API_BASE_URL"),
    "imdbRatingsApiBaseUrl" to credential("IMDB_RATINGS_API_BASE_URL")
)

// Settings › About › Licenses & attribution: licenses/libraries.tsv with the packaged versions, and
// the license texts. Every library that is packaged has to have a row, so none goes uncredited.
val licenseNotices by tasks.registering {
    val table = layout.projectDirectory.file("licenses/libraries.tsv")
    val packaged = configurations.runtimeClasspath.flatMap { it.incoming.artifacts.resolvedArtifacts }.map { artifacts ->
        artifacts.mapNotNull { it.id.componentIdentifier as? ModuleComponentIdentifier }.map { "${it.group}\t${it.version}" }.distinct().sorted()
    }
    val out = layout.buildDirectory.file("generated/licenses/libraries.tsv")
    inputs.file(table)
    inputs.property("packaged", packaged)
    outputs.file(out)
    doLast {
        val rows = table.asFile.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split("\t") }
        rows.forEach { check(it.size == 5) { "licenses/libraries.tsv: expected 5 columns in $it" } }
        val versions = packaged.get().groupBy({ entry ->
            val group = entry.substringBefore("\t")
            // The longest match, so org.jetbrains.compose.ui isn't taken for another org.jetbrains library.
            rows.map { it[0] }.filter { it == group || it.endsWith(".") && "$group.".startsWith(it) }.maxByOrNull { it.length }
                ?: error("$group is packaged but has no license in desktop/licenses/libraries.tsv")
        }, { it.substringAfter("\t") })
        val lines = rows.map { row ->
            val version = if (row[0] == "-") "" else versions[row[0]]?.distinct()?.singleOrNull().orEmpty()
            check(row[0] == "-" || row[0] in versions) { "${row[0]} is in desktop/licenses/libraries.tsv but isn't packaged any more" }
            (listOf(row[1], version) + row.drop(2)).joinToString("\t")
        }
        out.get().asFile.apply { parentFile.mkdirs() }.writeText(lines.sortedBy { it.lowercase() }.joinToString("\n", postfix = "\n"))
    }
}

// Settings › About shows the version; the accounts read their client IDs from here.
tasks.processResources {
    inputs.properties(resourceValues)
    filesMatching("fetch-desktop.properties") { expand(resourceValues) }
    // Appearance › App Font: the TV app's fonts, from its res/font (not duplicated in the repo).
    from(rootProject.file("app/src/main/res/font")) {
        into("fonts")
        include("schibsted_grotesk_variable.ttf", "inter_variable.ttf", "dm_sans_variable.ttf", "opensans_variable.ttf")
    }
    // Appearance › Language: the TV app's strings and their translations, which the desktop
    // looks its English up in (com.fetch.desktop.i18n). Not duplicated in the repo either.
    from(rootProject.file("app/src/main/res")) {
        into("i18n/tv")
        include("values/strings.xml", "values-*/strings.xml")
    }
    from(licenseNotices) { into("licenses") }
    from("licenses/texts") { into("licenses") }
    from(rootProject.file("app/src/main/res/raw")) {
        into("licenses")
        include("license_apache_2_0.txt", "license_re2j.txt")
        rename("license_apache_2_0.txt", "apache-2.0.txt")
        rename("license_re2j.txt", "re2j.txt")
    }
    from(rootProject.file("LICENSE")) {
        into("licenses")
        rename { "gpl-3.0.txt" }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.svg)
    // The built-in player talks to libmpv (libmpv2 on Debian/Ubuntu) through JNA.
    implementation(libs.jna)
    // The MPRIS2 service (media keys, the desktop's "now playing"; #762): exports an object with
    // methods, properties and signals, which libdbus over JNA would need hand-marshalled.
    implementation(libs.dbus.java.core)
    implementation(libs.dbus.java.transport.native.unixsocket)
    runtimeOnly(libs.slf4j.nop)
    // The screen reader bridge (Orca), with its library in resources/: scripts/rebuild_atk_wrapper.sh.
    runtimeOnly(files("libs/java-atk-wrapper.jar"))

    testImplementation("junit:junit:4.13.2")
    // Settings' keyboard focus is checked on a real composition, with keys sent to it (#889).
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.uiTest)
}

// The saved YouTube responses live with the shared parser (shared/src/jvmTest/resources/youtube);
// the desktop client's tests replay them too.
sourceSets.test {
    resources.srcDir(rootProject.file("shared/src/jvmTest/resources"))
}

// SyncSchemaDriftTest checks the desktop's blob writes against the TV's generated schema (#1049).
tasks.test {
    inputs.files(rootProject.file("web/packages/shared/src/tv-sync-schema.ts")).withPropertyName("syncSchema")
    // Tests that start the app save settings: into the build folder, never over the developer's own.
    val config = temporaryDir.resolve("config")
    environment("XDG_CONFIG_HOME", config.absolutePath)
    doFirst { config.deleteRecursively() }
}

compose.desktop {
    application {
        mainClass = "com.fetch.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "fetch"
            packageVersion = desktopVersion
            description = "A Stremio-addon media player"
            vendor = "Fetch"
            licenseFile.set(rootProject.file("LICENSE"))
            appResourcesRootDir.set(layout.projectDirectory.dir("resources"))
            // `./gradlew :desktop:suggestRuntimeModules`, plus jdk.crypto.ec, which HTTPS needs on
            // JDK 17 and which jdeps can't see. dbus-java (MPRIS, #762) needs java.xml,
            // jdk.security.auth (the bus's EXTERNAL login by uid) and jdk.net (the socket's peer).
            // The screen reader bridge needs java.management.
            modules("java.instrument", "java.management", "jdk.unsupported", "jdk.crypto.ec", "java.xml", "jdk.security.auth", "jdk.net")

            linux {
                iconFile.set(project.file("icons/fetch.png"))
                packageName = "fetch"
                debMaintainer = "82059300+TheShield2594@users.noreply.github.com"
                menuGroup = "AudioVideo;Video;Player"
                appCategory = "video"
                appRelease = desktopPackageRelease
                shortcut = true
            }
        }
    }
}
