import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("visor.jvm.library")
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

// Visor on a computer: a linked client of the phone. The phone keeps the glasses.
kotlin {
    compilerOptions.optIn.add("com.macedonga.visor.kit.protocol.KitInternal")
}

// The same version as the phone app of the same tag; a build without a tag is "dev" and never offers an update.
val appVersion = providers.environmentVariable("VISOR_VERSION_NAME").orElse("dev")
val versionFile = tasks.register("versionFile") {
    val version = appVersion
    val out = layout.buildDirectory.dir("generated/version")
    inputs.property("version", version)
    outputs.dir(out)
    doLast {
        out.get().file("visor-version.txt").asFile.apply { parentFile.mkdirs() }.writeText(version.get())
    }
}
sourceSets.main { resources.srcDir(versionFile) }

dependencies {
    implementation(project(":core:design"))
    implementation(project(":core:link"))

    implementation(compose.desktop.currentOs)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.serialization.json)

    // The code the phone reads.
    implementation(libs.zxing.core)
    // Videos and live photos, played by the system's own decoders.
    implementation(libs.compose.media.player)
    implementation(libs.jna)
    implementation(libs.jna.platform)
    // A phone made of nothing, for working on the app without one.
    implementation(libs.visor.kit.fake)
}

compose.desktop {
    application {
        mainClass = "com.macedonga.visor.desktop.MainKt"
        // An installer that carries its own Java runtime, built on the system it is for:
        // packageExe on Windows, packageDmg on macOS, packageDeb on Linux.
        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Dmg, TargetFormat.Deb)
            packageName = "Visor"
            // Installers take numbers only: 1.2.3-beta.1 installs as 1.2.3, and a build without a tag as 1.0.0.
            packageVersion = appVersion.get().substringBefore('-').takeIf { it.firstOrNull()?.isDigit() == true } ?: "1.0.0"
            description = "Visor for your computer"
            vendor = "Visor"
            // What the app reaches for outside the runtime's core, as suggestRuntimeModules lists it.
            modules("java.instrument", "java.naming", "java.net.http", "java.sql", "jdk.unsupported")
            windows {
                iconFile = file("packaging/icon.ico")
                perUserInstall = true
                menu = true
                // Never changes: it is how a newer installer finds the older Visor to replace.
                upgradeUuid = "BC239C62-978A-4EDD-9AC4-953FD2DC2172"
            }
            macOS {
                bundleID = "com.macedonga.visor.desktop"
                iconFile = file("packaging/icon.icns")
            }
            linux {
                packageName = "visor"
                iconFile = file("packaging/icon.png")
                appCategory = "utils"
            }
        }
    }
}
