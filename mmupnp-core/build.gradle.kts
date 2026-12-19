plugins {
    alias(libs.plugins.mmupnpKotlinLibrary)
    alias(libs.plugins.mmupnpDokka)
    alias(libs.plugins.mmupnpKover)
    alias(libs.plugins.mmupnpDependencyGuard)
    alias(libs.plugins.mmupnpMavenPublish)
}

mavenPublishing {
    pom {
        name.set("mmupnp-core - UPnP Library")
        description.set("Universal Plug and Play (UPnP) ControlPoint and DeviceHost library for Kotlin.")
    }
}

dependencies {
    implementation(libs.kotlinxCoroutinesCore)
    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinxCoroutinesTest)
}
