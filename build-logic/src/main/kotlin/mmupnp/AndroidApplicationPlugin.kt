/*
 * Copyright 2026 OHMAE Ryosuke
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package mmupnp

import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/**
 * Android アプリケーションモジュール向けの共通設定（AGP 9 組み込み Kotlin・API 31〜37.1）を適用するプラグイン。
 */
class AndroidApplicationPlugin : Plugin<Project> {
    override fun apply(
        target: Project,
    ) {
        with(target) {
            pluginManager.apply(pluginId("androidApplication"))
            extensions.configure<ApplicationExtension> {
                compileSdk {
                    version = release(Projects.Android.COMPILE_SDK) {
                        minorApiLevel = Projects.Android.COMPILE_SDK_MINOR
                    }
                }
                defaultConfig {
                    minSdk = Projects.Android.MIN_SDK
                    targetSdk = Projects.Android.COMPILE_SDK
                    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                }
                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_11
                    targetCompatibility = JavaVersion.VERSION_11
                }
            }
            extensions.configure<KotlinAndroidProjectExtension> {
                compilerOptions {
                    jvmTarget.set(JvmTarget.fromTarget(Projects.Jvm.RELEASE.toString()))
                }
            }
        }
    }
}
