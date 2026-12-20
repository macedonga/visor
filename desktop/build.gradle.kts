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
    implementation(libs.jna)
    implementation(libs.jna.platform)
    // A phone made of nothing, for working on the app without one.
    implementation(libs.visor.kit.fake)
}

compose.desktop {
    application {
        mainClass = "com.macedonga.visor.desktop.MainKt"
    }
}
