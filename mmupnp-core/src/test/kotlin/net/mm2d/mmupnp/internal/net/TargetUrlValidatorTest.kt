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

package net.mm2d.mmupnp.internal.net

import com.google.common.truth.Truth.assertThat
import net.mm2d.mmupnp.UrlValidationPolicy
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

@Suppress("NonAsciiCharacters")
class TargetUrlValidatorTest {
    @Test
    fun `TargetUrlValidator ホスト名解決後のIPを検証し元のホストと非標準ポートをHostヘッダに保持する`() {
        val resolvedIp = InetAddress.getByName("192.168.10.25") as Inet4Address
        val validator = TargetUrlValidator(
            policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
            allowLoopback = false,
            hostResolver = { listOf(resolvedIp) },
        )

        val endpoint = validator.validate("http://device.local:49152/desc.xml?v=1")

        assertThat(endpoint.address).isEqualTo(resolvedIp)
        assertThat(endpoint.port).isEqualTo(49152)
        assertThat(endpoint.hostHeader).isEqualTo("device.local:49152")
        assertThat(endpoint.requestTarget).isEqualTo("/desc.xml?v=1")
    }

    @Test
    fun `TargetUrlValidator 標準ポート80ではHostヘッダにポートを付与しない`() {
        val resolvedIp = InetAddress.getByName("10.0.0.5") as Inet4Address
        val validator = TargetUrlValidator(
            policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
            allowLoopback = false,
            hostResolver = { listOf(resolvedIp) },
        )

        val endpoint = validator.validate("http://media.local/description.xml")

        assertThat(endpoint.port).isEqualTo(80)
        assertThat(endpoint.hostHeader).isEqualTo("media.local")
    }

    @Test
    fun `TargetUrlValidator グローバルIPと非HTTPスキームとuserinfoを拒否する`() {
        val globalIp = InetAddress.getByName("198.51.100.10") as Inet4Address
        val validator = TargetUrlValidator(
            policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
            allowLoopback = false,
            hostResolver = { listOf(globalIp) },
        )

        assertThrows(TargetUrlValidationException::class.java) {
            validator.validate("http://example.invalid:8080/desc.xml")
        }
        assertThrows(TargetUrlValidationException::class.java) {
            validator.validate("https://192.168.1.10/desc.xml")
        }
        assertThrows(TargetUrlValidationException::class.java) {
            validator.validate("http://user:pass@192.168.1.10/desc.xml")
        }
    }

    @Test
    fun `TargetUrlValidator allowLoopbackがfalseのときループバックを拒否しtrueのとき許可する`() {
        val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
        val strictValidator = TargetUrlValidator(
            policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
            allowLoopback = false,
            hostResolver = { listOf(loopback) },
        )
        val loopbackValidator = TargetUrlValidator(
            policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
            allowLoopback = true,
            hostResolver = { listOf(loopback) },
        )

        assertThrows(TargetUrlValidationException::class.java) {
            strictValidator.validate("http://127.0.0.1:8080/desc.xml")
        }
        val endpoint = loopbackValidator.validate("http://127.0.0.1:8080/desc.xml")
        assertThat(endpoint.address).isEqualTo(loopback)
    }

    @Test
    fun `TargetUrlValidator プライベートLAN上のインターフェースではリンクローカルのメタデータIPを拒否する`() {
        val loopbackInterface = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
        val lanInterface = NetworkInterfaceInfo(
            networkInterface = loopbackInterface,
            address = InetAddress.getByName("192.168.1.10") as Inet4Address,
            prefixLength = 24,
            isLoopback = false,
        )
        val metadataIp = InetAddress.getByName("169.254.169.254") as Inet4Address
        val validator = TargetUrlValidator(
            policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
            allowLoopback = false,
            hostResolver = { listOf(metadataIp) },
        )

        assertThrows(TargetUrlValidationException::class.java) {
            validator.validate(
                url = "http://169.254.169.254/latest/meta-data/",
                sourceInterface = lanInterface,
            )
        }
    }
}
