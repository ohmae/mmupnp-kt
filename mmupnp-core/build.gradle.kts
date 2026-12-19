plugins {
    `java-library`
    `maven-publish`
}

publishing.publications.register<MavenPublication>("mavenJava") {
    from(components["java"])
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
