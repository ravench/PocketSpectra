// SPDX-License-Identifier: GPL-2.0-or-later
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.3.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21"
    id("org.jetbrains.compose") version "1.10.3"
}

// version from the Android build: one number for both
val appGradle = file("../app/build.gradle.kts").readText()
val appVersion = Regex("versionName = \"([^\"]+)\"").find(appGradle)!!.groupValues[1]
version = appVersion

/**
 * The Android app's files that only make sense on Android. Each has a Linux counterpart with the
 * same name and API in src/main/kotlin.
 */
val androidOnly = listOf(
    "app/pocketspectra/MainActivity.kt",
    "app/pocketspectra/PocketSpectraApp.kt",
    "app/pocketspectra/RadioService.kt",
    "app/pocketspectra/Diagnostics.kt",
    "app/pocketspectra/sdr/UsbConnector.kt",
    "app/pocketspectra/sdr/NsdBrowser.kt",
    "app/pocketspectra/data/OfflineMaps.kt",
    "app/pocketspectra/data/CurrentLocation.kt",
    "app/pocketspectra/ui/AdsbMap.kt",
    "app/pocketspectra/AutoRecAlarm.kt",
)

val appVersionCode = Regex("versionCode = (\\d+)").find(appGradle)!!.groupValues[1]

// version and the stick list for the running app (resources on the class path)
val genResources = layout.buildDirectory.dir("generated/resources")
val writeVersion by tasks.registering {
    val out = genResources
    inputs.property("v", "$appVersion $appVersionCode")
    outputs.dir(out)
    doLast { out.get().file("pocketspectra-version.txt").asFile.apply { parentFile.mkdirs(); writeText("$appVersion $appVersionCode\n") } }
}
tasks.named("processResources") { dependsOn(writeVersion) }

val appSrc = file("../app/src/main/java").absolutePath + "/"

sourceSets {
    main {
        // the Android app's code (without the Android-only files) and the store flavour's
        // stand-ins (no in-app updater on Linux)
        java.srcDir("../app/src/main/java")
        kotlin.srcDir("../app/src/main/java")
        kotlin.srcDir("../app/src/store/java")
        kotlin.srcDir("src/shim/kotlin")
        val skip: (FileTreeElement) -> Boolean = { it.file.absolutePath.removePrefix(appSrc) in androidOnly }
        java.exclude(skip)
        kotlin.exclude(skip)
        resources.srcDir("../app/src/main/assets")
        resources.srcDir(genResources)
        resources.srcDir("../app/src/main/res/xml")
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.json:json:20240303")
    testImplementation(kotlin("test"))
}

compose.desktop {
    application {
        mainClass = "app.pocketspectra.desktop.MainKt"
        // the .deb (scripts/build-linux.sh) installs the engine and the decoders there
        jvmArgs += listOf(
            "-Djava.library.path=/usr/lib/pocketspectra",
            // log lines with umlauts also in a terminal without a UTF-8 locale
            "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
        )
        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            // runtime trimmed by jlink: suggestRuntimeModules plus TLS with EC keys (map tiles,
            // photos) and the locale data for the date formats
            modules("java.instrument", "jdk.unsupported", "jdk.crypto.ec", "jdk.localedata")
            packageName = "pocketspectra"
            packageVersion = appVersion
            description = "Software-defined radio receiver for RTL-SDR sticks"
            vendor = "Pocket Spectra"
            licenseFile.set(project.file("../LICENSE"))
            linux {
                debMaintainer = "pocketspectra@users.noreply.github.com"
                menuGroup = "HamRadio"
                appCategory = "hamradio"
            }
        }
    }
}

// development run with the native library and decoders from the local builds (build/linux-*)
tasks.register<JavaExec>("runLocal") {
    dependsOn("jar")
    mainClass.set("app.pocketspectra.desktop.MainKt")
    classpath = sourceSets.main.get().runtimeClasspath
    val native = rootDir.resolve("../build/linux-native/engine").absolutePath
    val tools = rootDir.resolve("../build/linux-tools").absolutePath
    jvmArgs("-Djava.library.path=$native", "-Dpocketspectra.libdir=$tools")
}

// class path of the development run, for starting it without Gradle (tests under Xvfb)
tasks.register("writeClasspath") {
    dependsOn("jar")
    doLast { file("build/classpath.txt").writeText(sourceSets.main.get().runtimeClasspath.asPath) }
}
