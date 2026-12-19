plugins {
    alias(libs.plugins.mmupnpComposeDesktop)
}

dependencies {
    implementation(projects.mmupnpCore)
    implementation(libs.composeMaterial3)
}

compose.desktop {
    application {
        mainClass = "net.mm2d.mmupnp.sample.browser.MainKt"
    }
}
