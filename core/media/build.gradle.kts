import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
}

// The glasses' media: what a capture is, the import, the file receiver, the Live, the broadcast, the glasses'
// configuration and the Display's mirror are common code, over each phone's own network, codecs and place to save.
kotlin {
    compilerOptions.freeCompilerArgs.add("-Xexpect-actual-classes")
    android {
        namespace = "com.macedonga.visor.core.media"
        compileSdk = libs.versions.compileSdk.get().toInt()
        minSdk = libs.versions.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    iosArm64()
    iosSimulatorArm64()

    sourceSets.commonMain.dependencies {
        api(project(":core:connection"))
        implementation(libs.kotlinx.coroutines.core)
        // The glasses' configuration files.
        implementation(libs.kotlinx.serialization.json)
    }
    sourceSets.androidMain.dependencies {
        implementation(libs.androidx.media3.transformer)
        implementation(libs.androidx.media3.effect)
        implementation(libs.androidx.media3.common)
    }
}
