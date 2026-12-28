import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
}

// The assistant: Meta's server on svc15, played with the wearer's own model. The role, the turns, the model's clients,
// live models and MCP servers are common code. The phone gives its hearing, its voice and its sockets.
kotlin {
    compilerOptions.freeCompilerArgs.add("-Xexpect-actual-classes")

    android {
        namespace = "com.macedonga.visor.core.assistant"
        compileSdk = libs.versions.compileSdk.get().toInt()
        minSdk = libs.versions.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    iosArm64()
    iosSimulatorArm64()

    sourceSets.commonMain.dependencies {
        api(project(":core:connection"))
        implementation(libs.kotlinx.coroutines.core)
    }
    sourceSets.iosMain.dependencies {
        // Reads the JSON that org.json reads on Android.
        implementation(libs.kotlinx.serialization.json)
        // The photo for a visual question comes over airship.
        implementation(project(":core:media"))
    }
    sourceSets.androidMain.dependencies {
        // The photo for a visual question comes over airship.
        implementation(project(":core:media"))
        implementation(libs.okhttp)
        // Runs the model that answers without internet.
        implementation(libs.litertlm.android)
    }
}
