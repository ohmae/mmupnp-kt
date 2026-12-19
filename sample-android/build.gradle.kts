plugins {
    alias(libs.plugins.mmupnpAndroidApplication)
}

android {
    namespace = "net.mm2d.mmupnp.sample.android"

    defaultConfig {
        applicationId = "net.mm2d.mmupnp.sample.android"
        versionCode = 1
        versionName = "0.0.1"
    }
}

dependencies {
    // kotlinx-coroutines-core を個別宣言せず、:mmupnp-core の api 依存のみでコンパイルできることも確認する
    implementation(projects.mmupnpCore)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.truth)
    androidTestImplementation(libs.androidxTestRunner)
    androidTestImplementation(libs.androidxTestExtJunit)
}
