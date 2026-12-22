plugins {
    id("visor.kmp.library")
}

// The glasses' settings: the catalogue, svc31 writes and the RLDrive store. Contacts and app permissions are JVM only.
kotlin {
    sourceSets.commonMain.dependencies {
        api(project(":core:connection"))
        // api: a structured setting's schema is a JSON object.
        api(libs.kotlinx.serialization.json)
    }
    sourceSets.jvmMain.dependencies {
        implementation(libs.flatbuffers.java)
    }
}
