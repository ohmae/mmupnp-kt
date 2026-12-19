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

import com.vanniktech.maven.publish.MavenPublishBaseExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/**
 * Vanniktech Maven Publish による Maven Central 公開設定を適用するプラグイン。
 */
class MavenPublishPlugin : Plugin<Project> {
    override fun apply(
        target: Project,
    ) {
        with(target) {
            pluginManager.apply(pluginId("vanniktechMavenPublish"))
            extensions.configure<MavenPublishBaseExtension> {
                coordinates(
                    groupId = Projects.GROUP_ID,
                    artifactId = project.name,
                    version = Projects.VERSION_NAME,
                )
                publishToMavenCentral()
                val hasSigningKey = providers.gradleProperty("signingInMemoryKey").isPresent ||
                    providers.gradleProperty("signing.keyId").isPresent ||
                    providers.gradleProperty("signing.gnupg.keyName").isPresent
                if (hasSigningKey) {
                    signAllPublications()
                }
                pom {
                    inceptionYear.set(Projects.Pom.INCEPTION_YEAR)
                    url.set(Projects.Pom.URL)
                    licenses {
                        license {
                            name.set(Projects.Pom.LICENSE_NAME)
                            url.set(Projects.Pom.LICENSE_URL)
                        }
                    }
                    developers {
                        developer {
                            id.set(Projects.Pom.DEVELOPER_ID)
                            name.set(Projects.Pom.DEVELOPER_NAME)
                        }
                    }
                    scm {
                        url.set(Projects.Pom.URL)
                        connection.set(Projects.Pom.SCM_CONNECTION)
                        developerConnection.set(Projects.Pom.SCM_DEVELOPER_CONNECTION)
                    }
                }
            }
        }
    }
}
