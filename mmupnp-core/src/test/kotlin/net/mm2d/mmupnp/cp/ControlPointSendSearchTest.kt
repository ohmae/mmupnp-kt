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

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.mm2d.mmupnp.host.DefaultDeviceHost
import net.mm2d.mmupnp.host.DeviceDefinition
import net.mm2d.mmupnp.host.DeviceHostConfig
import net.mm2d.mmupnp.internal.net.HostResolver
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

@Suppress("NonAsciiCharacters")
class ControlPointSendSearchTest {
    @Test
    fun `SearchDispatchResult 試行回数プロパティとhasSucceededが整合する`() {
        val none = SearchDispatchResult(attemptedCount = 0, succeededCount = 0)
        assertThat(none.failedCount).isEqualTo(0)
        assertThat(none.hasSucceeded).isFalse()

        val allFailed = SearchDispatchResult(attemptedCount = 2, succeededCount = 0)
        assertThat(allFailed.failedCount).isEqualTo(2)
        assertThat(allFailed.hasSucceeded).isFalse()

        val partial = SearchDispatchResult(attemptedCount = 3, succeededCount = 1)
        assertThat(partial.failedCount).isEqualTo(2)
        assertThat(partial.hasSucceeded).isTrue()

        val allSucceeded = SearchDispatchResult(attemptedCount = 2, succeededCount = 2)
        assertThat(allSucceeded.failedCount).isEqualTo(0)
        assertThat(allSucceeded.hasSucceeded).isTrue()
    }

    @Test
    fun `SearchDispatchResult 不正な回数の組み合わせはIllegalArgumentExceptionとなる`() {
        assertThat(
            runCatching {
                SearchDispatchResult(attemptedCount = -1, succeededCount = 0)
            }.exceptionOrNull(),
        ).isInstanceOf(IllegalArgumentException::class.java)

        assertThat(
            runCatching {
                SearchDispatchResult(attemptedCount = 1, succeededCount = -1)
            }.exceptionOrNull(),
        ).isInstanceOf(IllegalArgumentException::class.java)

        assertThat(
            runCatching {
                SearchDispatchResult(attemptedCount = 1, succeededCount = 2)
            }.exceptionOrNull(),
        ).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `sendSearch 全送信試行が成功した場合は成功回数を返す`() =
        runBlocking {
            val loopback = findLoopbackInterface()
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19240,
                hostResolver = HostResolver.SYSTEM,
            )
            try {
                cp.start()
                val result = cp.sendSearch(target = SearchTarget.All, mx = 1.seconds)
                assertThat(result).isEqualTo(
                    SearchDispatchResult(
                        attemptedCount = 1,
                        succeededCount = 1,
                    ),
                )
                assertThat(result.failedCount).isEqualTo(0)
                assertThat(result.hasSucceeded).isTrue()
            } finally {
                cp.stop()
                cp.close()
            }
        }

    @Test
    fun `sendSearch 全送信試行でIOExceptionが発生した場合は失敗結果を返す`() =
        runBlocking {
            val loopback = findLoopbackInterface()
            val attempts = AtomicInteger(0)
            // 同一インターフェースを 2 件指定し、複数トランスポートに対する 2 回の送信試行を再現する
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback, loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19241,
                hostResolver = HostResolver.SYSTEM,
                sendSearchPacket = { _, _ ->
                    attempts.incrementAndGet()
                    throw IOException("Network is unreachable")
                },
            )
            try {
                cp.start()
                val result = cp.sendSearch(target = SearchTarget.All, mx = 1.seconds)
                assertThat(attempts.get()).isEqualTo(2)
                assertThat(result).isEqualTo(
                    SearchDispatchResult(
                        attemptedCount = 2,
                        succeededCount = 0,
                    ),
                )
                assertThat(result.failedCount).isEqualTo(2)
                assertThat(result.hasSucceeded).isFalse()
            } finally {
                cp.stop()
                cp.close()
            }
        }

    @Test
    fun `sendSearch 一部の送信試行が失敗しても残りのトランスポートで送信と発見を継続できる`() =
        runBlocking {
            val loopback = findLoopbackInterface()
            val multicastPort = 19242
            val udn = "uuid:00000000-0000-0000-0000-000000000901"
            val host = DefaultDeviceHost(
                device = DeviceDefinition(
                    udn = udn,
                    deviceType = "urn:schemas-upnp-org:device:Basic:1",
                    friendlyName = "Partial Dispatch Target",
                    manufacturer = "Test Vendor",
                    modelName = "Test Model",
                ),
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
            )
            val callIndex = AtomicInteger(0)
            // 同一インターフェースを 2 件指定し、1 件目の送信失敗と 2 件目の送信成功を再現する
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback, loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
                hostResolver = HostResolver.SYSTEM,
                sendSearchPacket = { transport, payload ->
                    if (callIndex.getAndIncrement() == 0) {
                        throw IOException("Simulated send failure on first transport")
                    }
                    transport.sendMulticast(payload)
                },
            )
            try {
                host.start()
                cp.start()
                val result = cp.sendSearch(target = SearchTarget.Udn(udn), mx = 1.seconds)
                assertThat(result).isEqualTo(
                    SearchDispatchResult(
                        attemptedCount = 2,
                        succeededCount = 1,
                    ),
                )
                assertThat(result.failedCount).isEqualTo(1)
                assertThat(result.hasSucceeded).isTrue()

                val found = withTimeout(5.seconds) {
                    cp.devices.first { list -> list.any { it.udn == udn } }
                }
                assertThat(found.map { it.friendlyName }).contains("Partial Dispatch Target")
            } finally {
                cp.stop()
                cp.close()
                host.stop()
                host.close()
            }
        }

    @Test
    fun `sendSearch 送信中にトランスポートが閉じられた場合は成功として計上しない`() =
        runBlocking {
            val loopback = findLoopbackInterface()
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19243,
                hostResolver = HostResolver.SYSTEM,
                sendSearchPacket = { transport, payload ->
                    transport.stop()
                    transport.sendMulticast(payload)
                },
            )
            try {
                cp.start()
                val result = cp.sendSearch(target = SearchTarget.All, mx = 1.seconds)
                assertThat(result).isEqualTo(
                    SearchDispatchResult(
                        attemptedCount = 1,
                        succeededCount = 0,
                    ),
                )
                assertThat(result.hasSucceeded).isFalse()
            } finally {
                cp.stop()
                cp.close()
            }
        }

    @Test
    fun `sendSearch 送信中のCancellationExceptionは握りつぶさず伝播する`() =
        runBlocking {
            val loopback = findLoopbackInterface()
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19244,
                hostResolver = HostResolver.SYSTEM,
                sendSearchPacket = { _, _ ->
                    throw CancellationException("Cancelled during M-SEARCH")
                },
            )
            try {
                cp.start()
                val error = runCatching {
                    cp.sendSearch(target = SearchTarget.All, mx = 1.seconds)
                }.exceptionOrNull()
                assertThat(error).isInstanceOf(CancellationException::class.java)
            } finally {
                cp.stop()
                cp.close()
            }
        }

    private fun findLoopbackInterface(): NetworkInterface =
        NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            ?: error("Loopback network interface not found")
}
