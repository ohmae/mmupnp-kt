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
import org.gradle.kotlin.dsl.configure
import org.jetbrains.dokka.gradle.DokkaExtension
import java.net.URI

/**
 * Dokka による API ドキュメント生成設定を適用するプラグイン。
 */
class DokkaPlugin : Plugin<Project> {
    override fun apply(
        target: Project,
    ) {
        with(target) {
            pluginManager.apply(pluginId("dokka"))
            extensions.configure<DokkaExtension> {
                dokkaSourceSets.configureEach {
                    jdkVersion.set(Projects.Jvm.RELEASE)
                    val moduleDoc = file("Module.md")
                    if (moduleDoc.exists()) {
                        includes.from(moduleDoc)
                    }
                    sourceLink {
                        localDirectory.set(file("src/main/kotlin"))
                        remoteUrl.set(URI("${Projects.Pom.URL}/tree/main/${project.name}/src/main/kotlin"))
                        remoteLineSuffix.set("#L")
                    }
                }
            }
        }
    }
}
