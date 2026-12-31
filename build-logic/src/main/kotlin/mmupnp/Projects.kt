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

/**
 * プロジェクト全体で共有するビルドおよび公開メタデータ定数。
 */
object Projects {
    const val GROUP_ID: String = "net.mm2d.mmupnp"
    const val VERSION_NAME: String = "0.0.2"

    object Jvm {
        const val TOOLCHAIN: Int = 25
        const val RELEASE: Int = 11
    }

    object Android {
        const val COMPILE_SDK: Int = 37
        const val COMPILE_SDK_MINOR: Int = 1
        const val MIN_SDK: Int = 31
    }

    object Pom {
        private const val REPOSITORY: String = "github.com/ohmae/mmupnp-kt"
        const val INCEPTION_YEAR: String = "2026"
        const val URL: String = "https://$REPOSITORY"
        const val SCM_CONNECTION: String = "scm:git:$URL.git"
        const val SCM_DEVELOPER_CONNECTION: String = "scm:git:ssh://git@$REPOSITORY.git"
        const val LICENSE_NAME: String = "The Apache License, Version 2.0"
        const val LICENSE_URL: String = "https://www.apache.org/licenses/LICENSE-2.0.txt"
        const val DEVELOPER_ID: String = "ohmae"
        const val DEVELOPER_NAME: String = "OHMAE Ryosuke"
    }
}
