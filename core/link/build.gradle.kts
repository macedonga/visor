plugins {
    id("visor.kmp.library")
    alias(libs.plugins.kotlin.serialization)
}

// The link between Visor on a phone and Visor on a computer. The door's sessions, pairing and files are common code;
// the JVM has the sockets, the computer's dialer and discovery, an iPhone Network.framework and its Keychain.
kotlin {
    compilerOptions.optIn.add("com.macedonga.visor.kit.protocol.KitInternal")

    sourceSets {
        commonMain.dependencies {
            // api: the link carries the kit's own methods and types.
            api(libs.visor.kit.server)
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
            implementation(project(":core:protocol"))
        }
        jvmMain.dependencies {
            implementation(libs.bouncycastle)
        }
    }
}

// The link's wire surface is kept in api/link.api. linkApiDump writes it; linkApiCheck fails a build that changed it.
val jvmMain = kotlin.jvm().compilations["main"]
for ((task, verb) in listOf("linkApiDump" to "dump", "linkApiCheck" to "check")) {
    tasks.register<JavaExec>(task) {
        classpath = files(jvmMain.output.allOutputs, jvmMain.runtimeDependencyFiles)
        mainClass = "com.macedonga.visor.core.link.LinkApiKt"
        args(verb, layout.projectDirectory.file("api/link.api").asFile.path)
    }
}
tasks.named("check") { dependsOn("linkApiCheck") }
