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

package net.mm2d.mmupnp.host

import com.google.common.truth.Truth.assertThat
import net.mm2d.mmupnp.host.DefaultDeviceHost.AdvertisedTarget
import org.junit.Test

class AdvertisedTargetTest {
    @Test
    fun デバイス型とサービス型は要求された対応バージョンで応答する() {
        for (kind in listOf("device", "service")) {
            val type = "urn:schemas-upnp-org:$kind:Sample"
            val target = AdvertisedTarget("$type:2", "uuid:test::$type:2")
            assertThat(target.match("$type:1")).isEqualTo(AdvertisedTarget("$type:1", "uuid:test::$type:1"))
            assertThat(target.match("$type:2")).isEqualTo(target)
            assertThat(target.match("$type:0")).isNull()
            assertThat(target.match("$type:+1")).isNull()
            assertThat(target.match("$type:3")).isNull()
            assertThat(target.match("urn:schemas-upnp-org:$kind:Other:1")).isNull()
            assertThat(target.match("ssdp:all")).isEqualTo(target)
        }
    }

    @Test
    fun UUIDとルートは完全一致と全件検索に応答する() {
        val uuid = AdvertisedTarget("uuid:test", "uuid:test")
        val root = AdvertisedTarget("upnp:rootdevice", "uuid:test::upnp:rootdevice")
        for (target in listOf(uuid, root)) {
            assertThat(target.match(target.nt)).isEqualTo(target)
            assertThat(target.match("ssdp:all")).isEqualTo(target)
        }
        assertThat(uuid.match(root.nt)).isNull()
        assertThat(root.match(uuid.nt)).isNull()
    }
}
