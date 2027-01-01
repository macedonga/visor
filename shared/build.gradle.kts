import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    // The places of the app are kept by Android's back stack, which serializes them.
    alias(libs.plugins.kotlin.serialization)
}

// What the two phone apps share: the screens, written once. On an iPhone it is also the app's one framework,
// VisorCore, with the iPhone's own Bluetooth link: one framework, so the modules share one Kotlin runtime.
kotlin {
    compilerOptions.freeCompilerArgs.add("-Xexpect-actual-classes")

    android {
        namespace = "com.macedonga.visor.shared"
        compileSdk = libs.versions.compileSdk.get().toInt()
        minSdk = libs.versions.minSdk.get().toInt()
        // The words travel as Compose resources.
        androidResources { enable = true }
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "VisorCore"
            isStatic = true
        }
    }

    sourceSets.commonMain.dependencies {
        api(project(":core:connection"))
        api(project(":core:settings"))
        api(project(":core:assistant"))
        implementation(project(":core:design"))
        implementation(project(":core:media"))
        // The door for Visor on a computer, and the Computers page over it.
        implementation(project(":core:link"))
        // The door for programs on the local network.
        implementation(libs.ktor.server.cio)
        implementation(libs.ktor.server.websockets)
        implementation(libs.compose.runtime)
        implementation(libs.compose.ui)
        implementation(libs.compose.foundation)
        implementation(libs.compose.material3)
        // api: a topic's title is one of the shared words.
        api(libs.compose.resources)
        implementation(libs.jetbrains.lifecycle.runtime.compose)
        implementation(libs.jetbrains.lifecycle.viewmodel.compose)
        // What a pair last said is kept as JSON.
        implementation(libs.kotlinx.serialization.json)
    }
    sourceSets.iosTest.dependencies { implementation(kotlin("test")) }
    sourceSets.iosMain.dependencies {
        // The assistant, in the framework with the rest.
        implementation(project(":core:assistant"))
    }
    sourceSets.androidMain.dependencies {
        // The pair is drawn by Filament; a computer that shows the same pair is told its pose.
        implementation(libs.filament.android)
        implementation(libs.gltfio.android)
        // The phone's temperature unit.
        implementation(libs.androidx.core.ktx)
        // A place is one of Android's navigation keys.
        implementation(libs.androidx.navigation3.runtime)
        // The document picker a backup is saved and opened with.
        implementation(libs.androidx.activity.compose)
    }
}

// One copy of the words: the Android app's string files, read here as they are, in every language it has. With them
// go the resources of the shared code itself, such as the demo's photos.
val words = tasks.register<Sync>("words") {
    from(rootProject.layout.projectDirectory.dir("app/src/main/res")) { include("values*/strings*.xml") }
    from(layout.projectDirectory.dir("src/commonMain/composeResources"))
    into(layout.buildDirectory.dir("generated/words"))
}

compose.resources {
    publicResClass = true
    packageOfResClass = "com.macedonga.visor.res"
    customDirectory("commonMain", layout.dir(words.map { it.destinationDir }))
}
