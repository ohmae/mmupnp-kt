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

package net.mm2d.mmupnp.verification.android

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.Argument
import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.Device
import net.mm2d.mmupnp.StateVariable
import net.mm2d.mmupnp.cp.ControlPoint
import net.mm2d.mmupnp.cp.ControlPointConfig
import net.mm2d.mmupnp.cp.SearchTarget
import net.mm2d.mmupnp.host.DeviceDefinition
import net.mm2d.mmupnp.host.DeviceHost
import net.mm2d.mmupnp.host.DeviceHostConfig
import net.mm2d.mmupnp.host.ServiceDefinition
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Suppress("NonAsciiCharacters", "TestFunctionName")
@RunWith(AndroidJUnit4::class)
class AndroidUpnpVerificationTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun ControlPointとDeviceHost_MSearch応答によるSSDP発見とHTTP記述取得およびbyebye消失ができる(): Unit =
        runBlocking {
            if (Build.VERSION.SDK_INT >= API_ANDROID_17) {
                assumeTrue(
                    "ACCESS_LOCAL_NETWORK must be granted for self-hosted discovery test",
                    isLocalNetworkPermissionGranted(),
                )
            }
            val udn = "uuid:00000000-0000-0000-0000-00000000a001"
            val host = DeviceHost(
                device = verificationDefinition(udn),
                config = DeviceHostConfig(
                    allowLoopback = false,
                    advertisementMaxAge = 1800.seconds,
                ),
            )
            val cp = ControlPoint(
                config = ControlPointConfig(
                    allowLoopback = false,
                ),
            )
            withMulticastLock {
                try {
                    // DeviceHost を先に起動し初回 alive 送信が終わった後に ControlPoint を起動することで、
                    // 初回 alive ではなく M-SEARCH 応答で発見されることを保証する
                    host.start()
                    assertThat(host.endpoints.value).isNotEmpty()
                    delay(200.milliseconds)

                    cp.start()
                    cp.sendSearch(target = SearchTarget.Udn(udn), mx = 1.seconds)

                    val discovered = withTimeout(10.seconds) {
                        cp.devices.first { list -> list.any { it.udn == udn } }
                    }.first { it.udn == udn }

                    assertThat(discovered.friendlyName).isEqualTo("Android Verify Device")
                    val service = discovered.findServiceById("urn:upnp-org:serviceId:Echo")
                    assertThat(service).isNotNull()
                    assertThat(service?.description).isNotNull()
                    assertThat(service?.findAction("Ping")).isNotNull()
                    assertThat(service?.findStateVariable("Status")?.defaultValue).isEqualTo("ready")

                    host.stop()

                    withTimeout(10.seconds) {
                        cp.devices.first { list -> list.none { it.udn == udn } }
                    }
                    assertThat(cp.findDevice(udn)).isNull()
                } finally {
                    host.stop()
                    cp.stop()
                    host.close()
                    cp.close()
                }
            }
        }

    @Test
    fun Android17_ACCESS_LOCAL_NETWORK許可時は外部LAN応答相手をMSearchで発見し記述取得できる(): Unit =
        runBlocking {
            assumeTrue("Requires Android 17 (API 37+)", Build.VERSION.SDK_INT >= API_ANDROID_17)
            assumeTrue(
                "Skipped because ACCESS_LOCAL_NETWORK is denied",
                isLocalNetworkPermissionGranted(),
            )
            val targetUdn = externalTargetUdn()
            assumeTrue(
                "Skipped because instrumentation argument 'targetUdn' is not provided",
                !targetUdn.isNullOrBlank(),
            )
            val expectedUdn = targetUdn!!
            val cp = ControlPoint(
                config = ControlPointConfig(
                    allowLoopback = false,
                ),
            )
            withMulticastLock {
                try {
                    cp.start()
                    // ssdp:alive を送信しない外部 LAN 応答相手へ M-SEARCH を送信し、応答と DDD/SCPD 取得を確認する
                    cp.sendSearch(target = SearchTarget.Udn(expectedUdn), mx = 2.seconds)

                    val discovered = withTimeout(10.seconds) {
                        cp.devices.first { list -> list.any { it.udn == expectedUdn } }
                    }.first { it.udn == expectedUdn }

                    // 外部応答相手が実際に M-SEARCH を受信して返信した回数を確認する
                    val repliedCount = discovered.modelDescription
                        ?.removePrefix(MSEARCH_REPLIED_PREFIX)
                        ?.toIntOrNull()
                    assertThat(repliedCount).isNotNull()
                    assertThat(repliedCount).isAtLeast(1)

                    val service = discovered.findServiceById("urn:upnp-org:serviceId:Echo")
                    assertThat(service).isNotNull()
                    assertThat(service?.description).isNotNull()
                    assertThat(service?.findAction("Ping")).isNotNull()
                    assertThat(service?.findStateVariable("Status")?.defaultValue).isEqualTo("ready")
                } finally {
                    cp.stop()
                    cp.close()
                }
            }
        }

    @Test
    fun Android17_ACCESS_LOCAL_NETWORK拒否時は外部LAN応答相手の発見がブロックされクラッシュしない(): Unit =
        runBlocking {
            assumeTrue("Requires Android 17 (API 37+)", Build.VERSION.SDK_INT >= API_ANDROID_17)
            assumeTrue(
                "Skipped because ACCESS_LOCAL_NETWORK is granted",
                !isLocalNetworkPermissionGranted(),
            )
            val targetUdn = externalTargetUdn()
            assumeTrue(
                "Skipped because instrumentation argument 'targetUdn' is not provided",
                !targetUdn.isNullOrBlank(),
            )
            val expectedUdn = targetUdn!!
            val cp = ControlPoint(
                config = ControlPointConfig(
                    allowLoopback = false,
                ),
            )
            withMulticastLock {
                try {
                    val startError = runCatching { cp.start() }.exceptionOrNull()
                    if (startError != null) {
                        assertThat(startError).isInstanceOf(IOException::class.java)
                        assertThat(cp.isRunning.value).isFalse()
                    } else {
                        cp.sendSearch(target = SearchTarget.Udn(expectedUdn), mx = 2.seconds)
                        delay(4.seconds)
                        // 指定した外部 LAN 応答相手への到達性がブロックされていることを検証する
                        assertThat(cp.findDevice(expectedUdn)).isNull()
                    }
                } finally {
                    cp.stop()
                    cp.close()
                }
            }
        }

    @Test
    fun Android17_ACCESS_LOCAL_NETWORK拒否時は他LAN機器の記述取得もブロックされる(): Unit =
        runBlocking {
            assumeTrue("Requires Android 17 (API 37+)", Build.VERSION.SDK_INT >= API_ANDROID_17)
            assumeTrue(
                "Skipped because ACCESS_LOCAL_NETWORK is granted",
                !isLocalNetworkPermissionGranted(),
            )
            val cp = ControlPoint(
                config = ControlPointConfig(
                    allowLoopback = false,
                ),
            )
            withMulticastLock {
                try {
                    val startError = runCatching { cp.start() }.exceptionOrNull()
                    if (startError != null) {
                        assertThat(startError).isInstanceOf(IOException::class.java)
                        assertThat(cp.isRunning.value).isFalse()
                    } else {
                        cp.sendSearch(target = SearchTarget.All, mx = 2.seconds)
                        delay(4.seconds)
                        val observed = cp.devices.value
                        val summary = summarizeObservedDevices(observed)
                        if (observed.isNotEmpty()) {
                            Log.w(LOG_TAG, "Denied state observed devices: $summary")
                        }
                        // 自端末 IP 以外の外部 LAN 機器は TCP 接続がブロックされ記述取得できないことを検証する
                        val localAddresses = collectLocalIpv4Addresses()
                        val externalLanDevices = observed.filter { device ->
                            val host = runCatching { URI(device.location).host }.getOrNull().orEmpty()
                            host !in localAddresses
                        }
                        assertWithMessage("Unexpected external LAN devices while denied: $summary")
                            .that(externalLanDevices)
                            .isEmpty()
                    }
                } finally {
                    cp.stop()
                    cp.close()
                }
            }
        }

    private fun externalTargetUdn(): String? =
        InstrumentationRegistry.getArguments().getString(ARG_TARGET_UDN)?.trim()

    private fun summarizeObservedDevices(
        devices: List<Device>,
    ): String {
        val localAddresses = collectLocalIpv4Addresses()
        val gatewayAddresses = collectGatewayIpv4Addresses()
        return devices.mapIndexed { index, device ->
            val host = runCatching { URI(device.location).host }.getOrNull().orEmpty()
            val classification = when {
                host.isBlank() -> "unknown-host"
                host in localAddresses -> "self-interface-ip"
                host in gatewayAddresses -> "gateway-ip"
                host.startsWith("127.") -> "loopback"
                host.startsWith("169.254.") -> "link-local"
                else -> "other-lan-host"
            }
            "[$index:class=$classification,type=${device.deviceType},services=${device.services.size}]"
        }.joinToString(", ")
    }

    private fun collectLocalIpv4Addresses(): Set<String> {
        val result = mutableSetOf<String>()
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptySet()
        while (interfaces.hasMoreElements()) {
            val nic = interfaces.nextElement()
            for (nifAddr in nic.interfaceAddresses) {
                val ipv4 = nifAddr.address as? Inet4Address ?: continue
                ipv4.hostAddress?.let { result.add(it) }
            }
        }
        return result
    }

    private fun collectGatewayIpv4Addresses(): Set<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptySet()
        val network = cm.activeNetwork ?: return emptySet()
        val lp = cm.getLinkProperties(network) ?: return emptySet()
        return lp.routes
            .mapNotNull { it.gateway as? Inet4Address }
            .mapNotNull { it.hostAddress }
            .filter { it != "0.0.0.0" }
            .toSet()
    }

    private fun isLocalNetworkPermissionGranted(): Boolean =
        context.checkSelfPermission(PERMISSION_ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED

    private suspend fun withMulticastLock(
        block: suspend () -> Unit,
    ) {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("mmupnp-android-test")?.apply {
            setReferenceCounted(false)
            acquire()
        }
        try {
            block()
        } finally {
            if (lock != null && lock.isHeld) {
                lock.release()
            }
        }
    }

    private fun verificationDefinition(
        udn: String,
    ): DeviceDefinition =
        DeviceDefinition(
            udn = udn,
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "Android Verify Device",
            manufacturer = "mm2d.net",
            modelName = "AndroidVerify",
            services = listOf(
                ServiceDefinition(
                    serviceType = "urn:schemas-upnp-org:service:Echo:1",
                    serviceId = "urn:upnp-org:serviceId:Echo",
                    actions = listOf(
                        Action(
                            name = "Ping",
                            arguments = listOf(
                                Argument(
                                    name = "Message",
                                    direction = ArgumentDirection.IN,
                                    relatedStateVariableName = "Status",
                                ),
                            ),
                        ),
                    ),
                    stateVariables = listOf(
                        StateVariable(
                            name = "Status",
                            dataType = "string",
                            sendEvents = true,
                            defaultValue = "ready",
                        ),
                    ),
                ),
            ),
        )

    private companion object {
        const val API_ANDROID_17: Int = 37
        const val PERMISSION_ACCESS_LOCAL_NETWORK: String = "android.permission.ACCESS_LOCAL_NETWORK"
        const val ARG_TARGET_UDN: String = "targetUdn"
        const val MSEARCH_REPLIED_PREFIX: String = "msearch-replied="
        const val LOG_TAG: String = "AndroidUpnpVerify"
    }
}
