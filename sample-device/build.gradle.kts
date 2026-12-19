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

tasks.register<JavaExec>("runHeadless") {
    group = "application"
    description = "Run headless DeviceHost responder for LAN verification"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("net.mm2d.mmupnp.sample.device.HeadlessDeviceMainKt")
}
