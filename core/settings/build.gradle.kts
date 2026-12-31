plugins {
    id("visor.kmp.library")
}

// The glasses' settings: the catalogue, svc31 writes and the RLDrive store, the contacts and app permissions in it.
kotlin {
    sourceSets.commonMain.dependencies {
        api(project(":core:connection"))
        // api: a structured setting's schema is a JSON object.
        api(libs.kotlinx.serialization.json)
    }
}
