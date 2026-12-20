plugins {
    alias(libs.plugins.mmupnpKotlinJvm)
}

dependencies {
    implementation(projects.mmupnpCore)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

tasks.register<JavaExec>("run") {
    group = "verification"
    description = "Run headless LAN responder for external device verification"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("net.mm2d.mmupnp.verification.responder.LanResponderMainKt")
}
