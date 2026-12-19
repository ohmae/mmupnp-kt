package mmupnp

object Projects {
    const val GROUP_ID: String = "net.mm2d.mmupnp"
    const val VERSION_NAME: String = "0.0.1"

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
        const val URL: String = "https://$REPOSITORY"
        const val SCM_CONNECTION: String = "scm:git:$URL.git"
        const val SCM_DEVELOPER_CONNECTION: String = "scm:git:ssh://git@$REPOSITORY.git"
        const val LICENSE_NAME: String = "The Apache License, Version 2.0"
        const val LICENSE_URL: String = "https://www.apache.org/licenses/LICENSE-2.0.txt"
        const val DEVELOPER_ID: String = "ryo"
        const val DEVELOPER_NAME: String = "ryosuke"
    }
}
