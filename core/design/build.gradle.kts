import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.compiler)
}

// Colours, type and the light, the same on the phone and on a computer.
kotlin {
    android {
        namespace = "com.macedonga.visor.core.design"
        compileSdk = libs.versions.compileSdk.get().toInt()
        minSdk = libs.versions.minSdk.get().toInt()
        // Inter is an Android font resource.
        androidResources { enable = true }
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.ui)
            implementation(libs.compose.foundation)
            // MaterialTheme, fed Visor's colours and type in Theme.kt.
            implementation(libs.compose.material3)
        }
        // One copy of Inter: the computer reads the phone's font file from its classpath.
        named("desktopMain") { resources.srcDir("src/androidMain/res") }
    }
}
