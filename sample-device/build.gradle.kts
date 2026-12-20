plugins {
    alias(libs.plugins.mmupnpComposeDesktop)
}

dependencies {
    implementation(projects.mmupnpCore)
    implementation(libs.composeMaterial3)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

compose.desktop {
    application {
        mainClass = "net.mm2d.mmupnp.sample.device.MainKt"
    }
}
