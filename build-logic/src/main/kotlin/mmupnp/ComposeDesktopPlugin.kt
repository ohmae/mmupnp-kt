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

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/**
 * Compose Desktop アプリケーション向けの共通設定を適用するプラグイン。
 */
class ComposeDesktopPlugin : Plugin<Project> {
    override fun apply(
        target: Project,
    ) {
        with(target) {
            pluginManager.apply("mmupnp.kotlin.jvm")
            pluginManager.apply(pluginId("kotlinCompose"))
            pluginManager.apply(pluginId("composeMultiplatform"))
            dependencies {
                add("implementation", library("composeUi"))
                add("implementation", library("composeFoundation"))
                add("implementation", library("kotlinxCoroutinesSwing"))
            }
        }
    }
}
