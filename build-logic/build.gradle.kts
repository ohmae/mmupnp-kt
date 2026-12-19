plugins {
    `kotlin-dsl`
}

dependencies {
    compileOnly(libs.androidGradlePlugin)
    compileOnly(libs.kotlinGradlePlugin)
    compileOnly(libs.kotlinComposeGradlePlugin)
    compileOnly(libs.composeGradlePlugin)
    compileOnly(libs.dokkaGradlePlugin)
    compileOnly(libs.koverGradlePlugin)
    compileOnly(libs.dependencyGuardPlugin)
    compileOnly(libs.vanniktechMavenPublish)
    compileOnly(libs.kotlinxValidator)
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "mmupnp.android.application"
            implementationClass = "mmupnp.AndroidApplicationPlugin"
        }
        register("kotlinJvm") {
            id = "mmupnp.kotlin.jvm"
            implementationClass = "mmupnp.KotlinJvmPlugin"
        }
        register("kotlinLibrary") {
            id = "mmupnp.kotlin.library"
            implementationClass = "mmupnp.KotlinLibraryPlugin"
        }
        register("composeDesktop") {
            id = "mmupnp.compose.desktop"
            implementationClass = "mmupnp.ComposeDesktopPlugin"
        }
        register("dokka") {
            id = "mmupnp.dokka"
            implementationClass = "mmupnp.DokkaPlugin"
        }
        register("kover") {
            id = "mmupnp.kover"
            implementationClass = "mmupnp.KoverPlugin"
        }
        register("dependencyGuard") {
            id = "mmupnp.dependency.guard"
            implementationClass = "mmupnp.DependencyGuardPlugin"
        }
        register("binaryCompatibility") {
            id = "mmupnp.binary.compatibility"
            implementationClass = "mmupnp.BinaryCompatibilityPlugin"
        }
        register("mavenPublish") {
            id = "mmupnp.maven.publish"
            implementationClass = "mmupnp.MavenPublishPlugin"
        }
    }
}
