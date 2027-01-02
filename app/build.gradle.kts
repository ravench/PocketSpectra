// SPDX-License-Identifier: GPL-2.0-or-later
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.github.takahirom.roborazzi")  // screenshots of the UI on the PC (tests only)
}

// Release signing key (not in git): keystore.properties next to settings.gradle.kts
val signing = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
// -PallowDebugSigning signs a release build with the debug key. For trying a release build on
// your own device only: such a build cannot be updated by one signed with the release key.
val allowDebugSigning = providers.gradleProperty("allowDebugSigning").map { it != "false" }.getOrElse(false)

gradle.taskGraph.whenReady {
    if (allTasks.any { it.project == project && Regex("(assemble|bundle)\\w*Release").matches(it.name) }) {
        when {
            signing.isNotEmpty() -> {}
            allowDebugSigning -> logger.lifecycle("Release signing: no keystore.properties, signed with the DEBUG key (-PallowDebugSigning). Do not publish this build.")
            else -> logger.lifecycle("Release signing: no keystore.properties, the release build is UNSIGNED (-PallowDebugSigning signs it with the debug key for local testing).")
        }
    }
}

android {
    namespace = "app.pocketspectra"
    compileSdk = 36
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "app.pocketspectra"
        minSdk = 28
        targetSdk = 36
        // Both are literals on purpose: F-Droid finds new versions by reading this file at each
        // tag with regular expressions, it does not run Gradle. From the release after 1.8.2:
        // versionCode = major * 10000 + minor * 100 + patch (1.8.3 -> 10803). VersionCodeTest
        // fails when the two disagree. A store changelog (changelogs/<versionCode>.txt) is named
        // after the versionCode.
        versionCode = 13303
        versionName = "1.33.3"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                // ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES: 16 KB aligned LOAD segments (Android 15+, Google Play)
                arguments += listOf("-DANDROID_STL=c++_shared", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            }
        }
    }

    // Two distributions, separated at compile time:
    //   store  - F-Droid, stores and GitHub releases (default). Contains no updater code at all.
    //   direct - the test build of scripts/publish-apk.sh that updates itself from the "apk" branch
    //            on GitHub: src/direct adds the updater, REQUEST_INSTALL_PACKAGES and its file path.
    // assembleRelease builds both: app/build/outputs/apk/store/release/app-store-release.apk and
    // .../direct/release/app-direct-release.apk; assembleStoreRelease the store APK alone.
    flavorDimensions += "distribution"
    productFlavors {
        create("store") { dimension = "distribution"; isDefault = true }
        create("direct") { dimension = "distribution" }
    }

    signingConfigs {
        create("release") {
            if (signing.isNotEmpty()) {
                storeFile = rootProject.file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    // Which key signs the release build:
    //   keystore.properties present  -> the release key
    //   -PallowDebugSigning          -> the debug key (local testing)
    //   otherwise                    -> none, the build is unsigned
    // F-Droid signs the app itself or copies the developer's signature onto its own build, and
    // needs an unsigned build for both. Before building, fdroidserver deletes the signingConfigs
    // block above and every line of the form "signingConfig = <one word>" from this file
    // (remove_signing_keys in fdroidserver/common.py). That leaves "release" unknown here, hence
    // findByName, and a release build type without signing config, which is also unsigned.
    // Keep the assignment in the release block a single word, or the stripper misses it.
    val releaseSigning = when {
        signing.isNotEmpty() -> signingConfigs.findByName("release")
        allowDebugSigning -> signingConfigs.findByName("debug")
        else -> null
    }

    buildTypes {
        debug {
            // native DSP needs optimisation even in debug builds, otherwise WFM stutters
            externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = releaseSigning
            // No META-INF/version-control-info.textproto (commit hash of the build machine's
            // checkout): it told nothing a tag does not, and made builds differ between machines.
            vcsInfo { include = false }
        }
    }

    // No "Dependency metadata" block in the APK signing block or the bundle: it is a list of the
    // Maven dependencies encrypted with a Google key, which nobody else can read. F-Droid's APK scan counts it as a
    // problem (fdroidserver/scanner.py, signing block 0x504b4453).
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // licence texts (repository root LICENSES/, named by SPDX id) are packaged as assets:
    // the licences screen reads them, see assets/licenses.json
    sourceSets["main"].assets.srcDir(rootProject.file("LICENSES"))

    packaging {
        // rtl_433 is shipped as librtl_433.so and executed from nativeLibraryDir,
        // so native libs must be extracted on install
        jniLibs { useLegacyPackaging = true }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    testOptions { unitTests { isIncludeAndroidResources = true } }
}

// The commands of CI and the docs ("lintDebug", "testDebugUnitTest") cover both distributions.
// The direct variant runs only its own tests (updater); everything else runs once, in store.
tasks.register("lintDebug") { dependsOn("lintStoreDebug", "lintDirectDebug") }
tasks.register("testDebugUnitTest") { dependsOn("testStoreDebugUnitTest", "testDirectDebugUnitTest") }
// Gradle gives a test JVM 512 MB (org.gradle.jvmargs is the daemon's): the screen tests render
// many Compose screens in one JVM and ran out of memory on a loaded machine.
tasks.withType<Test>().configureEach { maxHeapSize = "2g" }
tasks.withType<Test>().matching { it.name.startsWith("testDirect") }.configureEach {
    filter { includeTestsMatching("app.pocketspectra.update.*") }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.osmdroid:osmdroid-android:6.1.20")   // OpenStreetMap map (Apache-2.0)
    implementation("org.osmdroid:osmdroid-mapsforge:6.1.20") // offline vector maps (Apache-2.0)
    implementation("io.coil-kt:coil-compose:2.7.0")          // aircraft photos (Apache-2.0)
    testImplementation("junit:junit:4.13.2")
    // UI screenshots on the PC (Robolectric + Roborazzi), not part of the app
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.29.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.29.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.ui:ui-tooling-preview")
}
