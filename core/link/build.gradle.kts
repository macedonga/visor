plugins {
    id("visor.jvm.library")
    alias(libs.plugins.kotlin.serialization)
}

// The link between Visor on the phone and Visor on a computer. Plain JVM: the phone runs the door, the computer dials it.
kotlin {
    compilerOptions.optIn.add("com.macedonga.visor.kit.protocol.KitInternal")
}

dependencies {
    // api: the link carries the kit's own methods and types.
    api(libs.visor.kit.server)
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)

    implementation(libs.bouncycastle)
}

// The link's wire surface is kept in api/link.api. linkApiDump writes it; linkApiCheck fails a build that changed it.
for ((task, verb) in listOf("linkApiDump" to "dump", "linkApiCheck" to "check")) {
    tasks.register<JavaExec>(task) {
        classpath = sourceSets["main"].runtimeClasspath
        mainClass = "com.macedonga.visor.core.link.LinkApiKt"
        args(verb, layout.projectDirectory.file("api/link.api").asFile.path)
    }
}
tasks.named("check") { dependsOn("linkApiCheck") }
