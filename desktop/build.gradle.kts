import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask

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

// One copy of the model: the computer draws the phone's.
val glassesModel = tasks.register<Sync>("glassesModel") {
    from(rootProject.layout.projectDirectory.file("app/src/main/assets/glasses.glb"))
    into(layout.buildDirectory.dir("generated/model"))
}
sourceSets.main { resources.srcDir(glassesModel) }

// The camera other programs list, on Windows: a small library, built where g++ (MinGW-w64) is on the path. Without
// it the app builds all the same and offers no camera.
val cameraLibrary = tasks.register<Exec>("cameraLibrary") {
    val compiler = System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it, "g++.exe") }.firstOrNull { it.isFile }?.path
    val source = layout.projectDirectory.dir("native/windows")
    val out = layout.buildDirectory.dir("generated/camera")
    inputs.dir(source)
    outputs.dir(out)
    onlyIf { compiler != null && "win" in System.getProperty("os.name").lowercase() }
    workingDir(source)
    val library = out.map { it.file("native/visorcam.dll").asFile }
    doFirst { library.get().parentFile.mkdirs() }
    commandLine(
        compiler ?: "g++", "-O2", "-std=c++17", "-fno-exceptions", "-fno-rtti", "-shared", "-static",
        "-o", library.get().path, "visorcam.cpp", "visorcam.def", "-lole32", "-loleaut32", "-ladvapi32", "-luuid",
    )
}
sourceSets.main { resources.srcDir(cameraLibrary) }

// OpenGL draws the pair off screen. Its native part is the one of the system the build runs on.
val lwjglNatives = run {
    val os = System.getProperty("os.name").lowercase()
    val arm = System.getProperty("os.arch").let { it == "aarch64" || it.startsWith("arm") }
    when {
        "win" in os -> if (arm) "natives-windows-arm64" else "natives-windows"
        "mac" in os -> if (arm) "natives-macos-arm64" else "natives-macos"
        else -> if (arm) "natives-linux-arm64" else "natives-linux"
    }
}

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
    // The pair, drawn live.
    for (library in listOf(libs.lwjgl.core, libs.lwjgl.glfw, libs.lwjgl.opengl)) {
        implementation(library)
        runtimeOnly(variantOf(library) { classifier(lwjglNatives) })
    }
    // A phone made of nothing, for working on the app without one.
    implementation(libs.visor.kit.fake)
}

compose.desktop {
    application {
        mainClass = "com.macedonga.visor.desktop.MainKt"
        // An installer that carries its own Java runtime, built on the system it is for:
        // packageExe on Windows, packageDmg on macOS, packageDeb and packageRpm on Linux. Releases carry packageMsi's:
        // SignPath signs an MSI and Visor.exe inside it, where it cannot reach into the .exe installer.
        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi, TargetFormat.Dmg, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "Visor"
            // Installers take numbers only: 1.2.3-beta.1 installs as 1.2.3, and a build without a tag as 1.0.0.
            packageVersion = appVersion.get().substringBefore('-').takeIf { it.firstOrNull()?.isDigit() == true } ?: "1.0.0"
            description = "Visor for your computer"
            vendor = "Visor"
            // What the app reaches for outside the runtime's core, as suggestRuntimeModules lists it.
            modules("java.instrument", "java.naming", "java.net.http", "java.sql", "jdk.httpserver", "jdk.unsupported")
            windows {
                iconFile = file("packaging/icon.ico")
                perUserInstall = true
                menu = true
                // Without a group the installer names the Start menu folder "Unknown" (#219).
                menuGroup = "Visor"
                shortcut = true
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

// On Windows the MSI is made from createDistributable's app, once packaging/one-version.ps1 has left Visor.exe one
// version resource: jpackage leaves OpenJDK's next to Visor's, and SignPath refuses that one's product name.
interface Injected {
    @get:Inject val exec: ExecOperations
}
if ("win" in System.getProperty("os.name").lowercase()) {
    tasks.withType<AbstractJPackageTask>().configureEach {
        when (name) {
            "createDistributable" -> {
                val injected = objects.newInstance<Injected>()
                val script = layout.projectDirectory.file("packaging/one-version.ps1").asFile
                val exe = destinationDir.map { it.file("Visor/Visor.exe").asFile }
                inputs.file(script)
                doLast {
                    injected.exec.exec {
                        commandLine("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script.path, exe.get().path)
                    }
                }
            }
            "packageMsi" -> {
                val app = tasks.named<AbstractJPackageTask>("createDistributable")
                dependsOn(app)
                appImage.set(app.flatMap { it.destinationDir.dir("Visor") })
            }
        }
    }
}
