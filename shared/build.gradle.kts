import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Platform-free code shared by the Android TV app (:app) and the desktop app (:desktop): the
// Stremio addon protocol (DTOs, mappers, Retrofit API), the domain models, and stream parsing
// and ranking. Nothing here may depend on the Android SDK.
//
// A Kotlin Multiplatform module (plans/026-apple-tv-build.md). Android and desktop consume the
// JVM target as before. commonMain holds what the Apple TV app can use too; jvmMain holds what
// still needs a JVM-only API, and code moves out of it as those are replaced.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

kotlin {
    // expect/actual classes (SyncLock, ConcurrentMap, the inject annotations) are Beta in Kotlin.
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    jvm {
        // :app targets Java 11, so this module must too.
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }

    // The Apple TV targets. Compiling them is also what stops JVM-only APIs reaching commonMain:
    // with the JVM target alone, nothing checks it. They need a Mac: RE2 (below) is built with
    // Xcode's clang, and Kotlin can't cross-compile a library with a cinterop on Linux.
    val appleTargets = listOf(tvosArm64() to "tvos", tvosSimulatorArm64() to "tvos-simulator")

    // Google's RE2 for RegexGuard on Apple TV, through a small C API (src/nativeInterop/re2),
    // built for each target before its cinterop runs and carried inside the klib.
    val re2Sources = file("src/nativeInterop/re2")
    for ((target, platform) in appleTargets) {
        val re2Dir = layout.buildDirectory.dir("re2/$platform")
        val buildRe2 = tasks.register<Exec>("buildRe2${target.name.replaceFirstChar { it.uppercase() }}") {
            description = "Builds libfetch_re2.a (Google's RE2 and fetch_re2.cc) for ${target.name}."
            onlyIf { org.gradle.internal.os.OperatingSystem.current().isMacOsX }
            inputs.dir(re2Sources)
            outputs.dir(re2Dir)
            commandLine(
                re2Sources.resolve("build-re2.sh").absolutePath,
                platform,
                re2Dir.get().asFile.absolutePath,
                layout.buildDirectory.dir("re2/download").get().asFile.absolutePath
            )
        }
        target.compilations.getByName("main").cinterops.create("re2") {
            definitionFile.set(file("src/nativeInterop/cinterop/re2.def"))
            includeDirs(re2Sources)
            extraOpts("-libraryPath", re2Dir.get().asFile.absolutePath)
            tasks.named(interopProcessingTaskName) { dependsOn(buildRe2) }
        }
    }

    sourceSets {
        commonMain.dependencies {
            // @Immutable / @Stable only; the full Compose runtime stays out of this module.
            api(libs.androidx.compose.runtime.annotation)
            api(libs.coroutines.core)
            api(libs.kotlinx.serialization.json)
            api(libs.kotlinx.datetime)
        }
        jvmMain.dependencies {
            api(libs.javax.inject)
            api(libs.okhttp)
            api(libs.retrofit)
            api(libs.retrofit.moshi)
            // The addon DTOs are read with addonJson (commonMain) through this; see AddonApi.
            api(libs.retrofit.kotlinx.serialization)
            api(libs.moshi)
            // Badge and auto-play patterns are matched in linear time; see RegexGuard.
            implementation(libs.re2j)
        }
        appleMain.dependencies {
            // AddonClient's transport on tvOS (KtorAddonTransport); the JVM uses OkHttp.
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.darwin)
        }
        // Tests of commonMain code that need no JVM API, in kotlin.test, so they also run on tvOS.
        // On the JVM, kotlin-test runs them on JUnit 4 with the rest of jvmTest.
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
        jvmTest.dependencies {
            implementation("junit:junit:4.13.2")
        }
    }
}

dependencies {
    // Moshi adapters for the addon DTOs.
    add("kspJvm", libs.moshi.codegen)
    // And for the old addon DTOs AddonDtoParityTest compares the kotlinx.serialization ones with.
    add("kspJvmTest", libs.moshi.codegen)
}

tasks.named<Test>("jvmTest") {
    // `-Dfetch.updateStreamFixtures=true` rewrites the stream parser's fixture table
    // (StreamTitleParserFixturesTest).
    System.getProperty("fetch.updateStreamFixtures")?.let { systemProperty("fetch.updateStreamFixtures", it) }
}
