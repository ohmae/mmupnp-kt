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

package net.mm2d.mmupnp.internal.gena

import com.google.common.truth.Truth.assertThat
import net.mm2d.mmupnp.cp.GenaEventManager
import net.mm2d.mmupnp.internal.net.HostResolver
import net.mm2d.mmupnp.internal.net.NetworkInterfaceInfo
import net.mm2d.mmupnp.internal.net.TargetUrlValidationException
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Suppress("NonAsciiCharacters")
class GenaCodecAndValidatorTest {
    @Test
    fun `GenaCodec TIMEOUT・CALLBACK・SEQヘッダとイベントキー折り返しを仕様通りに処理できる`() {
        assertThat(GenaCodec.formatTimeoutHeader(1800.seconds)).isEqualTo("Second-1800")
        assertThat(GenaCodec.parseTimeoutHeader("Second-300")).isEqualTo(300.seconds)
        assertThat(GenaCodec.parseTimeoutHeader("second-60")).isEqualTo(60.seconds)
        // UDA 1.1 §4.1.1: infinite は非推奨のため無視して null 扱い
        assertThat(GenaCodec.parseTimeoutHeader("Second-infinite")).isNull()
        // カンマ区切り複数指定時は先頭から有効な正の秒数を採用する
        assertThat(GenaCodec.parseTimeoutHeader("Second-infinite, Second-600, Second-300")).isEqualTo(600.seconds)
        assertThat(GenaCodec.parseTimeoutHeader("Second-0")).isNull()
        assertThat(GenaCodec.parseTimeoutHeader("invalid")).isNull()

        assertThat(
            GenaCodec.parseCallbackUrls("<http://192.0.2.10:8080/a><http://192.0.2.11/b>"),
        ).containsExactly("http://192.0.2.10:8080/a", "http://192.0.2.11/b").inOrder()
        assertThat(GenaCodec.parseCallbackUrls("http://192.0.2.10:8080/a")).isNull()
        assertThat(GenaCodec.parseCallbackUrls("<http://192.0.2.10:8080/a")).isNull()
        assertThat(GenaCodec.parseCallbackUrls("<>")).isNull()

        assertThat(GenaCodec.parseSeqHeader("0")).isEqualTo(0L)
        assertThat(GenaCodec.parseSeqHeader("00042")).isEqualTo(42L)
        assertThat(GenaCodec.parseSeqHeader("4294967295")).isEqualTo(GenaCodec.MAX_EVENT_KEY)
        assertThat(GenaCodec.parseSeqHeader("4294967296")).isNull()
        assertThat(GenaCodec.parseSeqHeader("-1")).isNull()
        assertThat(GenaCodec.parseSeqHeader("abc")).isNull()

        assertThat(GenaCodec.nextEventKey(0L)).isEqualTo(1L)
        assertThat(GenaCodec.nextEventKey(41L)).isEqualTo(42L)
        // UDA 1.1 §4.3: 4294967295 の次は 0 ではなく 1 に折り返す
        assertThat(GenaCodec.nextEventKey(GenaCodec.MAX_EVENT_KEY)).isEqualTo(1L)
        // 有効期間 1 秒でも期限切れ前に更新される待機時間になること
        assertThat(GenaEventManager.calculateRenewDelay(1.seconds)).isEqualTo(500.milliseconds)
        assertThat(GenaEventManager.calculateRenewDelay(1.seconds)).isLessThan(1.seconds)
        assertThat(GenaEventManager.calculateRenewDelay(10.seconds)).isEqualTo(5.seconds)
    }

    @Test
    fun `GenaCodec propertyset XMLの生成と実機仕様違反を含む寛容パースが動作する`() {
        val xml = GenaCodec.buildPropertySetXml(
            linkedMapOf(
                "LastMessage" to "A & B <C>",
                "PingCount" to "3",
            ),
        )
        assertThat(GenaCodec.parsePropertySetXml(xml)).containsExactly(
            "LastMessage",
            "A & B <C>",
            "PingCount",
            "3",
        ).inOrder()

        // 1 つの property 内に複数の変数を束ねる実機 XML への寛容対応
        val bundledXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <propertyset xmlns="urn:schemas-upnp-org:event-1-0">
              <property>
                <VarA>10</VarA>
                <VarB>20</VarB>
              </property>
            </propertyset>
        """.trimIndent()
        assertThat(GenaCodec.parsePropertySetXml(bundledXml)).containsExactly(
            "VarA",
            "10",
            "VarB",
            "20",
        )
    }

    @Test
    fun `GenaCallbackValidator UDA2_0_4_1_1に従い同一セグメントのみ許可しセグメント外を含む要求は拒否する`() {
        val dummyNif = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
        val lanInterface = NetworkInterfaceInfo(
            networkInterface = dummyNif,
            address = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 10, 5)) as Inet4Address,
            prefixLength = 24,
            isLoopback = false,
        )
        val resolver = HostResolver { host ->
            when (host) {
                "peer.local" -> listOf(
                    InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 10, 20)),
                )

                "other-subnet.local" -> listOf(
                    InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 20, 20)),
                )

                "mixed-rebind.local" -> listOf(
                    InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 10, 20)),
                    InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34)),
                )

                "public.example" -> listOf(
                    InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34)),
                )

                else -> listOf(InetAddress.getByName(host))
            }
        }
        val validator = GenaCallbackValidator(hostResolver = resolver)

        val accepted = validator.validateAll(
            urls = listOf("http://peer.local:49152/event/1"),
            sourceInterface = lanInterface,
        )
        assertThat(accepted).hasSize(1)
        assertThat(accepted.first().address.hostAddress).isEqualTo("192.168.10.20")
        assertThat(accepted.first().hostHeader).isEqualTo("peer.local:49152")

        // 別サブネットは拒否
        assertThrows(TargetUrlValidationException::class.java) {
            validator.validateAll(
                urls = listOf("http://other-subnet.local:8080/event"),
                sourceInterface = lanInterface,
            )
        }
        // パブリック IP は拒否
        assertThrows(TargetUrlValidationException::class.java) {
            validator.validateAll(
                urls = listOf("http://public.example/event"),
                sourceInterface = lanInterface,
            )
        }
        // 複数 URL のうち 1 つでもセグメント外なら全体を拒否
        assertThrows(TargetUrlValidationException::class.java) {
            validator.validateAll(
                urls = listOf(
                    "http://peer.local:49152/event/1",
                    "http://public.example/event/2",
                ),
                sourceInterface = lanInterface,
            )
        }
        // 名前解決結果にセグメント外アドレスが混ざる場合も拒否
        assertThrows(TargetUrlValidationException::class.java) {
            validator.validateAll(
                urls = listOf("http://mixed-rebind.local:49152/event/1"),
                sourceInterface = lanInterface,
            )
        }
        // 通常 NIC に対してループバック CALLBACK は拒否
        assertThrows(TargetUrlValidationException::class.java) {
            validator.validateAll(
                urls = listOf("http://127.0.0.1:49152/event/1"),
                sourceInterface = lanInterface,
            )
        }
        // https スキームや userinfo は拒否
        assertThrows(TargetUrlValidationException::class.java) {
            validator.validateAll(
                urls = listOf("https://192.168.10.20/event"),
                sourceInterface = lanInterface,
            )
        }
        assertThrows(TargetUrlValidationException::class.java) {
            validator.validateAll(
                urls = listOf("http://user:pass@192.168.10.20/event"),
                sourceInterface = lanInterface,
            )
        }
    }
}
