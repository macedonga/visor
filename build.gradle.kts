// Each plugin's version, declared once for every module.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}

// The Kotlin plugin's Swift export worker, which this build never runs, asks for an OpenTelemetry with known holes.
subprojects {
    configurations.matching { it.name.startsWith("swiftExportClasspath") }.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "io.opentelemetry") useVersion(libs.versions.opentelemetry.get())
        }
    }
}
