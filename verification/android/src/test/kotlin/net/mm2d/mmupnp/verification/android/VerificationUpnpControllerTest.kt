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

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.Device
import net.mm2d.mmupnp.Service
import net.mm2d.mmupnp.cp.ControlPoint
import net.mm2d.mmupnp.cp.DiscoveryEvent
import net.mm2d.mmupnp.cp.EventSubscription
import net.mm2d.mmupnp.cp.SearchDispatchResult
import net.mm2d.mmupnp.cp.SearchTarget
import net.mm2d.mmupnp.host.ActionHandler
import net.mm2d.mmupnp.host.DeviceHost
import net.mm2d.mmupnp.host.HostedEndpoint
import org.junit.Test
import java.io.IOException
import kotlin.time.Duration

@Suppress("NonAsciiCharacters")
class VerificationUpnpControllerTest {
    @Test
    fun `VerificationUpnpController MulticastLock取得失敗時は必要フラグを巻き戻しエラー表示へ届ける`(): Unit =
        runBlocking {
            val cp = FakeControlPoint()
            val host = FakeDeviceHost()
            val lock = FakeMulticastLockHandle(failAcquire = true)
            val statuses = mutableListOf<String>()
            val controller = VerificationUpnpController(
                controlPoint = cp,
                deviceHost = host,
                createMulticastLock = { lock },
                onStatusChanged = { statuses.add(it) },
            )

            controller.startControlPoint()

            assertThat(lock.isHeld).isFalse()
            assertThat(lock.acquireCount).isEqualTo(1)
            assertThat(cp.startCount).isEqualTo(0)
            assertThat(controller.isControlPointLockNeededForTest()).isFalse()
            assertThat(statuses.last()).contains("ControlPoint error: SecurityException: acquire denied")

            // 後続の取得が成功すれば同じコントローラーから正常起動できる
            lock.failAcquire = false
            controller.startControlPoint()

            assertThat(lock.isHeld).isTrue()
            assertThat(cp.isRunning.value).isTrue()
            assertThat(controller.isControlPointLockNeededForTest()).isTrue()
            assertThat(statuses.last()).isEqualTo("ControlPoint started")
        }

    @Test
    fun `VerificationUpnpController 他方が稼働中にロック取得失敗または起動失敗しても稼働中のロックを維持する`(): Unit =
        runBlocking {
            val cp = FakeControlPoint(startError = IOException("bind failed"))
            val host = FakeDeviceHost()
            val lock = FakeMulticastLockHandle()
            val statuses = mutableListOf<String>()
            val controller = VerificationUpnpController(
                controlPoint = cp,
                deviceHost = host,
                createMulticastLock = { lock },
                onStatusChanged = { statuses.add(it) },
            )

            controller.startDeviceHost()
            assertThat(lock.isHeld).isTrue()
            assertThat(controller.isDeviceHostLockNeededForTest()).isTrue()

            controller.startControlPoint()

            assertThat(cp.isRunning.value).isFalse()
            assertThat(controller.isControlPointLockNeededForTest()).isFalse()
            assertThat(controller.isDeviceHostLockNeededForTest()).isTrue()
            assertThat(lock.isHeld).isTrue()
            assertThat(lock.releaseCount).isEqualTo(0)
            assertThat(statuses.last()).contains("ControlPoint error: IOException: bind failed")

            // ロック再取得自体が失敗する状況でも、他方（DeviceHost）の必要フラグは巻き戻さずエラー表示へ届ける
            lock.forceDropForTest()
            lock.failAcquire = true
            controller.startControlPoint()
            assertThat(controller.isControlPointLockNeededForTest()).isFalse()
            assertThat(controller.isDeviceHostLockNeededForTest()).isTrue()
            assertThat(statuses.last()).contains("ControlPoint error: SecurityException: acquire denied")

            // DeviceHost も停止した時点で初めてロックが解放される
            lock.failAcquire = false
            controller.stopDeviceHost()
            assertThat(lock.isHeld).isFalse()
            assertThat(controller.isDeviceHostLockNeededForTest()).isFalse()
        }

    @Test
    fun `VerificationUpnpController 起動キャンセル時は単独ならロック解放し他方稼働中なら維持する`(): Unit =
        runBlocking {
            var cpStartEntered = CompletableDeferred<Unit>()
            val cp = FakeControlPoint(
                onStart = {
                    cpStartEntered.complete(Unit)
                    CompletableDeferred<Unit>().await()
                },
            )
            val host = FakeDeviceHost()
            val lock = FakeMulticastLockHandle()
            val controller = VerificationUpnpController(
                controlPoint = cp,
                deviceHost = host,
                createMulticastLock = { lock },
                onStatusChanged = {},
            )

            val job1 = launch(start = CoroutineStart.UNDISPATCHED) {
                controller.startControlPoint()
            }
            cpStartEntered.await()
            assertThat(lock.isHeld).isTrue()

            job1.cancelAndJoin()
            assertThat(lock.isHeld).isFalse()
            assertThat(controller.isControlPointLockNeededForTest()).isFalse()

            // DeviceHost が稼働中なら ControlPoint の起動キャンセル後もロックを維持する
            controller.startDeviceHost()
            assertThat(lock.isHeld).isTrue()

            cpStartEntered = CompletableDeferred()
            val job2 = launch(start = CoroutineStart.UNDISPATCHED) {
                controller.startControlPoint()
            }
            cpStartEntered.await()
            job2.cancelAndJoin()

            assertThat(lock.isHeld).isTrue()
            assertThat(controller.isControlPointLockNeededForTest()).isFalse()
            assertThat(controller.isDeviceHostLockNeededForTest()).isTrue()
        }

    @Test
    fun `VerificationUpnpController 片方だけの停止ではロックを維持し両方停止またはcloseで解放する`(): Unit =
        runBlocking {
            val cp = FakeControlPoint()
            val host = FakeDeviceHost()
            val lock = FakeMulticastLockHandle()
            val controller = VerificationUpnpController(
                controlPoint = cp,
                deviceHost = host,
                createMulticastLock = { lock },
                onStatusChanged = {},
            )

            controller.startControlPoint()
            controller.startDeviceHost()
            assertThat(lock.isHeld).isTrue()
            assertThat(lock.acquireCount).isEqualTo(1)

            controller.stopControlPoint()
            assertThat(lock.isHeld).isTrue()
            assertThat(lock.releaseCount).isEqualTo(0)

            controller.stopDeviceHost()
            assertThat(lock.isHeld).isFalse()
            assertThat(lock.releaseCount).isEqualTo(1)

            // 再起動後に close() を呼ぶと即座に解放され、以後の起動では再取得されない
            controller.startControlPoint()
            assertThat(lock.isHeld).isTrue()
            controller.close()
            assertThat(lock.isHeld).isFalse()
            assertThat(cp.closed).isTrue()
            assertThat(host.closed).isTrue()

            val acquireCountBefore = lock.acquireCount
            controller.startDeviceHost()
            assertThat(lock.isHeld).isFalse()
            assertThat(lock.acquireCount).isEqualTo(acquireCountBefore)
        }

    private class FakeMulticastLockHandle(
        var failAcquire: Boolean = false,
    ) : MulticastLockHandle {
        override var isHeld: Boolean = false
            private set
        var acquireCount: Int = 0
            private set
        var releaseCount: Int = 0
            private set

        override fun acquire() {
            acquireCount++
            if (failAcquire) {
                throw SecurityException("acquire denied")
            }
            isHeld = true
        }

        override fun release() {
            releaseCount++
            isHeld = false
        }

        fun forceDropForTest() {
            isHeld = false
        }
    }

    private class FakeControlPoint(
        private val startError: Throwable? = null,
        private val onStart: (suspend () -> Unit)? = null,
    ) : ControlPoint {
        private val _devices: MutableStateFlow<List<Device>> = MutableStateFlow(emptyList())
        private val _events: MutableSharedFlow<DiscoveryEvent> = MutableSharedFlow(extraBufferCapacity = 16)
        private val _isRunning: MutableStateFlow<Boolean> = MutableStateFlow(false)

        var startCount: Int = 0
            private set
        var closed: Boolean = false
            private set

        override val devices: StateFlow<List<Device>> = _devices
        override val events: SharedFlow<DiscoveryEvent> = _events
        override val isRunning: StateFlow<Boolean> = _isRunning

        override suspend fun start() {
            startCount++
            onStart?.invoke()
            startError?.let { throw it }
            _isRunning.value = true
        }

        override suspend fun sendSearch(
            target: SearchTarget,
            mx: Duration,
        ): SearchDispatchResult =
            SearchDispatchResult(
                attemptedCount = 1,
                succeededCount = 1,
            )

        override suspend fun fetchDevice(
            location: String,
            fetchServiceDescriptions: Boolean,
        ): Device =
            throw UnsupportedOperationException()

        override suspend fun invokeAction(
            service: Service,
            actionName: String,
            arguments: Map<String, String>,
        ): ActionResult =
            ActionResult.Success()

        override suspend fun subscribe(
            service: Service,
            requestedTimeout: Duration,
            autoRenew: Boolean,
        ): EventSubscription =
            throw UnsupportedOperationException()

        override suspend fun stop() {
            _isRunning.value = false
        }

        override fun findDevice(
            udn: String,
        ): Device? =
            null

        override fun close() {
            closed = true
            _isRunning.value = false
        }
    }

    private class FakeDeviceHost(
        private val startError: Throwable? = null,
    ) : DeviceHost {
        private val _endpoints: MutableStateFlow<List<HostedEndpoint>> = MutableStateFlow(emptyList())
        private val _isRunning: MutableStateFlow<Boolean> = MutableStateFlow(false)
        private val _subscriptionCount: MutableStateFlow<Int> = MutableStateFlow(0)

        var closed: Boolean = false
            private set

        override val endpoints: StateFlow<List<HostedEndpoint>> = _endpoints
        override val isRunning: StateFlow<Boolean> = _isRunning
        override val subscriptionCount: StateFlow<Int> = _subscriptionCount

        override fun setActionHandler(
            serviceId: String,
            handler: ActionHandler?,
        ) {
        }

        override fun updateStateVariables(
            serviceId: String,
            values: Map<String, String>,
        ) {
        }

        override fun stateVariables(
            serviceId: String,
        ): Map<String, String> =
            emptyMap()

        override suspend fun start() {
            startError?.let { throw it }
            _endpoints.value = listOf(
                HostedEndpoint(
                    interfaceName = "eth0",
                    address = "192.0.2.10",
                    port = 8080,
                    descriptionUrl = "http://192.0.2.10:8080/description.xml",
                ),
            )
            _isRunning.value = true
        }

        override suspend fun advertise() {
        }

        override suspend fun stop() {
            _endpoints.value = emptyList()
            _isRunning.value = false
        }

        override fun close() {
            closed = true
            _endpoints.value = emptyList()
            _isRunning.value = false
        }
    }
}
