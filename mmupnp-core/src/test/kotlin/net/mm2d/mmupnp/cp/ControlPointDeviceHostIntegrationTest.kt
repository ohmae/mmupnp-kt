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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.Argument
import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.Device
import net.mm2d.mmupnp.Service
import net.mm2d.mmupnp.StateVariable
import net.mm2d.mmupnp.host.ActionHandler
import net.mm2d.mmupnp.host.DefaultDeviceHost
import net.mm2d.mmupnp.host.DeviceDefinition
import net.mm2d.mmupnp.host.DeviceHost
import net.mm2d.mmupnp.host.DeviceHostConfig
import net.mm2d.mmupnp.host.HostedEndpoint
import net.mm2d.mmupnp.host.ServiceDefinition
import net.mm2d.mmupnp.internal.http.HttpHeaders
import net.mm2d.mmupnp.internal.http.HttpResponse
import net.mm2d.mmupnp.internal.http.HttpServer
import net.mm2d.mmupnp.internal.http.HttpVersion
import net.mm2d.mmupnp.internal.net.HostResolver
import net.mm2d.mmupnp.internal.net.NetworkInterfaces
import net.mm2d.mmupnp.internal.ssdp.SsdpInterfaceTransport
import net.mm2d.mmupnp.internal.ssdp.SsdpMessage
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.StandardProtocolFamily
import java.net.StandardSocketOptions
import java.nio.channels.DatagramChannel
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

@Suppress("NonAsciiCharacters", "UNCHECKED_CAST")
class ControlPointDeviceHostIntegrationTest {
    @Test
    fun `DeviceHost 起動中のstartではBOOTIDを維持し停止後の再起動で増加する`() =
        runBlocking {
            val address = InetAddress.getByName("127.0.0.1")
            val loopback = NetworkInterface.getByInetAddress(address)
            val port = DatagramSocket(0).use { it.localPort }
            val host = DefaultDeviceHost(
                device = DeviceDefinition(
                    udn = "uuid:00000000-0000-0000-0000-000000000107",
                    deviceType = "urn:schemas-upnp-org:device:Basic:1",
                    friendlyName = "Boot Test",
                    manufacturer = "mm2d.net",
                    modelName = "Test",
                ),
                config = DeviceHostConfig(interfaces = listOf(loopback), allowLoopback = true),
                multicastPort = port,
            )
            fun searchBootId(): Int =
                DatagramChannel.open(StandardProtocolFamily.INET).use { channel ->
                    channel.setOption(StandardSocketOptions.IP_MULTICAST_IF, loopback)
                    channel.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, true)
                    val socket = channel.socket()
                    socket.bind(InetSocketAddress(address, 0))
                    socket.soTimeout = 3.seconds.inWholeMilliseconds.toInt()
                    val request = SsdpMessage.buildSearchRequest(SsdpMessage.ROOT_DEVICE, 1.seconds, "Test", port)
                    val group = InetAddress.getByName(SsdpMessage.MULTICAST_ADDRESS_V4)
                    socket.send(DatagramPacket(request, request.size, group, port))
                    val response = DatagramPacket(ByteArray(2048), 2048)
                    socket.receive(response)
                    val message = checkNotNull(SsdpMessage.parse(response.data, response.length))
                    checkNotNull(message.bootId)
                }

            try {
                host.start()
                val first = searchBootId()
                host.start()
                host.advertise()
                assertThat(searchBootId()).isEqualTo(first)
                host.stop()
                host.start()
                assertThat(searchBootId()).isEqualTo(if (first == Int.MAX_VALUE) 1 else first + 1)
            } finally {
                host.close()
            }
        }

    @Test
    fun `ControlPointとDeviceHost ループバック上で発見とDDD・SCPD取得およびbyebye消失を確認できる`() =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val testMulticastPort = 19190
            val udn = "uuid:00000000-0000-0000-0000-000000000100"

            val definition = DeviceDefinition(
                udn = udn,
                deviceType = "urn:schemas-upnp-org:device:Basic:1",
                friendlyName = "Loopback Sample Device",
                manufacturer = "mm2d.net",
                modelName = "Phase1Device",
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

            val host: DeviceHost = DefaultDeviceHost(
                device = definition,
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                    advertisementMaxAge = 60.seconds,
                ),
                multicastPort = testMulticastPort,
            )
            val cp: ControlPoint = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = testMulticastPort,
                hostResolver = HostResolver.SYSTEM,
            )

            try {
                cp.start()
                host.start()
                assertThat(host.isRunning.value).isTrue()
                assertThat(host.endpoints.value).hasSize(1)
                assertThat(host.endpoints.value.first().address).isEqualTo("127.0.0.1")
                assertThrows(UnsupportedOperationException::class.java) {
                    (host.endpoints.value as MutableList<HostedEndpoint>).clear()
                }

                cp.sendSearch(target = SearchTarget.All, mx = 1.seconds)

                val discovered = withTimeout(5.seconds) {
                    cp.devices.first { list -> list.any { it.udn == udn } }
                }.first { it.udn == udn }

                assertThat(discovered.friendlyName).isEqualTo("Loopback Sample Device")
                assertThat(discovered.services).hasSize(1)
                val service = discovered.findServiceById("urn:upnp-org:serviceId:Echo")
                assertThat(service).isNotNull()
                assertThat(service?.description).isNotNull()
                assertThat(service?.findAction("Ping")).isNotNull()
                assertThat(service?.findStateVariable("Status")?.defaultValue).isEqualTo("ready")
                assertThat(cp.findDevice(udn)).isEqualTo(discovered)
                assertThrows(UnsupportedOperationException::class.java) {
                    (cp.devices.value as MutableList<Device>).clear()
                }

                host.stop()
                assertThat(host.isRunning.value).isFalse()
                assertThat(host.endpoints.value).isEmpty()

                withTimeout(5.seconds) {
                    cp.devices.first { list -> list.none { it.udn == udn } }
                }
                assertThat(cp.findDevice(udn)).isNull()
            } finally {
                host.stop()
                cp.stop()
            }
        }

    @Test
    fun `ControlPoint SCPD取得失敗と空SCPD取得成功をServiceDescriptionの有無で区別できる`() =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val testMulticastPort = 19191
            val udn = "uuid:00000000-0000-0000-0000-000000000101"
            val blockedResolveCount = AtomicInteger(0)

            val dddXml = """
                <?xml version="1.0" encoding="utf-8"?>
                <root xmlns="urn:schemas-upnp-org:device-1-0">
                  <device>
                    <deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>
                    <friendlyName>Mixed SCPD Device</friendlyName>
                    <manufacturer>mm2d.net</manufacturer>
                    <modelName>SecurityTest</modelName>
                    <UDN>$udn</UDN>
                    <serviceList>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:Valid:1</serviceType>
                        <serviceId>urn:upnp-org:serviceId:Valid</serviceId>
                        <SCPDURL>/valid-scpd.xml</SCPDURL>
                        <controlURL>/control/valid</controlURL>
                        <eventSubURL>/event/valid</eventSubURL>
                      </service>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:Empty:1</serviceType>
                        <serviceId>urn:upnp-org:serviceId:Empty</serviceId>
                        <SCPDURL>/empty-scpd.xml</SCPDURL>
                        <controlURL>/control/empty</controlURL>
                        <eventSubURL>/event/empty</eventSubURL>
                      </service>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:External:1</serviceType>
                        <serviceId>urn:upnp-org:serviceId:External</serviceId>
                        <SCPDURL>http://evil.example.invalid/scpd.xml</SCPDURL>
                        <controlURL>/control/external</controlURL>
                        <eventSubURL>/event/external</eventSubURL>
                      </service>
                    </serviceList>
                  </device>
                </root>
            """.trimIndent()
            val validScpdXml = """
                <?xml version="1.0" encoding="utf-8"?>
                <scpd xmlns="urn:schemas-upnp-org:service-1-0">
                  <actionList>
                    <action>
                      <name>GetInfo</name>
                    </action>
                  </actionList>
                  <serviceStateTable/>
                </scpd>
            """.trimIndent()
            val emptyScpdXml = """
                <?xml version="1.0" encoding="utf-8"?>
                <scpd xmlns="urn:schemas-upnp-org:service-1-0">
                  <serviceStateTable/>
                </scpd>
            """.trimIndent()

            val server = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 mmupnp-kt/0.0.1",
                readTimeout = 3.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 4096,
                maxBodyBytes = 65536,
                maxConcurrentConnections = 8,
                handler = { req ->
                    val body = when (req.target) {
                        "/description.xml" -> dddXml
                        "/valid-scpd.xml" -> validScpdXml
                        "/empty-scpd.xml" -> emptyScpdXml
                        else -> null
                    }
                    if (body == null) {
                        HttpServer.simpleErrorResponse(404, "Not Found")
                    } else {
                        HttpResponse(
                            version = HttpVersion.HTTP_1_0,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("Content-Type" to "text/xml; charset=\"utf-8\""),
                            body = body.toByteArray(StandardCharsets.UTF_8),
                        )
                    }
                },
            )
            val port = server.start(this)
            val cp: ControlPoint = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = testMulticastPort,
                hostResolver = { host ->
                    if (host == "evil.example.invalid") {
                        blockedResolveCount.incrementAndGet()
                        listOf(InetAddress.getByName("198.51.100.10"))
                    } else {
                        InetAddress.getAllByName(host).toList()
                    }
                },
            )
            val nifInfo = NetworkInterfaces.selectIpv4Interfaces(
                configured = listOf(loopback),
                allowLoopback = true,
            ).first()
            val sender = SsdpInterfaceTransport(
                interfaceInfo = nifInfo,
                multicastPort = testMulticastPort,
            )

            try {
                cp.start()
                sender.start(scope = this, onMulticastMessage = {})
                val notify = SsdpMessage.buildNotifyAlive(
                    location = "http://127.0.0.1:$port/description.xml",
                    nt = SsdpMessage.ROOT_DEVICE,
                    usn = "$udn::${SsdpMessage.ROOT_DEVICE}",
                    maxAge = 60.seconds,
                    server = "Test/1.0 UPnP/1.1",
                    bootId = 1,
                    configId = 1,
                    multicastPort = testMulticastPort,
                )
                sender.sendMulticast(notify)

                val discovered = withTimeout(5.seconds) {
                    cp.devices.first { list -> list.any { it.udn == udn } }
                }.first { it.udn == udn }

                val validService = discovered.findServiceById("urn:upnp-org:serviceId:Valid")
                val emptyService = discovered.findServiceById("urn:upnp-org:serviceId:Empty")
                val externalService = discovered.findServiceById("urn:upnp-org:serviceId:External")

                assertThat(validService?.description).isNotNull()
                assertThat(validService?.findAction("GetInfo")).isNotNull()

                // 空の SCPD は取得成功（description != null）かつ空リストとして区別される
                assertThat(emptyService?.description).isNotNull()
                assertThat(emptyService?.description?.actions).isEmpty()
                assertThat(emptyService?.findAction("Any")).isNull()

                // 不正な外部 URL の SCPD は遮断され取得失敗（description == null）となる
                assertThat(externalService?.description).isNull()
                assertThat(externalService?.findAction("Any")).isNull()
                assertThat(blockedResolveCount.get()).isGreaterThan(0)
            } finally {
                sender.stop()
                cp.stop()
                server.stop()
            }
        }

    @Test
    fun `ControlPointとDeviceHost ライフサイクル契約と外部Job所有権とclose終端性を満たす`() =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val definition = DeviceDefinition(
                udn = "uuid:00000000-0000-0000-0000-000000000102",
                deviceType = "urn:schemas-upnp-org:device:Basic:1",
                friendlyName = "Lifecycle Device",
                manufacturer = "mm2d.net",
                modelName = "Test",
            )

            // 1. 利用可能な NIC がゼロの場合は start() が IOException を送出し停止状態を維持する
            val noNicCp = ControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = false,
                ),
            )
            val noNicHost = DeviceHost(
                device = definition,
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = false,
                ),
            )
            assertThat(runCatching { noNicCp.start() }.exceptionOrNull()).isInstanceOf(IOException::class.java)
            assertThat(noNicCp.isRunning.value).isFalse()
            assertThat(runCatching { noNicHost.start() }.exceptionOrNull()).isInstanceOf(IOException::class.java)
            assertThat(noNicHost.isRunning.value).isFalse()

            // 2. 停止中の sendSearch() / advertise() は IllegalStateException を送出する
            assertThat(runCatching { noNicCp.sendSearch() }.exceptionOrNull())
                .isInstanceOf(IllegalStateException::class.java)
            assertThat(runCatching { noNicHost.advertise() }.exceptionOrNull())
                .isInstanceOf(IllegalStateException::class.java)

            // 3. 外部 Job を渡した場合、stop() では親 Job をキャンセルせず、親 Job キャンセル時に自動停止する
            val parentJob = Job()
            val cp: ControlPoint = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                    coroutineContext = parentJob,
                ),
                multicastPort = 19192,
                hostResolver = HostResolver.SYSTEM,
            )
            val host: DeviceHost = DefaultDeviceHost(
                device = definition,
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                    coroutineContext = parentJob,
                ),
                multicastPort = 19193,
            )

            cp.start()
            host.start()
            cp.stop()
            host.stop()
            assertThat(parentJob.isActive).isTrue()

            // stop() 後は再 start() できる
            cp.start()
            host.start()
            assertThat(cp.isRunning.value).isTrue()
            assertThat(host.isRunning.value).isTrue()

            // 親 Job のキャンセルに連動して自動停止・解放される
            parentJob.cancel()
            withTimeout(3.seconds) {
                cp.isRunning.first { !it }
                host.isRunning.first { !it }
            }
            assertThat(host.endpoints.value).isEmpty()

            // 4. close() は終端操作であり、以降の start() は IllegalStateException となる
            cp.close()
            host.close()
            assertThat(runCatching { cp.start() }.exceptionOrNull())
                .isInstanceOf(IllegalStateException::class.java)
            assertThat(runCatching { host.start() }.exceptionOrNull())
                .isInstanceOf(IllegalStateException::class.java)
        }

    @Test
    fun `ControlPointとDeviceHost 利用側でEmpty実装を定義しデフォルトのfindDeviceを利用できる`() {
        val sampleDevice = Device(
            udn = "uuid:00000000-0000-0000-0000-000000000200",
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "Fake Device",
        )
        var cpClosed = false
        val emptyCp: ControlPoint = object : ControlPoint {
            override val isRunning: StateFlow<Boolean> = MutableStateFlow(false)
            override val devices: StateFlow<List<Device>> = MutableStateFlow(listOf(sampleDevice))
            override val events: SharedFlow<DiscoveryEvent> = MutableSharedFlow()

            override suspend fun start() {
            }

            override suspend fun stop() {
            }

            override suspend fun sendSearch(
                target: SearchTarget,
                mx: Duration,
            ): SearchDispatchResult =
                SearchDispatchResult(
                    attemptedCount = 0,
                    succeededCount = 0,
                )

            override suspend fun fetchDevice(
                location: String,
                fetchServiceDescriptions: Boolean,
            ): Device =
                sampleDevice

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

            override fun close() {
                cpClosed = true
            }
        }

        var hostClosed = false
        val emptyHost: DeviceHost = object : DeviceHost {
            override val isRunning: StateFlow<Boolean> = MutableStateFlow(false)
            override val endpoints: StateFlow<List<HostedEndpoint>> = MutableStateFlow(emptyList())
            override val subscriptionCount: StateFlow<Int> = MutableStateFlow(0)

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
            }

            override suspend fun stop() {
            }

            override suspend fun advertise() {
            }

            override fun close() {
                hostClosed = true
            }
        }

        assertThat(emptyCp.findDevice(sampleDevice.udn)).isEqualTo(sampleDevice)
        emptyCp.close()
        emptyHost.close()
        assertThat(cpClosed).isTrue()
        assertThat(hostClosed).isTrue()
    }

    @Test
    fun `DeviceHostとControlPoint 起動中の呼び出し元キャンセルと親Jobキャンセルでソケットと状態を完全に解放する`() =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val definition = DeviceDefinition(
                udn = "uuid:00000000-0000-0000-0000-000000000103",
                deviceType = "urn:schemas-upnp-org:device:Basic:1",
                friendlyName = "Cancel Start Device",
                manufacturer = "mm2d.net",
                modelName = "Test",
            )
            val fixedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

            // 1. DeviceHost.start() の初回広告直前で呼び出し元をキャンセル
            val enteredHostStart = CompletableDeferred<Unit>()
            val hostCancelledByCaller = DefaultDeviceHost(
                device = definition,
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                    port = fixedPort,
                ),
                multicastPort = 19194,
                onBeforeInitialAdvertise = {
                    enteredHostStart.complete(Unit)
                    awaitCancellation()
                },
            )
            val hostStartJob = launch {
                hostCancelledByCaller.start()
            }
            withTimeout(3.seconds) { enteredHostStart.await() }
            hostStartJob.cancel()
            hostStartJob.join()

            assertThat(hostCancelledByCaller.isRunning.value).isFalse()
            assertThat(hostCancelledByCaller.endpoints.value).isEmpty()
            // バインド済みだった HTTP ポートが確実に解放されていること
            ServerSocket(fixedPort, 1, InetAddress.getLoopbackAddress()).use { bound ->
                assertThat(bound.localPort).isEqualTo(fixedPort)
            }

            // 2. 起動中に外部の親 Job がキャンセルされた場合（DeviceHost / ControlPoint 双方で統一）
            val hostParentJob = Job()
            val hostCancelledByParent = DefaultDeviceHost(
                device = definition,
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                    port = fixedPort,
                    coroutineContext = hostParentJob,
                ),
                multicastPort = 19195,
                onBeforeInitialAdvertise = {
                    hostParentJob.cancel()
                },
            )
            assertThat(runCatching { hostCancelledByParent.start() }.exceptionOrNull())
                .isInstanceOf(CancellationException::class.java)
            assertThat(hostCancelledByParent.isRunning.value).isFalse()
            assertThat(hostCancelledByParent.endpoints.value).isEmpty()
            ServerSocket(fixedPort, 1, InetAddress.getLoopbackAddress()).use { bound ->
                assertThat(bound.localPort).isEqualTo(fixedPort)
            }

            val cpParentJob = Job()
            val cpCancelledByParent = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                    coroutineContext = cpParentJob,
                ),
                multicastPort = 19196,
                hostResolver = HostResolver.SYSTEM,
                onStartupHook = {
                    cpParentJob.cancel()
                },
            )
            assertThat(runCatching { cpCancelledByParent.start() }.exceptionOrNull())
                .isInstanceOf(CancellationException::class.java)
            assertThat(cpCancelledByParent.isRunning.value).isFalse()
            assertThat(cpCancelledByParent.devices.value).isEmpty()

            // 3. 起動途中のバインド失敗時は IOException を送出し、解放済みポートへ即時再バインドできること
            ServerSocket(fixedPort, 1, InetAddress.getLoopbackAddress()).use {
                val bindFailHost = DefaultDeviceHost(
                    device = definition,
                    config = DeviceHostConfig(
                        interfaces = listOf(loopback),
                        allowLoopback = true,
                        port = fixedPort,
                    ),
                    multicastPort = 19198,
                )
                assertThat(runCatching { bindFailHost.start() }.exceptionOrNull())
                    .isInstanceOf(IOException::class.java)
                assertThat(bindFailHost.isRunning.value).isFalse()
                assertThat(bindFailHost.endpoints.value).isEmpty()
            }
            DatagramSocket(0).use { occupiedUdp ->
                // HTTP 待受の確立後に SSDP バインドを失敗させ、終了直後に同一 HTTP ポートを再バインドできること
                var boundHttpPort: Int? = null
                val ssdpBindFailHost = DefaultDeviceHost(
                    device = definition,
                    config = DeviceHostConfig(
                        interfaces = listOf(loopback),
                        allowLoopback = true,
                        port = fixedPort,
                    ),
                    multicastPort = occupiedUdp.localPort,
                    onHttpServerBound = { port ->
                        boundHttpPort = port
                    },
                )
                val failure = runCatching { ssdpBindFailHost.start() }.exceptionOrNull()
                assertThat(boundHttpPort).isEqualTo(fixedPort)
                assertThat(failure).isInstanceOf(IOException::class.java)
                val hasBindCause = generateSequence(failure) { it.cause }.any { it is BindException }
                assertThat(hasBindCause).isTrue()
                assertThat(ssdpBindFailHost.isRunning.value).isFalse()
                assertThat(ssdpBindFailHost.endpoints.value).isEmpty()
                ServerSocket(fixedPort, 1, InetAddress.getLoopbackAddress()).use { rebound ->
                    assertThat(rebound.localPort).isEqualTo(fixedPort)
                }

                val bindFailCp = DefaultControlPoint(
                    config = ControlPointConfig(
                        interfaces = listOf(loopback),
                        allowLoopback = true,
                    ),
                    multicastPort = occupiedUdp.localPort,
                    hostResolver = HostResolver.SYSTEM,
                )
                assertThat(runCatching { bindFailCp.start() }.exceptionOrNull())
                    .isInstanceOf(IOException::class.java)
                assertThat(bindFailCp.isRunning.value).isFalse()
                assertThat(bindFailCp.devices.value).isEmpty()
            }
        }

    @Test
    fun `ControlPoint 発見処理とstopおよび再起動が重なっても終了セッションが一覧やイベントを更新しない`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val testMulticastPort = 19197
            val staleUdn = "uuid:00000000-0000-0000-0000-000000000104"
            val freshUdn = "uuid:00000000-0000-0000-0000-000000000105"

            val reachedBeforeRegister = CompletableDeferred<Unit>()
            val allowContinue = CompletableDeferred<Unit>()
            val pauseFirstSession = AtomicInteger(1)

            val staleHost = DefaultDeviceHost(
                device = DeviceDefinition(
                    udn = staleUdn,
                    deviceType = "urn:schemas-upnp-org:device:Basic:1",
                    friendlyName = "Stale Session Device",
                    manufacturer = "mm2d.net",
                    modelName = "Stale",
                ),
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = testMulticastPort,
            )
            val freshHost = DefaultDeviceHost(
                device = DeviceDefinition(
                    udn = freshUdn,
                    deviceType = "urn:schemas-upnp-org:device:Basic:1",
                    friendlyName = "Fresh Session Device",
                    manufacturer = "mm2d.net",
                    modelName = "Fresh",
                ),
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = testMulticastPort,
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = testMulticastPort,
                hostResolver = HostResolver.SYSTEM,
                onBeforeRegisterDevice = {
                    if (pauseFirstSession.getAndSet(0) == 1) {
                        // stop() によるキャンセル後も registerDevice() まで到達させて旧セッション遮断を検証する
                        withContext(NonCancellable) {
                            reachedBeforeRegister.complete(Unit)
                            allowContinue.await()
                        }
                    }
                },
            )

            val receivedEvents = mutableListOf<DiscoveryEvent>()
            val eventCollector = launch {
                cp.events.collect { event ->
                    receivedEvents.add(event)
                }
            }

            try {
                cp.start()
                staleHost.start()
                cp.sendSearch(target = SearchTarget.All, mx = 1.seconds)

                // DDD/SCPD 取得完了後・registerDevice 直前で一時停止している状態で stop() を開始する
                withTimeout(5.seconds) { reachedBeforeRegister.await() }
                val stopJob = launch {
                    cp.stop()
                }
                // stop() がリソース解放・セッション無効化を終えるのを待ってから旧セッションの registerDevice を進める
                withTimeout(3.seconds) {
                    cp.isRunning.first { !it }
                }
                allowContinue.complete(Unit)
                stopJob.join()
                delay(50.milliseconds)

                assertThat(cp.isRunning.value).isFalse()
                assertThat(cp.devices.value).isEmpty()
                assertThat(receivedEvents.none { it.device.udn == staleUdn }).isTrue()

                // staleHost を停止し、再起動した新セッションで freshHost のみを正常発見できること
                staleHost.stop()
                cp.start()
                freshHost.start()
                cp.sendSearch(target = SearchTarget.All, mx = 1.seconds)

                val discovered = withTimeout(5.seconds) {
                    cp.devices.first { list -> list.any { it.udn == freshUdn } }
                }
                assertThat(discovered.map { it.udn }).containsExactly(freshUdn)
            } finally {
                allowContinue.complete(Unit)
                eventCollector.cancel()
                staleHost.stop()
                freshHost.stop()
                cp.stop()
            }
        }

    @Test
    fun `ControlPoint DDDが別ディレクトリへリダイレクトされた場合URLBase未指定なら最終URLを基準に相対SCPDURLを解決する`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val testMulticastPort = 19199
            val udn = "uuid:00000000-0000-0000-0000-000000000106"

            val dddXml = """
                <?xml version="1.0" encoding="utf-8"?>
                <root xmlns="urn:schemas-upnp-org:device-1-0">
                  <device>
                    <deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>
                    <friendlyName>Redirected Base Device</friendlyName>
                    <manufacturer>mm2d.net</manufacturer>
                    <modelName>RedirectTest</modelName>
                    <UDN>$udn</UDN>
                    <serviceList>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:Redirected:1</serviceType>
                        <serviceId>urn:upnp-org:serviceId:Redirected</serviceId>
                        <SCPDURL>service.xml</SCPDURL>
                        <controlURL>control</controlURL>
                        <eventSubURL>event</eventSubURL>
                      </service>
                    </serviceList>
                  </device>
                </root>
            """.trimIndent()
            val scpdXml = """
                <?xml version="1.0" encoding="utf-8"?>
                <scpd xmlns="urn:schemas-upnp-org:service-1-0">
                  <actionList>
                    <action>
                      <name>RedirectedAction</name>
                    </action>
                  </actionList>
                  <serviceStateTable/>
                </scpd>
            """.trimIndent()

            val server = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 mmupnp-kt/0.0.1",
                readTimeout = 3.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 4096,
                maxBodyBytes = 65536,
                maxConcurrentConnections = 8,
                handler = { req ->
                    when (req.target) {
                        "/legacy/desc.xml" -> HttpResponse(
                            version = req.version,
                            statusCode = 302,
                            reasonPhrase = "Found",
                            headers = HttpHeaders.of("Location" to "/nested/dir/device.xml"),
                        )

                        "/nested/dir/device.xml" -> HttpResponse(
                            version = req.version,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("Content-Type" to "text/xml; charset=\"utf-8\""),
                            body = dddXml.toByteArray(StandardCharsets.UTF_8),
                        )

                        "/nested/dir/service.xml" -> HttpResponse(
                            version = req.version,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("Content-Type" to "text/xml; charset=\"utf-8\""),
                            body = scpdXml.toByteArray(StandardCharsets.UTF_8),
                        )

                        else -> HttpServer.simpleErrorResponse(404, "Not Found")
                    }
                },
            )
            val port = server.start(this)
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = testMulticastPort,
                hostResolver = HostResolver.SYSTEM,
            )
            val nifInfo = NetworkInterfaces.selectIpv4Interfaces(
                configured = listOf(loopback),
                allowLoopback = true,
            ).first()
            val sender = SsdpInterfaceTransport(
                interfaceInfo = nifInfo,
                multicastPort = testMulticastPort,
            )

            try {
                cp.start()
                sender.start(scope = this, onMulticastMessage = {})
                val notify = SsdpMessage.buildNotifyAlive(
                    location = "http://127.0.0.1:$port/legacy/desc.xml",
                    nt = SsdpMessage.ROOT_DEVICE,
                    usn = "$udn::${SsdpMessage.ROOT_DEVICE}",
                    maxAge = 60.seconds,
                    server = "Test/1.0 UPnP/1.1",
                    bootId = 1,
                    configId = 1,
                    multicastPort = testMulticastPort,
                )
                sender.sendMulticast(notify)

                val discovered = withTimeout(5.seconds) {
                    cp.devices.first { list -> list.any { it.udn == udn } }
                }.first { it.udn == udn }

                assertThat(discovered.location).isEqualTo("http://127.0.0.1:$port/legacy/desc.xml")
                assertThat(discovered.baseUrl).isEqualTo("http://127.0.0.1:$port/nested/dir/device.xml")
                val service = discovered.findServiceById("urn:upnp-org:serviceId:Redirected")
                assertThat(service?.scpdUrl).isEqualTo("http://127.0.0.1:$port/nested/dir/service.xml")
                assertThat(service?.controlUrl).isEqualTo("http://127.0.0.1:$port/nested/dir/control")
                assertThat(service?.description).isNotNull()
                assertThat(service?.findAction("RedirectedAction")).isNotNull()
            } finally {
                sender.stop()
                cp.stop()
                server.stop()
            }
        }

    @Test
    fun `ControlPoint USNなし旧通知の取得中にbyebyeと同一LOCATIONの新規通知が届いても旧結果を登録せず新発見を処理する`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val testMulticastPort = 19200
            val udn = "uuid:00000000-0000-0000-0000-000000000107"

            val firstFetchPaused = CompletableDeferred<Unit>()
            val releaseFirstFetch = CompletableDeferred<Unit>()
            val firstFetchFinished = CompletableDeferred<Unit>()
            val secondFetchPaused = CompletableDeferred<Unit>()
            val releaseSecondFetch = CompletableDeferred<Unit>()
            val secondFetchFinished = CompletableDeferred<Unit>()
            val byebyeHandled = CompletableDeferred<Unit>()

            val fetchStartCount = AtomicInteger(0)
            val fetchRegisterIndex = AtomicInteger(0)
            val fetchFinishCount = AtomicInteger(0)
            val currentFriendlyName = java.util.concurrent.atomic.AtomicReference("Old Name")

            val server = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 mmupnp-kt/0.0.1",
                readTimeout = 3.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 4096,
                maxBodyBytes = 65536,
                maxConcurrentConnections = 8,
                handler = { req ->
                    if (req.target == "/description.xml") {
                        val dddXml = """
                            <?xml version="1.0" encoding="utf-8"?>
                            <root xmlns="urn:schemas-upnp-org:device-1-0">
                              <device>
                                <deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>
                                <friendlyName>${currentFriendlyName.get()}</friendlyName>
                                <manufacturer>mm2d.net</manufacturer>
                                <modelName>RaceTest</modelName>
                                <UDN>$udn</UDN>
                              </device>
                            </root>
                        """.trimIndent()
                        HttpResponse(
                            version = req.version,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("Content-Type" to "text/xml; charset=\"utf-8\""),
                            body = dddXml.toByteArray(StandardCharsets.UTF_8),
                        )
                    } else {
                        HttpServer.simpleErrorResponse(404, "Not Found")
                    }
                },
            )
            val port = server.start(this)
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = testMulticastPort,
                hostResolver = HostResolver.SYSTEM,
                onFetchStarted = {
                    fetchStartCount.incrementAndGet()
                },
                onBeforeRegisterDevice = {
                    val idx = fetchRegisterIndex.incrementAndGet()
                    if (idx == 1) {
                        firstFetchPaused.complete(Unit)
                        releaseFirstFetch.await()
                    } else if (idx == 2) {
                        secondFetchPaused.complete(Unit)
                        releaseSecondFetch.await()
                    }
                },
                onFetchFinished = {
                    val done = fetchFinishCount.incrementAndGet()
                    if (done == 1) {
                        firstFetchFinished.complete(Unit)
                    } else if (done == 2) {
                        secondFetchFinished.complete(Unit)
                    }
                },
                onAfterByebyeHandled = { handledUdn ->
                    if (handledUdn == udn) {
                        byebyeHandled.complete(Unit)
                    }
                },
            )
            val nifInfo = NetworkInterfaces.selectIpv4Interfaces(
                configured = listOf(loopback),
                allowLoopback = true,
            ).first()
            val sender = SsdpInterfaceTransport(
                interfaceInfo = nifInfo,
                multicastPort = testMulticastPort,
            )

            try {
                cp.start()
                sender.start(scope = this, onMulticastMessage = {})

                val location = "http://127.0.0.1:$port/description.xml"
                // USN ヘッダが欠落した実機想定の通知
                val usnLessAlive = (
                    "NOTIFY * HTTP/1.1\r\n" +
                        "HOST: 239.255.255.250:$testMulticastPort\r\n" +
                        "CACHE-CONTROL: max-age=60\r\n" +
                        "LOCATION: $location\r\n" +
                        "NT: ${SsdpMessage.ROOT_DEVICE}\r\n" +
                        "NTS: ${SsdpMessage.NTS_ALIVE}\r\n" +
                        "SERVER: Test/1.0 UPnP/1.1\r\n\r\n"
                    ).toByteArray(StandardCharsets.ISO_8859_1)
                val byebyePayload = SsdpMessage.buildNotifyByebye(
                    nt = SsdpMessage.ROOT_DEVICE,
                    usn = "$udn::${SsdpMessage.ROOT_DEVICE}",
                    bootId = 1,
                    configId = 1,
                    multicastPort = testMulticastPort,
                )
                val newAlivePayload = SsdpMessage.buildNotifyAlive(
                    location = location,
                    nt = SsdpMessage.ROOT_DEVICE,
                    usn = "$udn::${SsdpMessage.ROOT_DEVICE}",
                    maxAge = 60.seconds,
                    server = "Test/1.0 UPnP/1.1",
                    bootId = 2,
                    configId = 1,
                    multicastPort = testMulticastPort,
                )

                // 1. USN なし旧通知で DDD 取得（Old Name）を開始し、登録直前で保留する
                sender.sendMulticast(usnLessAlive)
                withTimeout(5.seconds) { firstFetchPaused.await() }

                // 2. 旧取得を保留したまま byebye を送信し、処理完了を同期確認する
                sender.sendMulticast(byebyePayload)
                withTimeout(5.seconds) { byebyeHandled.await() }
                assertThat(cp.pendingMinValidSequenceCountForTest()).isEqualTo(1)

                // 3. 旧取得を保留したまま同一 LOCATION の新規 alive を送信し、新しい取得（New Name）が開始されること
                currentFriendlyName.set("New Name")
                sender.sendMulticast(newAlivePayload)
                withTimeout(5.seconds) { secondFetchPaused.await() }
                assertThat(fetchStartCount.get()).isEqualTo(2)

                // 4. 旧取得を先に解放しても Old Name は登録されないこと
                releaseFirstFetch.complete(Unit)
                withTimeout(5.seconds) { firstFetchFinished.await() }
                assertThat(cp.devices.value).isEmpty()
                assertThat(cp.findDevice(udn)).isNull()

                // 5. 新取得を解放すると New Name が登録され、不要になった消失履歴が回収されること
                releaseSecondFetch.complete(Unit)
                withTimeout(5.seconds) { secondFetchFinished.await() }
                assertThat(cp.findDevice(udn)?.friendlyName).isEqualTo("New Name")
                assertThat(cp.pendingMinValidSequenceCountForTest()).isEqualTo(0)
            } finally {
                releaseFirstFetch.complete(Unit)
                releaseSecondFetch.complete(Unit)
                sender.stop()
                cp.stop()
                server.stop()
            }
        }

    @Test
    fun `ControlPoint USNなし旧取得中に別機器byebyeで同一LOCATIONの新取得が先に完了しても旧結果で上書きしない`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val testMulticastPort = 19201
            val udnA = "uuid:00000000-0000-0000-0000-000000000108"
            val udnB = "uuid:00000000-0000-0000-0000-000000000109"

            val oldFetchPaused = CompletableDeferred<Unit>()
            val releaseOldFetch = CompletableDeferred<Unit>()
            val newFetchPaused = CompletableDeferred<Unit>()
            val releaseNewFetch = CompletableDeferred<Unit>()
            val firstCompletedFetch = CompletableDeferred<Unit>()
            val secondCompletedFetch = CompletableDeferred<Unit>()
            val byebyeBHandled = CompletableDeferred<Unit>()

            val fetchRegisterIndex = AtomicInteger(0)
            val fetchFinishCount = AtomicInteger(0)
            val currentFriendlyName = java.util.concurrent.atomic.AtomicReference("Old Device A")

            val server = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 mmupnp-kt/0.0.1",
                readTimeout = 3.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 4096,
                maxBodyBytes = 65536,
                maxConcurrentConnections = 8,
                handler = { req ->
                    if (req.target == "/description.xml") {
                        val dddXml = """
                            <?xml version="1.0" encoding="utf-8"?>
                            <root xmlns="urn:schemas-upnp-org:device-1-0">
                              <device>
                                <deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>
                                <friendlyName>${currentFriendlyName.get()}</friendlyName>
                                <manufacturer>mm2d.net</manufacturer>
                                <modelName>OverwriteRaceTest</modelName>
                                <UDN>$udnA</UDN>
                              </device>
                            </root>
                        """.trimIndent()
                        HttpResponse(
                            version = req.version,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("Content-Type" to "text/xml; charset=\"utf-8\""),
                            body = dddXml.toByteArray(StandardCharsets.UTF_8),
                        )
                    } else {
                        HttpServer.simpleErrorResponse(404, "Not Found")
                    }
                },
            )
            val port = server.start(this)
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = testMulticastPort,
                hostResolver = HostResolver.SYSTEM,
                onBeforeRegisterDevice = {
                    val idx = fetchRegisterIndex.incrementAndGet()
                    if (idx == 1) {
                        oldFetchPaused.complete(Unit)
                        releaseOldFetch.await()
                    } else if (idx == 2) {
                        newFetchPaused.complete(Unit)
                        releaseNewFetch.await()
                    }
                },
                onFetchFinished = {
                    val done = fetchFinishCount.incrementAndGet()
                    if (done == 1) {
                        firstCompletedFetch.complete(Unit)
                    } else if (done == 2) {
                        secondCompletedFetch.complete(Unit)
                    }
                },
                onAfterByebyeHandled = { handledUdn ->
                    if (handledUdn == udnB) {
                        byebyeBHandled.complete(Unit)
                    }
                },
            )
            val nifInfo = NetworkInterfaces.selectIpv4Interfaces(
                configured = listOf(loopback),
                allowLoopback = true,
            ).first()
            val sender = SsdpInterfaceTransport(
                interfaceInfo = nifInfo,
                multicastPort = testMulticastPort,
            )

            val observedEvents = java.util.Collections.synchronizedList(mutableListOf<DiscoveryEvent>())
            val eventCollector = launch(Dispatchers.Unconfined) {
                cp.events.collect { observedEvents.add(it) }
            }

            try {
                cp.start()
                sender.start(scope = this, onMulticastMessage = {})

                val location = "http://127.0.0.1:$port/description.xml"
                val usnLessAlive = (
                    "NOTIFY * HTTP/1.1\r\n" +
                        "HOST: 239.255.255.250:$testMulticastPort\r\n" +
                        "CACHE-CONTROL: max-age=60\r\n" +
                        "LOCATION: $location\r\n" +
                        "NT: ${SsdpMessage.ROOT_DEVICE}\r\n" +
                        "NTS: ${SsdpMessage.NTS_ALIVE}\r\n" +
                        "SERVER: Test/1.0 UPnP/1.1\r\n\r\n"
                    ).toByteArray(StandardCharsets.ISO_8859_1)
                val byebyeBPayload = SsdpMessage.buildNotifyByebye(
                    nt = SsdpMessage.ROOT_DEVICE,
                    usn = "$udnB::${SsdpMessage.ROOT_DEVICE}",
                    bootId = 1,
                    configId = 1,
                    multicastPort = testMulticastPort,
                )
                val newAliveAPayload = SsdpMessage.buildNotifyAlive(
                    location = location,
                    nt = SsdpMessage.ROOT_DEVICE,
                    usn = "$udnA::${SsdpMessage.ROOT_DEVICE}",
                    maxAge = 60.seconds,
                    server = "Test/1.0 UPnP/1.1",
                    bootId = 2,
                    configId = 1,
                    multicastPort = testMulticastPort,
                )

                // 1. USN なしの機器 A の旧取得（Old Device A）を開始し、登録直前で保留する
                sender.sendMulticast(usnLessAlive)
                withTimeout(5.seconds) { oldFetchPaused.await() }

                // 2. 別機器 B の byebye を送信し、処理完了を同期確認する
                sender.sendMulticast(byebyeBPayload)
                withTimeout(5.seconds) { byebyeBHandled.await() }

                // 3. 同一 LOCATION から機器 A の新取得（New Device A）を開始し、登録直前で同期する
                currentFriendlyName.set("New Device A")
                sender.sendMulticast(newAliveAPayload)
                withTimeout(5.seconds) { newFetchPaused.await() }

                // 4. 新取得を先に解放して登録完了を待つ
                releaseNewFetch.complete(Unit)
                withTimeout(5.seconds) { firstCompletedFetch.await() }
                assertThat(cp.findDevice(udnA)?.friendlyName).isEqualTo("New Device A")

                // 5. 旧取得を後から解放しても新しい記述を上書きしないこと
                releaseOldFetch.complete(Unit)
                withTimeout(5.seconds) { secondCompletedFetch.await() }
                assertThat(cp.findDevice(udnA)?.friendlyName).isEqualTo("New Device A")
                assertThat(cp.pendingMinValidSequenceCountForTest()).isEqualTo(0)
                assertThat(observedEvents.filterIsInstance<DiscoveryEvent.Updated>()).isEmpty()
                assertThat(observedEvents.filterIsInstance<DiscoveryEvent.Found>().map { it.device.friendlyName })
                    .containsExactly("New Device A")
            } finally {
                releaseNewFetch.complete(Unit)
                releaseOldFetch.complete(Unit)
                eventCollector.cancel()
                sender.stop()
                cp.stop()
                server.stop()
            }
        }

    @Test
    fun `ControlPoint 新取得の登録後に新しい記述が期限切れになっても旧取得で再登録やFoundが起きない`(): Unit =
        verifyFetchRace()

    @Test
    fun `ControlPoint 同じLOCATIONで取得中にCONFIGIDが変わると再取得し同一世代の重複は期限だけ更新する`(): Unit =
        verifyFetchRace(oldBootId = 2, oldConfigId = 1)

    @Test
    fun `ControlPoint 同じLOCATIONで取得中にBOOTIDが変わると再取得し同一世代の重複は期限だけ更新する`(): Unit =
        verifyFetchRace(oldBootId = 1, oldConfigId = 2)

    private fun verifyFetchRace(
        oldBootId: Int? = null,
        oldConfigId: Int = 1,
    ): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val testMulticastPort = 19202
            val udnA = "uuid:00000000-0000-0000-0000-00000000010a"
            val udnB = "uuid:00000000-0000-0000-0000-00000000010b"

            val timeSource = TestTimeSource()
            val oldFetchPaused = CompletableDeferred<Unit>()
            val releaseOldFetch = CompletableDeferred<Unit>()
            val newFetchPaused = CompletableDeferred<Unit>()
            val releaseNewFetch = CompletableDeferred<Unit>()
            val firstCompletedFetch = CompletableDeferred<Unit>()
            val secondCompletedFetch = CompletableDeferred<Unit>()
            val byebyeBHandled = CompletableDeferred<Unit>()

            val refreshCheck = timeSource.markNow() + 11.seconds
            val sweepAfterRefresh = CompletableDeferred<Unit>()
            val fetchRegisterIndex = AtomicInteger(0)
            val fetchFinishCount = AtomicInteger(0)
            val currentFriendlyName = java.util.concurrent.atomic.AtomicReference("Old Device A")

            val server = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 mmupnp-kt/0.0.1",
                readTimeout = 3.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 4096,
                maxBodyBytes = 65536,
                maxConcurrentConnections = 8,
                handler = { req ->
                    if (req.target == "/description.xml") {
                        val dddXml = """
                            <?xml version="1.0" encoding="utf-8"?>
                            <root xmlns="urn:schemas-upnp-org:device-1-0">
                              <device>
                                <deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>
                                <friendlyName>${currentFriendlyName.get()}</friendlyName>
                                <manufacturer>mm2d.net</manufacturer>
                                <modelName>ExpireRaceTest</modelName>
                                <UDN>$udnA</UDN>
                              </device>
                            </root>
                        """.trimIndent()
                        HttpResponse(
                            version = req.version,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("Content-Type" to "text/xml; charset=\"utf-8\""),
                            body = dddXml.toByteArray(StandardCharsets.UTF_8),
                        )
                    } else {
                        HttpServer.simpleErrorResponse(404, "Not Found")
                    }
                },
            )
            val port = server.start(this)
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = testMulticastPort,
                hostResolver = HostResolver.SYSTEM,
                timeSource = timeSource,
                expirationCheckInterval = 20.milliseconds,
                onAfterExpirationSweep = {
                    if (refreshCheck.hasPassedNow()) {
                        sweepAfterRefresh.complete(Unit)
                    }
                },
                onBeforeRegisterDevice = {
                    val idx = fetchRegisterIndex.incrementAndGet()
                    if (idx == 1) {
                        oldFetchPaused.complete(Unit)
                        releaseOldFetch.await()
                    } else if (idx == 2) {
                        newFetchPaused.complete(Unit)
                        releaseNewFetch.await()
                    }
                },
                onFetchFinished = {
                    val done = fetchFinishCount.incrementAndGet()
                    if (done == 1) {
                        firstCompletedFetch.complete(Unit)
                    } else if (done == 2) {
                        secondCompletedFetch.complete(Unit)
                    }
                },
                onAfterByebyeHandled = { handledUdn ->
                    if (handledUdn == udnB) {
                        byebyeBHandled.complete(Unit)
                    }
                },
            )
            val nifInfo = NetworkInterfaces.selectIpv4Interfaces(
                configured = listOf(loopback),
                allowLoopback = true,
            ).first()
            val sender = SsdpInterfaceTransport(
                interfaceInfo = nifInfo,
                multicastPort = testMulticastPort,
            )

            val observedEvents = java.util.Collections.synchronizedList(mutableListOf<DiscoveryEvent>())
            val eventCollector = launch(Dispatchers.Unconfined) {
                cp.events.collect { observedEvents.add(it) }
            }

            try {
                cp.start()
                sender.start(scope = this, onMulticastMessage = {})

                val location = "http://127.0.0.1:$port/description.xml"
                val usnLessAlive = (
                    "NOTIFY * HTTP/1.1\r\n" +
                        "HOST: 239.255.255.250:$testMulticastPort\r\n" +
                        "CACHE-CONTROL: max-age=60\r\n" +
                        "LOCATION: $location\r\n" +
                        "NT: ${SsdpMessage.ROOT_DEVICE}\r\n" +
                        "NTS: ${SsdpMessage.NTS_ALIVE}\r\n" +
                        "SERVER: Test/1.0 UPnP/1.1\r\n\r\n"
                    ).toByteArray(StandardCharsets.ISO_8859_1)
                val byebyeBPayload = SsdpMessage.buildNotifyByebye(
                    nt = SsdpMessage.ROOT_DEVICE,
                    usn = "$udnB::${SsdpMessage.ROOT_DEVICE}",
                    bootId = 1,
                    configId = 1,
                    multicastPort = testMulticastPort,
                )
                fun alive(
                    bootId: Int = 2,
                    configId: Int = 2,
                ): ByteArray =
                    SsdpMessage.buildNotifyAlive(
                        location = location,
                        nt = SsdpMessage.ROOT_DEVICE,
                        usn = "$udnA::${SsdpMessage.ROOT_DEVICE}",
                        maxAge = 10.seconds,
                        server = "Test/1.0 UPnP/1.1",
                        bootId = bootId,
                        configId = configId,
                        multicastPort = testMulticastPort,
                    )

                if (oldBootId != null) {
                    sender.sendMulticast(alive(oldBootId, oldConfigId))
                } else {
                    sender.sendMulticast(usnLessAlive)
                }
                withTimeout(5.seconds) { oldFetchPaused.await() }
                if (oldBootId == null) {
                    sender.sendMulticast(byebyeBPayload)
                    withTimeout(5.seconds) { byebyeBHandled.await() }
                }

                currentFriendlyName.set("New Device A")
                sender.sendMulticast(alive())
                withTimeout(5.seconds) { newFetchPaused.await() }
                if (oldBootId != null) {
                    timeSource += 5.seconds
                    sender.sendMulticast(alive())
                    // 同じ受信経路で後続の別機器の通知まで処理されたことを確認する
                    sender.sendMulticast(byebyeBPayload)
                    withTimeout(5.seconds) { byebyeBHandled.await() }
                }

                releaseNewFetch.complete(Unit)
                withTimeout(5.seconds) { firstCompletedFetch.await() }
                assertThat(cp.findDevice(udnA)?.friendlyName).isEqualTo("New Device A")

                if (oldBootId != null) {
                    timeSource += 6.seconds
                    withTimeout(5.seconds) { sweepAfterRefresh.await() }
                    assertThat(cp.findDevice(udnA)?.friendlyName).isEqualTo("New Device A")
                    timeSource += 5.seconds
                } else {
                    timeSource += 11.seconds
                }
                withTimeout(5.seconds) {
                    cp.devices.first { list -> list.none { it.udn == udnA } }
                }
                assertThat(cp.findDevice(udnA)).isNull()
                assertThat(cp.pendingMinValidSequenceCountForTest()).isAtLeast(1)

                // 旧取得を解放しても再登録や Found の再発火が起きず、不要な履歴も回収されること
                releaseOldFetch.complete(Unit)
                withTimeout(5.seconds) { secondCompletedFetch.await() }
                assertThat(fetchRegisterIndex.get()).isEqualTo(2)
                assertThat(cp.devices.value).isEmpty()
                assertThat(cp.findDevice(udnA)).isNull()
                assertThat(cp.pendingMinValidSequenceCountForTest()).isEqualTo(0)
                assertThat(observedEvents.filterIsInstance<DiscoveryEvent.Found>().map { it.device.friendlyName })
                    .containsExactly("New Device A")
                assertThat(observedEvents.filterIsInstance<DiscoveryEvent.Updated>()).isEmpty()
                assertThat(observedEvents.filterIsInstance<DiscoveryEvent.Lost>().map { it.device.friendlyName })
                    .containsExactly("New Device A")
            } finally {
                releaseNewFetch.complete(Unit)
                releaseOldFetch.complete(Unit)
                eventCollector.cancel()
                sender.stop()
                cp.stop()
                server.stop()
            }
        }
}
