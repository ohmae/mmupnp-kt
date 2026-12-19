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

package net.mm2d.mmupnp.cp

import net.mm2d.mmupnp.internal.ssdp.SsdpMessage

/**
 * SSDP `M-SEARCH` の検索対象（`ST` ヘッダ値）。
 */
public sealed interface SearchTarget {
    /** SSDP `ST` ヘッダに送信する文字列値。 */
    public val value: String

    /** すべてのデバイスおよびサービスを検索する（`ssdp:all`）。 */
    public data object All : SearchTarget {
        override val value: String = SsdpMessage.SSDP_ALL
    }

    /** ルートデバイスのみを検索する（`upnp:rootdevice`）。 */
    public data object RootDevice : SearchTarget {
        override val value: String = SsdpMessage.ROOT_DEVICE
    }

    /** 指定した UDN のデバイスを検索する。 */
    public data class Udn(
        public val udn: String,
    ) : SearchTarget {
        override val value: String = udn
    }

    /** 指定したデバイス種別を検索する。 */
    public data class DeviceType(
        public val deviceType: String,
    ) : SearchTarget {
        override val value: String = deviceType
    }

    /** 指定したサービス種別を検索する。 */
    public data class ServiceType(
        public val serviceType: String,
    ) : SearchTarget {
        override val value: String = serviceType
    }

    /** 任意の `ST` 文字列を直接指定する。 */
    public data class Custom(
        override val value: String,
    ) : SearchTarget
}
