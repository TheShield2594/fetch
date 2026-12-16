import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

// The Apple TV app's way into :shared (plans/026-apple-tv-build.md, phase 4). It builds
// FetchShared.xcframework, which the Xcode project in tvos/ links.
//
// The framework's Swift API is this module's public API alone: small summary types and
// callback functions, not every class in :shared. Kotlin/Native exports only what is reachable
// from here. :shared stays an `implementation` dependency, never `export`, so it adds no names
// to the header.
//
// Compiling the module works on any host, as :shared's tvOS targets do. Linking the framework
// and running its tests need a Mac with Xcode.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    // For the Trakt sign-in kept in the Keychain (Trakt.kt).
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    val xcFramework = XCFramework("FetchShared")
    listOf(tvosArm64(), tvosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "FetchShared"
            // Linked into the app binary: nothing to embed or sign separately, which keeps
            // the IPA simple for Sideloadly and ATVLoadly.
            isStatic = true
            binaryOption("bundleId", "com.fetch.tv.shared")
            xcFramework.add(this)
        }
    }

    sourceSets {
        appleMain.dependencies {
            implementation(project(":shared"))
            implementation(libs.coroutines.core)
        }
        appleTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
    }
}
