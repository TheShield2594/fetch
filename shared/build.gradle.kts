import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Platform-free code shared by the Android TV app (:app) and the desktop app (:desktop): the
// Stremio addon protocol (DTOs, mappers, Retrofit API), the domain models, and stream parsing
// and ranking. Nothing here may depend on the Android SDK.
//
// A Kotlin Multiplatform module with only a JVM target for now: everything lives in jvmMain.
// Code moves to commonMain as it sheds JVM-only APIs, so the Apple TV app can use it too
// (plans/026-apple-tv-build.md). Android and desktop consume the JVM target as before.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

kotlin {
    jvm {
        // :app targets Java 11, so this module must too.
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }

    sourceSets {
        jvmMain.dependencies {
            // @Immutable / @Stable only; the full Compose runtime stays out of this module.
            api(libs.androidx.compose.runtime.annotation)
            api(libs.javax.inject)
            api(libs.coroutines.core)
            api(libs.kotlinx.serialization.json)
            api(libs.okhttp)
            api(libs.retrofit)
            api(libs.retrofit.moshi)
            api(libs.moshi)
            // Badge and auto-play patterns are matched in linear time; see RegexGuard.
            implementation(libs.re2j)
        }
        jvmTest.dependencies {
            implementation("junit:junit:4.13.2")
        }
    }
}

dependencies {
    // Moshi adapters for the addon DTOs.
    add("kspJvm", libs.moshi.codegen)
}

tasks.named<Test>("jvmTest") {
    // `-Dfetch.updateStreamFixtures=true` rewrites the stream parser's fixture table
    // (StreamTitleParserFixturesTest).
    System.getProperty("fetch.updateStreamFixtures")?.let { systemProperty("fetch.updateStreamFixtures", it) }
}
