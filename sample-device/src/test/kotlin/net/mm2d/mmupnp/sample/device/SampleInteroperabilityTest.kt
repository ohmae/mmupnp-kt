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

package net.mm2d.mmupnp.sample.device

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.UpnpError
import net.mm2d.mmupnp.cp.ControlPoint
import net.mm2d.mmupnp.cp.ControlPointConfig
import net.mm2d.mmupnp.cp.EventMessage
import net.mm2d.mmupnp.cp.SearchTarget
import net.mm2d.mmupnp.host.DeviceHostConfig
import org.junit.Test
import java.net.InetAddress
import java.net.NetworkInterface
import kotlin.time.Duration.Companion.seconds

@Suppress("NonAsciiCharacters")
class SampleInteroperabilityTest {
    @Test
    fun `SampleDeviceとControlPoint 発見・SOAP実行・GENA購読・通知・更新・解除の一連動作を確認できる`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val udn = "uuid:00000000-0000-0000-0000-000000000700"
            val sampleDevice = SampleDeviceController(
                udn = udn,
                friendlyName = "Sample Interop Device",
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
            )
            val controlPoint = ControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
            )

            try {
                controlPoint.start()
                sampleDevice.start()
                controlPoint.sendSearch(target = SearchTarget.All, mx = 1.seconds)

                val discovered = withTimeout(5.seconds) {
                    controlPoint.devices.first { list -> list.any { it.udn == udn } }
                }.first { it.udn == udn }
                val service = discovered.findServiceById(SAMPLE_SERVICE_ID)!!
                val pingAction = service.findAction("Ping")!!
                val getStatusAction = service.findAction("GetStatus")!!

                // 1) SOAP 実行（正常・GetStatus・Fault 402）
                val pingResult = controlPoint.invokeAction(
                    service = service,
                    action = pingAction,
                    arguments = mapOf("Message" to "Hello Sample"),
                )
                assertThat(pingResult.getOrThrow()["Reply"]).isEqualTo("Pong: Hello Sample")

                val statusResult = controlPoint.invokeAction(
                    service = service,
                    action = getStatusAction,
                )
                assertThat(statusResult.getOrThrow()).containsExactly(
                    "Message",
                    "Hello Sample",
                    "PingCount",
                    "1",
                )

                val faultResult = controlPoint.invokeAction(
                    service = service,
                    action = pingAction,
                    arguments = mapOf("Message" to ""),
                )
                assertThat(faultResult).isEqualTo(ActionResult.Fault(UpnpError.INVALID_ARGS))

                // 2) GENA 購読と初期イベント（SEQ: 0）
                val subscription = controlPoint.subscribe(
                    service = service,
                    requestedTimeout = 120.seconds,
                    autoRenew = true,
                )
                assertThat(sampleDevice.subscriptionCount.value).isEqualTo(1)

                val received = mutableListOf<EventMessage>()
                val gotSeq0 = CompletableDeferred<Unit>()
                val gotSeq1 = CompletableDeferred<Unit>()
                val gotSeq2 = CompletableDeferred<Unit>()
                val collectDone = CompletableDeferred<Unit>()
                val collectJob = launch {
                    subscription.events.collect { event ->
                        received.add(event)
                        when (received.size) {
                            1 -> gotSeq0.complete(Unit)
                            2 -> gotSeq1.complete(Unit)
                            3 -> gotSeq2.complete(Unit)
                        }
                    }
                    collectDone.complete(Unit)
                }

                withTimeout(5.seconds) { gotSeq0.await() }
                assertThat(received[0].sequenceNumber).isEqualTo(0L)
                assertThat(received[0].hasGap).isFalse()
                assertThat(received[0].properties).containsExactly(
                    "LastMessage",
                    "Hello Sample",
                    "PingCount",
                    "1",
                )

                // 3) SOAP Ping 実行に伴う GENA 通知（SEQ: 1）
                val ping2 = controlPoint.invokeAction(
                    service = service,
                    action = pingAction,
                    arguments = mapOf("Message" to "From Browser"),
                )
                assertThat(ping2.getOrThrow()["Reply"]).isEqualTo("Pong: From Browser")

                withTimeout(5.seconds) { gotSeq1.await() }
                assertThat(received[1].sequenceNumber).isEqualTo(1L)
                assertThat(received[1].hasGap).isFalse()
                assertThat(received[1].properties).containsExactly(
                    "LastMessage",
                    "From Browser",
                    "PingCount",
                    "2",
                )

                // 4) デバイス側からの状態更新に伴う GENA 通知（SEQ: 2）
                sampleDevice.updateMessage("Manual Update")
                withTimeout(5.seconds) { gotSeq2.await() }
                assertThat(received[2].sequenceNumber).isEqualTo(2L)
                assertThat(received[2].hasGap).isFalse()
                assertThat(received[2].properties).containsExactly("LastMessage", "Manual Update")

                // 5) GENA 購読更新（renew）
                val renewedTimeout = subscription.renew(requestedTimeout = 60.seconds)
                assertThat(renewedTimeout).isEqualTo(60.seconds)
                assertThat(subscription.timeout).isEqualTo(60.seconds)

                // 6) GENA 購読解除（unsubscribe）
                subscription.unsubscribe()
                withTimeout(5.seconds) { collectDone.await() }
                collectJob.join()
                withTimeout(5.seconds) {
                    sampleDevice.subscriptionCount.first { it == 0 }
                }
            } finally {
                controlPoint.stop()
                sampleDevice.stop()
            }
        }
}
