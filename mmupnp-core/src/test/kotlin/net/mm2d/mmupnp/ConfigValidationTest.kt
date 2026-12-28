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

package net.mm2d.mmupnp

import com.google.common.truth.Truth.assertThat
import net.mm2d.mmupnp.cp.ControlPointConfig
import net.mm2d.mmupnp.host.DefaultDeviceHost
import net.mm2d.mmupnp.host.DeviceDefinition
import net.mm2d.mmupnp.host.DeviceHost
import net.mm2d.mmupnp.host.DeviceHostConfig
import net.mm2d.mmupnp.host.ServiceDefinition
import net.mm2d.mmupnp.internal.gena.GenaCodec
import net.mm2d.mmupnp.internal.xml.DescriptionGenerator
import net.mm2d.mmupnp.internal.xml.DescriptionParser
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.charset.StandardCharsets
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Suppress("NonAsciiCharacters")
class ConfigValidationTest {
    @Test
    fun `ControlPointConfig 不正なタイムアウト・無限大・上限値・ポート・ヘッダ値を拒否する`() {
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(httpConnectTimeout = Duration.ZERO)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(httpConnectTimeout = Duration.INFINITE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(httpReadTimeout = (-1).seconds)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(httpReadTimeout = Duration.INFINITE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(httpTotalTimeout = Duration.ZERO)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(httpTotalTimeout = Duration.INFINITE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(maxRedirects = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(maxHeaderBytes = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(maxBodyBytes = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(eventCallbackPort = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(eventCallbackPort = 65536)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(maxConcurrentEventConnections = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlPointConfig(userAgent = "BadAgent\r\nX-Injected: 1")
        }
        // 境界値: maxRedirects = 0、eventCallbackPort = 0 / 65535、最小正タイムアウトは有効
        ControlPointConfig(
            httpConnectTimeout = 1.milliseconds,
            httpReadTimeout = 1.milliseconds,
            httpTotalTimeout = 1.milliseconds,
            maxRedirects = 0,
            eventCallbackPort = 0,
        )
        ControlPointConfig(eventCallbackPort = 65535)
    }

    @Test
    fun `DeviceHostConfig 不正なタイムアウト・無限大・秒未満の広告購読期間・ヘッダ値を拒否する`() {
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(port = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(port = 70000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(advertisementMaxAge = Duration.ZERO)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(advertisementMaxAge = 999.milliseconds)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(advertisementMaxAge = Duration.INFINITE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(httpReadTimeout = Duration.ZERO)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(httpReadTimeout = Duration.INFINITE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(httpTotalTimeout = (-5).seconds)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(httpTotalTimeout = Duration.INFINITE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(maxHeaderBytes = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(maxBodyBytes = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(maxConcurrentConnections = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(defaultSubscriptionTimeout = 500.milliseconds)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(defaultSubscriptionTimeout = Duration.INFINITE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(maxSubscriptionTimeout = 500.milliseconds)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(maxSubscriptionTimeout = Duration.INFINITE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(
                defaultSubscriptionTimeout = 600.seconds,
                maxSubscriptionTimeout = 300.seconds,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(maxSubscriptionsPerService = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(eventDeliveryTimeout = Duration.ZERO)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(eventDeliveryTimeout = Duration.INFINITE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHostConfig(serverHeader = "BadServer\nInjected")
        }
    }

    @Test
    fun `DefaultDeviceHost 購読期間の秒端数は整数秒へ正規化されTIMEOUTヘッダおよび最大値と一致する`() {
        val device = singleServiceDevice(serviceId = "urn:upnp-org:serviceId:Sub")
        val config = DeviceHostConfig(
            advertisementMaxAge = 1.seconds,
            defaultSubscriptionTimeout = 1500.milliseconds,
            maxSubscriptionTimeout = 2500.milliseconds,
        )
        val host = DefaultDeviceHost(
            device = device,
            config = config,
            multicastPort = 1900,
        )

        // TIMEOUT 未指定時は defaultSubscriptionTimeout（1500ms）の整数秒 = 1 秒
        val defaultResolved = host.resolveSubscriptionTimeout(null)
        assertThat(defaultResolved).isEqualTo(1.seconds)
        assertThat(GenaCodec.formatTimeoutHeader(defaultResolved)).isEqualTo("Second-1")
        assertThat(defaultResolved).isAtMost(config.maxSubscriptionTimeout)

        // 最大値（2500ms）を超える要求は整数秒の最大値 = 2 秒に丸められる
        val capped = host.resolveSubscriptionTimeout("Second-10")
        assertThat(capped).isEqualTo(2.seconds)
        assertThat(GenaCodec.formatTimeoutHeader(capped)).isEqualTo("Second-2")
        assertThat(capped).isAtMost(config.maxSubscriptionTimeout)
    }

    @Test
    fun `DefaultDeviceHost 自動再広告間隔はすべての許容値で送信するmax-ageの40パーセント以上50パーセント未満となる`() {
        val cases = listOf(
            1.seconds to (400.milliseconds to 500.milliseconds),
            1500.milliseconds to (400.milliseconds to 500.milliseconds),
            2.seconds to (800.milliseconds to 1000.milliseconds),
            1800.seconds to (720.seconds to 900.seconds),
            3_000_000_000_000_000L.seconds to (
                (3_000_000_000_000_000L * 400L).milliseconds to
                    (3_000_000_000_000_000L * 500L).milliseconds
                ),
        )
        val deterministicRandom = Random(seed = 20260401)
        for ([maxAge, expectedRange] in cases) {
            val [minInclusive, maxExclusive] = expectedRange
            val sampled = (1..20).map {
                DefaultDeviceHost.calculateAdvertisementRefreshInterval(
                    advertisementMaxAge = maxAge,
                    random = deterministicRandom,
                )
            }
            for (interval in sampled) {
                assertThat(interval).isAtLeast(minInclusive)
                assertThat(interval).isLessThan(maxExclusive)
            }
            // 複数回算出で単一固定値にならないことも確認する
            assertThat(sampled.toSet().size).isGreaterThan(1)
        }
    }

    @Test
    fun `DeviceHost 空・前後空白・XML禁止文字・不正サロゲート・同一デバイス内重複のserviceIdを拒否し正常サロゲートペアは往復保持する`() {
        val invalidServiceIds = listOf(
            "",
            "   ",
            " urn:upnp-org:serviceId:Echo",
            "urn:upnp-org:serviceId:Echo ",
            "\turn:upnp-org:serviceId:Echo\n",
            "urn:upnp-org:serviceId:Echo\u0000",
            "urn:upnp-org:serviceId:Echo\u0007",
            "urn:upnp-org:serviceId:Echo\uFFFF",
            "urn:upnp-org:serviceId:Echo\uD800",
            "urn:upnp-org:serviceId:Echo\uDC00",
            "urn:upnp-org:serviceId:Echo\uDC00\uD800",
        )
        for (badId in invalidServiceIds) {
            assertThrows("Expected rejection for serviceId='$badId'", IllegalArgumentException::class.java) {
                DeviceHost(singleServiceDevice(serviceId = badId))
            }
        }

        // 正常なサロゲートペア（絵文字・補助漢字）を含む serviceId は受理され、
        // DDD 生成 → UTF-8 変換 → 再解析後も元の値と完全一致する
        val validSurrogateServiceId = "urn:upnp-org:serviceId:Echo\uD83D\uDE00\uD840\uDC0B"
        val deviceWithSurrogate = singleServiceDevice(serviceId = validSurrogateServiceId)
        DeviceHost(deviceWithSurrogate).close()
        val resolved = DescriptionGenerator.resolveServices(deviceWithSurrogate)
        val dddUtf8Bytes = DescriptionGenerator
            .generateDeviceDescription(
                device = deviceWithSurrogate,
                resolvedServices = resolved,
                configId = 1,
            )
            .toByteArray(StandardCharsets.UTF_8)
        val reparsed = DescriptionParser.parseDeviceDescription(
            xml = String(dddUtf8Bytes, StandardCharsets.UTF_8),
            location = "http://192.0.2.10:8080/description.xml",
        )
        assertThat(reparsed.services).hasSize(1)
        assertThat(reparsed.services.first().serviceId).isEqualTo(validSurrogateServiceId)

        val duplicateInSameDevice = DeviceDefinition(
            udn = "uuid:00000000-0000-0000-0000-000000000905",
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "Same Device Dup",
            manufacturer = "Test",
            modelName = "Test",
            services = listOf(
                ServiceDefinition(
                    serviceType = "urn:schemas-upnp-org:service:A:1",
                    serviceId = "urn:upnp-org:serviceId:Dup",
                ),
                ServiceDefinition(
                    serviceType = "urn:schemas-upnp-org:service:B:1",
                    serviceId = "urn:upnp-org:serviceId:Dup",
                ),
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHost(duplicateInSameDevice)
        }
    }

    @Test
    fun `DeviceHost 不正な配信パスやルーティング不能なパスを起動前に拒否する`() {
        val invalidPaths = listOf(
            "/control/test?v=1",
            "/scpd/test.xml#fragment",
            "/foo/../bar",
            "/foo/%2e%2e/bar",
            "/foo%2fbar",
            "/foo%5cbar",
            "/foo%00bar",
            "/foo%2",
            "/foo bar",
            "//evil.example/path",
            "///scpd.xml",
            "////control",
            "///event",
        )
        for (badPath in invalidPaths) {
            assertThrows("Expected rejection for scpdPath=$badPath", IllegalArgumentException::class.java) {
                DeviceHost(
                    singleServiceDevice(
                        serviceId = "urn:upnp-org:serviceId:A",
                        scpdPath = badPath,
                    ),
                )
            }
            assertThrows("Expected rejection for controlPath=$badPath", IllegalArgumentException::class.java) {
                DeviceHost(
                    singleServiceDevice(
                        serviceId = "urn:upnp-org:serviceId:A",
                        controlPath = badPath,
                    ),
                )
            }
            assertThrows("Expected rejection for eventSubPath=$badPath", IllegalArgumentException::class.java) {
                DeviceHost(
                    singleServiceDevice(
                        serviceId = "urn:upnp-org:serviceId:A",
                        eventSubPath = badPath,
                    ),
                )
            }
        }
    }

    @Test
    fun `DeviceHost 異種HTTPメソッド間のパス共有は許可し自動割り当てや埋め込みデバイスとの衝突は拒否する`() {
        // 異なる HTTP メソッド（GET/POST/SUBSCRIBE）でルーティングされる異種パス間の共有と
        // パス途中の連続スラッシュは有効
        val sharedAcrossMethods = singleServiceDevice(
            serviceId = "urn:upnp-org:serviceId:Shared",
            scpdPath = "/service//shared",
            controlPath = "/service//shared",
            eventSubPath = "/service//shared",
        )
        DeviceHost(sharedAcrossMethods).close()

        // 自動割り当てパス（/scpd/0.xml）と後続サービスの明示指定パスの衝突を拒否
        val autoAssignedConflict = DeviceDefinition(
            udn = "uuid:00000000-0000-0000-0000-000000000910",
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "Auto Conflict",
            manufacturer = "Test",
            modelName = "Test",
            services = listOf(
                ServiceDefinition(
                    serviceType = "urn:schemas-upnp-org:service:A:1",
                    serviceId = "urn:upnp-org:serviceId:A",
                ),
                ServiceDefinition(
                    serviceType = "urn:schemas-upnp-org:service:B:1",
                    serviceId = "urn:upnp-org:serviceId:B",
                    scpdPath = "/scpd/0.xml",
                ),
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHost(autoAssignedConflict)
        }

        // 埋め込みデバイスとルートデバイス間の serviceId 重複を拒否
        val embeddedServiceIdConflict = DeviceDefinition(
            udn = "uuid:00000000-0000-0000-0000-000000000911",
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "Root",
            manufacturer = "Test",
            modelName = "Test",
            services = listOf(
                ServiceDefinition(
                    serviceType = "urn:schemas-upnp-org:service:A:1",
                    serviceId = "urn:upnp-org:serviceId:Dup",
                ),
            ),
            embeddedDevices = listOf(
                DeviceDefinition(
                    udn = "uuid:00000000-0000-0000-0000-000000000912",
                    deviceType = "urn:schemas-upnp-org:device:Basic:1",
                    friendlyName = "Embedded",
                    manufacturer = "Test",
                    modelName = "Test",
                    services = listOf(
                        ServiceDefinition(
                            serviceType = "urn:schemas-upnp-org:service:B:1",
                            serviceId = "urn:upnp-org:serviceId:Dup",
                        ),
                    ),
                ),
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHost(embeddedServiceIdConflict)
        }

        // 埋め込みデバイスとルートデバイス間の同一種別パス衝突を拒否
        val embeddedPathConflict = DeviceDefinition(
            udn = "uuid:00000000-0000-0000-0000-000000000913",
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "Root",
            manufacturer = "Test",
            modelName = "Test",
            services = listOf(
                ServiceDefinition(
                    serviceType = "urn:schemas-upnp-org:service:A:1",
                    serviceId = "urn:upnp-org:serviceId:A",
                    eventSubPath = "/event/common",
                ),
            ),
            embeddedDevices = listOf(
                DeviceDefinition(
                    udn = "uuid:00000000-0000-0000-0000-000000000914",
                    deviceType = "urn:schemas-upnp-org:device:Basic:1",
                    friendlyName = "Embedded",
                    manufacturer = "Test",
                    modelName = "Test",
                    services = listOf(
                        ServiceDefinition(
                            serviceType = "urn:schemas-upnp-org:service:B:1",
                            serviceId = "urn:upnp-org:serviceId:B",
                            eventSubPath = "/event/common",
                        ),
                    ),
                ),
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHost(embeddedPathConflict)
        }

        // scpdPath と /description.xml の衝突を拒否
        assertThrows(IllegalArgumentException::class.java) {
            DeviceHost(
                singleServiceDevice(
                    serviceId = "urn:upnp-org:serviceId:A",
                    scpdPath = DeviceHost.DESCRIPTION_PATH,
                ),
            )
        }
    }

    private fun singleServiceDevice(
        serviceId: String,
        scpdPath: String = "",
        controlPath: String = "",
        eventSubPath: String = "",
    ): DeviceDefinition =
        DeviceDefinition(
            udn = "uuid:00000000-0000-0000-0000-000000000900",
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "Validation Test",
            manufacturer = "Test",
            modelName = "Test",
            services = listOf(
                ServiceDefinition(
                    serviceType = "urn:schemas-upnp-org:service:Sample:1",
                    serviceId = serviceId,
                    scpdPath = scpdPath,
                    controlPath = controlPath,
                    eventSubPath = eventSubPath,
                ),
            ),
        )
}
