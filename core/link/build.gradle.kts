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
