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

package net.mm2d.mmupnp.internal.ssdp

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

@Suppress("NonAsciiCharacters")
class SsdpMessageTest {
    @Test
    fun `SsdpMessage M-SEARCHとNOTIFYと200応答を往復パースできる`() {
        val searchBytes = SsdpMessage.buildSearchRequest(
            st = SsdpMessage.SSDP_ALL,
            mx = 3.seconds,
            userAgent = "TestOS/1.0 UPnP/1.1 mmupnp-kt/0.0.1",
        )
        val search = SsdpMessage.parse(searchBytes) as SsdpMessage.Request
        assertThat(search.method).isEqualTo("M-SEARCH")
        assertThat(search.st).isEqualTo("ssdp:all")
        assertThat(search.mx).isEqualTo(3.seconds)

        val notifyBytes = SsdpMessage.buildNotifyAlive(
            location = "http://192.168.1.50:49152/description.xml",
            nt = SsdpMessage.ROOT_DEVICE,
            usn = "uuid:00000000-0000-0000-0000-000000000010::upnp:rootdevice",
            maxAge = 1800.seconds,
            server = "TestOS/1.0 UPnP/1.1 mmupnp-kt/0.0.1",
            bootId = 42,
            configId = 1,
        )
        val notify = SsdpMessage.parse(notifyBytes) as SsdpMessage.Request
        assertThat(notify.method).isEqualTo("NOTIFY")
        assertThat(notify.nts).isEqualTo("ssdp:alive")
        assertThat(notify.udn).isEqualTo("uuid:00000000-0000-0000-0000-000000000010")
        assertThat(notify.cacheControlMaxAge).isEqualTo(1800.seconds)
        assertThat(notify.bootId).isEqualTo(42)
        assertThat(notify.configId).isEqualTo(1)

        val responseBytes = SsdpMessage.buildSearchResponse(
            location = "http://192.168.1.50:49152/description.xml",
            st = SsdpMessage.ROOT_DEVICE,
            usn = "uuid:00000000-0000-0000-0000-000000000010::upnp:rootdevice",
            maxAge = 600.seconds,
            server = "TestOS/1.0 UPnP/1.1 mmupnp-kt/0.0.1",
            bootId = 42,
            configId = 1,
        )
        val response = SsdpMessage.parse(responseBytes) as SsdpMessage.Response
        assertThat(response.statusCode).isEqualTo(200)
        assertThat(response.location).isEqualTo("http://192.168.1.50:49152/description.xml")
        assertThat(response.cacheControlMaxAge).isEqualTo(600.seconds)
    }

    @Test
    fun `SsdpMessage 先頭空行やステータス行に複数空白を含む実機SSDP応答を寛容にパースできる`() {
        val quirkyPacket = "\r\nHTTP/1.1  200   OK\r\n" +
            "cache-control: no-cache=\"Ext\", max-age = 900\r\n" +
            "LOCATION:http://192.0.2.15:8080/desc.xml\r\n" +
            "USN: uuid:00000000-0000-0000-0000-000000000011::upnp:rootdevice\r\n" +
            "\r\n"
        val parsed = SsdpMessage.parse(quirkyPacket.toByteArray()) as SsdpMessage.Response
        assertThat(parsed.statusCode).isEqualTo(200)
        assertThat(parsed.location).isEqualTo("http://192.0.2.15:8080/desc.xml")
        assertThat(parsed.cacheControlMaxAge).isEqualTo(900.seconds)
        assertThat(parsed.udn).isEqualTo("uuid:00000000-0000-0000-0000-000000000011")
    }
}
