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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.Argument
import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.Service
import net.mm2d.mmupnp.SoapFaultException
import net.mm2d.mmupnp.StateVariable
import net.mm2d.mmupnp.UpnpError
import net.mm2d.mmupnp.UrlValidationPolicy
import net.mm2d.mmupnp.host.DefaultDeviceHost
import net.mm2d.mmupnp.host.DeviceDefinition
import net.mm2d.mmupnp.host.DeviceHostConfig
import net.mm2d.mmupnp.host.ServiceDefinition
import net.mm2d.mmupnp.internal.gena.GenaCodec
import net.mm2d.mmupnp.internal.http.HttpClient
import net.mm2d.mmupnp.internal.http.HttpHeaders
import net.mm2d.mmupnp.internal.http.HttpProtocolException
import net.mm2d.mmupnp.internal.http.HttpResponse
import net.mm2d.mmupnp.internal.http.HttpServer
import net.mm2d.mmupnp.internal.http.HttpVersion
import net.mm2d.mmupnp.internal.net.HostResolver
import net.mm2d.mmupnp.internal.net.NetworkInterfaces
import net.mm2d.mmupnp.internal.net.TargetUrlValidationException
import net.mm2d.mmupnp.internal.net.TargetUrlValidator
import net.mm2d.mmupnp.internal.soap.SoapCodec
import net.mm2d.mmupnp.internal.ssdp.SsdpMessage
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

@Suppress("NonAsciiCharacters")
class SoapAndGenaIntegrationTest {
    private val serviceId: String = "urn:upnp-org:serviceId:Sample"
    private val serviceType: String = "urn:schemas-upnp-org:service:Sample:1"

    private fun sampleDeviceDefinition(
        udn: String = "uuid:00000000-0000-0000-0000-000000000500",
    ): DeviceDefinition =
        DeviceDefinition(
            udn = udn,
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "Phase2 Test Device",
            manufacturer = "mm2d.net",
            modelName = "Phase2Model",
            services = listOf(
                ServiceDefinition(
                    serviceType = serviceType,
                    serviceId = serviceId,
                    actions = listOf(
                        Action(
                            name = "Ping",
                            arguments = listOf(
                                Argument("Message", ArgumentDirection.IN, "LastMessage"),
                                Argument("Extra", ArgumentDirection.OUT, "InternalNote"),
                                Argument("Reply", ArgumentDirection.OUT, "LastMessage", isReturnValue = true),
                            ),
                        ),
                        Action(
                            name = "Combine",
                            arguments = listOf(
                                Argument("First", ArgumentDirection.IN, "LastMessage"),
                                Argument("Second", ArgumentDirection.IN, "InternalNote"),
                                Argument("Joined", ArgumentDirection.OUT, "LastMessage", isReturnValue = true),
                            ),
                        ),
                        Action(
                            name = "FailWithException",
                            arguments = emptyList(),
                        ),
                        Action(
                            name = "CrashAction",
                            arguments = emptyList(),
                        ),
                    ),
                    stateVariables = listOf(
                        StateVariable(
                            name = "LastMessage",
                            dataType = "string",
                            sendEvents = true,
                            defaultValue = "Initial",
                        ),
                        StateVariable(
                            name = "Counter",
                            dataType = "ui4",
                            sendEvents = true,
                            defaultValue = "0",
                        ),
                        StateVariable(
                            name = "InternalNote",
                            dataType = "string",
                            sendEvents = false,
                            defaultValue = "hidden",
                        ),
                    ),
                ),
            ),
        )

    @Test
    fun `SOAP ControlPointからDeviceHostのアクション実行とFault・エラー処理をエンドツーエンドで検証できる`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val multicastPort = 19210
            val udn = "uuid:00000000-0000-0000-0000-000000000501"
            val host = DefaultDeviceHost(
                device = sampleDeviceDefinition(udn),
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
            )
            host.setActionHandler(serviceId) { request ->
                when (request.actionName) {
                    "Ping" -> {
                        val msg = request["Message"].orEmpty()
                        if (msg.isBlank()) {
                            ActionResult.Fault(UpnpError.INVALID_ARGS)
                        } else {
                            ActionResult.Success(
                                mapOf(
                                    "Reply" to "Pong: $msg",
                                    "Extra" to "ok",
                                ),
                            )
                        }
                    }

                    "FailWithException" -> throw SoapFaultException(UpnpError(701, "Custom Failure"))

                    "CrashAction" -> error("unexpected internal failure")

                    else -> ActionResult.Fault(UpnpError.INVALID_ACTION)
                }
            }
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
                hostResolver = HostResolver.SYSTEM,
            )

            try {
                cp.start()
                host.start()
                cp.sendSearch(mx = 1.seconds)

                val device = withTimeout(5.seconds) {
                    cp.devices.first { list -> list.any { it.udn == udn } }
                }.first { it.udn == udn }
                val service = device.findServiceById(serviceId)!!
                val pingAction = service.findAction("Ping")!!

                // 正常実行（特殊文字エスケープと Action オーバーロード）
                val success = cp.invokeAction(
                    service = service,
                    action = pingAction,
                    arguments = mapOf("Message" to "A & <B>"),
                )
                assertThat(success).isInstanceOf(ActionResult.Success::class.java)
                val outArgs = success.getOrThrow()
                assertThat(outArgs["Reply"]).isEqualTo("Pong: A & <B>")
                assertThat(outArgs["Extra"]).isEqualTo("ok")
                // <retval/> が先頭に配置されていること
                assertThat(outArgs.keys.toList()).containsExactly("Reply", "Extra").inOrder()

                // ハンドラ返却の SOAP Fault
                val fault = cp.invokeAction(
                    service = service,
                    actionName = "Ping",
                    arguments = mapOf("Message" to ""),
                )
                assertThat(fault).isEqualTo(ActionResult.Fault(UpnpError.INVALID_ARGS))
                assertThrows(SoapFaultException::class.java) {
                    fault.getOrThrow()
                }

                // SoapFaultException スローの変換
                val customFault = cp.invokeAction(service = service, actionName = "FailWithException")
                assertThat(customFault).isEqualTo(ActionResult.Fault(UpnpError(701, "Custom Failure")))

                // 予期せぬ例外は 501 Action Failed に変換
                val crashFault = cp.invokeAction(service = service, actionName = "CrashAction")
                assertThat(crashFault).isEqualTo(ActionResult.Fault(UpnpError.ACTION_FAILED))

                // 未定義アクションは 401 Invalid Action
                val unknownFault = cp.invokeAction(service = service, actionName = "NoSuchAction")
                assertThat(unknownFault).isEqualTo(ActionResult.Fault(UpnpError.INVALID_ACTION))

                // ハンドラ解除後は 501 Action Failed
                host.setActionHandler(serviceId, null)
                val unregisteredFault = cp.invokeAction(
                    service = service,
                    actionName = "Ping",
                    arguments = mapOf("Message" to "test"),
                )
                assertThat(unregisteredFault).isEqualTo(ActionResult.Fault(UpnpError.ACTION_FAILED))

                // 不正 Content-Type は 415 Unsupported Media Type（UDA 1.1 §3.2.1）
                val rawClient = HttpClient(
                    urlValidator = TargetUrlValidator(
                        policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                        allowLoopback = true,
                    ),
                    connectTimeout = 5.seconds,
                    readTimeout = 5.seconds,
                    totalTimeout = 5.seconds,
                    maxRedirects = 0,
                    maxHeaderBytes = 16 * 1024,
                    maxBodyBytes = 64 * 1024,
                    userAgent = "Test/1.0",
                )
                val unsupportedRes = rawClient.request(
                    method = "POST",
                    url = service.controlUrl,
                    headers = HttpHeaders.of(
                        "CONTENT-TYPE" to "application/json",
                        "SOAPACTION" to SoapCodec.buildSoapActionHeader(serviceType, "Ping"),
                    ),
                    body = "{}".toByteArray(StandardCharsets.UTF_8),
                )
                assertThat(unsupportedRes.statusCode).isEqualTo(415)

                // ControlPoint の URL 検証によりパブリック IP の controlUrl は拒否される
                val publicService = service.copy(controlUrl = "http://93.184.216.34:80/control")
                val validationError = runCatching {
                    cp.invokeAction(publicService, "Ping")
                }.exceptionOrNull()
                assertThat(validationError).isInstanceOf(TargetUrlValidationException::class.java)
            } finally {
                cp.stop()
                host.stop()
            }
        }

    @Test
    fun `ControlPoint 予告されたBOOTIDへの移行では機器と購読を維持し予告のない変更で再取得する`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val network = NetworkInterfaces.selectIpv4Interfaces(listOf(loopback), allowLoopback = true).first()
            val udn = "uuid:00000000-0000-0000-0000-000000000509"
            // 実際の広告が混ざらないようにポートを分ける。
            val host = DefaultDeviceHost(
                device = sampleDeviceDefinition(udn),
                config = DeviceHostConfig(interfaces = listOf(loopback), allowLoopback = true),
                multicastPort = 19297,
            )
            val otherUdn = "uuid:00000000-0000-0000-0000-000000000510"
            val otherHost = DefaultDeviceHost(
                device = sampleDeviceDefinition(otherUdn),
                config = DeviceHostConfig(interfaces = listOf(loopback), allowLoopback = true),
                multicastPort = 19299,
            )
            var fetches = 0
            val cp = DefaultControlPoint(
                config = ControlPointConfig(interfaces = listOf(loopback), allowLoopback = true),
                multicastPort = 19298,
                hostResolver = HostResolver.SYSTEM,
                onFetchStarted = { fetches++ },
            )
            try {
                host.start()
                cp.start()
                val location = host.endpoints.value.first().descriptionUrl
                fun notify(
                    id: Int,
                    nts: String,
                    next: String? = null,
                ) {
                    val headers = buildList {
                        add("LOCATION" to location)
                        add("USN" to "$udn::upnp:rootdevice")
                        add("NTS" to nts)
                        add("BOOTID.UPNP.ORG" to id.toString())
                        add("CONFIGID.UPNP.ORG" to "1")
                        if (next != null) add("NEXTBOOTID.UPNP.ORG" to next)
                    }
                    cp.receiveForTest(SsdpMessage.Request("NOTIFY", HttpHeaders.fromList(headers)), network, this)
                }

                withTimeout(5.seconds) {
                    // 記述取得が完了する前の予告も登録後の照合に使う。
                    notify(0, SsdpMessage.NTS_ALIVE)
                    notify(0, SsdpMessage.NTS_UPDATE, "1")
                    val original = cp.devices.first { it.isNotEmpty() }.single()
                    notify(1, SsdpMessage.NTS_ALIVE)
                    val subscription = cp.subscribe(original.findServiceById(serviceId)!!, autoRenew = false)
                    notify(1, SsdpMessage.NTS_UPDATE, "002")
                    notify(1, SsdpMessage.NTS_UPDATE, "002")
                    notify(2, SsdpMessage.NTS_ALIVE)
                    notify(2, SsdpMessage.NTS_UPDATE, "3")
                    val response = SsdpMessage.buildSearchResponse(
                        location = location,
                        st = SsdpMessage.ROOT_DEVICE,
                        usn = "$udn::upnp:rootdevice",
                        maxAge = 60.seconds,
                        server = "Test/1.0 UPnP/1.1",
                        bootId = 3,
                        configId = 1,
                    )
                    cp.receiveForTest(checkNotNull(SsdpMessage.parse(response)), network, this@runBlocking)
                    yield()
                    assertThat(fetches).isEqualTo(1)
                    assertThat(cp.devices.value.single()).isSameInstanceAs(original)
                    assertThat(subscription.renew(requestedTimeout = 60.seconds)).isEqualTo(60.seconds)

                    for (invalid in listOf(null, "bad", "-1", "+4", "2147483648", "2", "3")) {
                        notify(3, SsdpMessage.NTS_UPDATE, invalid)
                    }
                    yield()
                    assertThat(fetches).isEqualTo(1)
                    otherHost.start()
                    val otherResponse = SsdpMessage.buildSearchResponse(
                        location = otherHost.endpoints.value.first().descriptionUrl,
                        st = SsdpMessage.ROOT_DEVICE,
                        usn = "$otherUdn::upnp:rootdevice",
                        maxAge = 60.seconds,
                        server = "Test/1.0 UPnP/1.1",
                        bootId = 3,
                        configId = 1,
                    )
                    cp.receiveForTest(checkNotNull(SsdpMessage.parse(otherResponse)), network, this@runBlocking)
                    val other = cp.devices.first { it.size == 2 }.single { it.udn == otherUdn }
                    val unaffected = cp.subscribe(other.findServiceById(serviceId)!!)
                    val updated = async(start = CoroutineStart.UNDISPATCHED) { cp.events.first() }
                    val finished = async { subscription.events.toList() }
                    notify(4, SsdpMessage.NTS_ALIVE)
                    assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(1)
                    finished.await()
                    assertThat(updated.await()).isInstanceOf(DiscoveryEvent.Updated::class.java)
                    assertThat(fetches).isEqualTo(3)

                    val service = cp.devices.value.single { it.udn == udn }.findServiceById(serviceId)!!
                    val renewed = cp.subscribe(service)
                    renewed.events.first()
                    notify(4, SsdpMessage.NTS_BYEBYE)
                    assertThat(cp.devices.value).containsExactly(other)
                    assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(1)
                    assertThat(renewed.events.toList()).isEmpty()
                    assertThat(unaffected.renew(requestedTimeout = 60.seconds)).isEqualTo(60.seconds)
                }
            } finally {
                cp.close()
                otherHost.stop()
                host.stop()
            }
        }

    @Test
    fun `GENA 購読から初期イベント・状態更新バッチ通知・更新・解除まで一連のフローが動作する`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val multicastPort = 19211
            val udn = "uuid:00000000-0000-0000-0000-000000000502"
            val host = DefaultDeviceHost(
                device = sampleDeviceDefinition(udn),
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
            )
            // start() 前に初期状態値を変更できること
            host.updateStateVariables(
                serviceId = serviceId,
                values = mapOf("LastMessage" to "BeforeStart"),
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
                hostResolver = HostResolver.SYSTEM,
            )

            try {
                cp.start()
                host.start()
                cp.sendSearch(mx = 1.seconds)

                val device = withTimeout(5.seconds) {
                    cp.devices.first { list -> list.any { it.udn == udn } }
                }.first { it.udn == udn }
                val service = device.findServiceById(serviceId)!!

                val subscription = cp.subscribe(
                    service = service,
                    requestedTimeout = 120.seconds,
                    autoRenew = false,
                )
                assertThat(subscription.subscriptionId).startsWith("uuid:")
                assertThat(subscription.timeout).isEqualTo(120.seconds)
                assertThat(host.subscriptionCount.value).isEqualTo(1)

                val received = mutableListOf<EventMessage>()
                val gotInitial = CompletableDeferred<Unit>()
                val gotSecond = CompletableDeferred<Unit>()
                val collectDone = CompletableDeferred<Unit>()

                val collector = launch {
                    subscription.events.collect { message ->
                        received.add(message)
                        if (received.size == 1) {
                            gotInitial.complete(Unit)
                        } else if (received.size == 2) {
                            gotSecond.complete(Unit)
                        }
                    }
                    collectDone.complete(Unit)
                }

                // 初期イベント（SEQ=0）に sendEvents=true の全変数が含まれ、sendEvents=false は含まれないこと
                withTimeout(5.seconds) { gotInitial.await() }
                assertThat(received[0].subscriptionId).isEqualTo(subscription.subscriptionId)
                assertThat(received[0].sequenceNumber).isEqualTo(0L)
                assertThat(received[0].hasGap).isFalse()
                assertThat(received[0].properties).containsExactly(
                    "LastMessage",
                    "BeforeStart",
                    "Counter",
                    "0",
                )

                // 手動 renew は有効期限を更新し、初期イベントを再送しない
                val renewedTimeout = subscription.renew(requestedTimeout = 60.seconds)
                assertThat(renewedTimeout).isEqualTo(60.seconds)
                assertThat(subscription.timeout).isEqualTo(60.seconds)

                // 複数状態変数の更新が 1 つのイベント（SEQ=1）にまとまり、非イベント変数は送られない
                host.updateStateVariables(
                    serviceId = serviceId,
                    values = mapOf(
                        "LastMessage" to "Updated",
                        "Counter" to "1",
                        "InternalNote" to "secret",
                    ),
                )
                withTimeout(5.seconds) { gotSecond.await() }
                assertThat(received[1].sequenceNumber).isEqualTo(1L)
                assertThat(received[1].hasGap).isFalse()
                assertThat(received[1].properties).containsExactly(
                    "LastMessage",
                    "Updated",
                    "Counter",
                    "1",
                )

                // UNSUBSCRIBE によりイベントストリームが終了し、DeviceHost の購読数も 0 になる
                subscription.unsubscribe()
                withTimeout(5.seconds) { collectDone.await() }
                collector.join()
                withTimeout(5.seconds) {
                    host.subscriptionCount.first { it == 0 }
                }
            } finally {
                cp.stop()
                host.stop()
            }
        }

    @Test
    fun `GENA observeEventsはコレクターのキャンセル時に自動でUNSUBSCRIBEしControlPoint停止時も全購読を解除する`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val multicastPort = 19212
            val udn = "uuid:00000000-0000-0000-0000-000000000503"
            val host = DefaultDeviceHost(
                device = sampleDeviceDefinition(udn),
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
                hostResolver = HostResolver.SYSTEM,
            )

            try {
                cp.start()
                host.start()
                cp.sendSearch(mx = 1.seconds)

                val device = withTimeout(5.seconds) {
                    cp.devices.first { list -> list.any { it.udn == udn } }
                }.first { it.udn == udn }
                val service = device.findServiceById(serviceId)!!

                // observeEvents を 1 件受信して抜けると自動 UNSUBSCRIBE される
                val initial = withTimeout(5.seconds) {
                    cp.observeEvents(service).first()
                }
                assertThat(initial.sequenceNumber).isEqualTo(0L)
                withTimeout(5.seconds) {
                    host.subscriptionCount.first { it == 0 }
                }

                // 購読を維持したまま ControlPoint.stop() を呼ぶと UNSUBSCRIBE が送られストリームも完了する
                val sub = cp.subscribe(service = service, autoRenew = false)
                assertThat(host.subscriptionCount.value).isEqualTo(1)
                val firstEvent = withTimeout(5.seconds) { sub.events.first() }
                assertThat(firstEvent.sequenceNumber).isEqualTo(0L)

                val ended = CompletableDeferred<Unit>()
                val collectJob = launch {
                    sub.events.toList()
                    ended.complete(Unit)
                }
                cp.stop()
                withTimeout(5.seconds) { ended.await() }
                collectJob.join()
                withTimeout(5.seconds) {
                    host.subscriptionCount.first { it == 0 }
                }
            } finally {
                cp.stop()
                host.stop()
            }
        }

    @Test
    fun `GENA 自動更新が動作し更新拒否412時はイベントストリームがIOExceptionで終了する`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val multicastPort = 19213
            val renewCount = AtomicInteger(0)
            val sid = "uuid:00000000-0000-0000-0000-000000000599"
            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    when (request.method) {
                        "SUBSCRIBE" -> {
                            val reqSid = request.headers["SID"]
                            if (reqSid == null) {
                                HttpResponse(
                                    version = HttpVersion.HTTP_1_1,
                                    statusCode = 200,
                                    reasonPhrase = "OK",
                                    headers = HttpHeaders.of(
                                        "SID" to sid,
                                        "TIMEOUT" to "Second-2",
                                    ),
                                )
                            } else {
                                val count = renewCount.incrementAndGet()
                                if (count == 1) {
                                    HttpResponse(
                                        version = HttpVersion.HTTP_1_1,
                                        statusCode = 200,
                                        reasonPhrase = "OK",
                                        headers = HttpHeaders.of(
                                            "SID" to sid,
                                            "TIMEOUT" to "Second-2",
                                        ),
                                    )
                                } else {
                                    HttpServer.simpleErrorResponse(412, "Precondition Failed")
                                }
                            }
                        }

                        else -> HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.EMPTY,
                        )
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
                hostResolver = HostResolver.SYSTEM,
            )

            val port = fakeServer.start(this)
            try {
                cp.start()
                val service = Service(
                    serviceType = serviceType,
                    serviceId = serviceId,
                    scpdUrl = "",
                    controlUrl = "",
                    eventSubUrl = "http://127.0.0.1:$port/event/0",
                )
                val sub = cp.subscribe(
                    service = service,
                    requestedTimeout = 2.seconds,
                    autoRenew = true,
                )
                val failure = withTimeout(6.seconds) {
                    runCatching { sub.events.toList() }.exceptionOrNull()
                }
                assertThat(renewCount.get()).isGreaterThan(1)
                assertThat(failure).isInstanceOf(IOException::class.java)
            } finally {
                cp.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `stop CALLBACKの名前解決中に停止しても購読が残らず再起動後に購読できる`(): Unit =
        runBlocking {
            val address = InetAddress.getByName("127.0.0.1")
            val resolving = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val device = sampleDeviceDefinition("uuid:00000000-0000-0000-0000-000000000505")
            val silent = device.services.single().copy(
                serviceId = "urn:upnp-org:serviceId:Silent",
                stateVariables = listOf(StateVariable("InternalNote", "string", sendEvents = false)),
                actions = emptyList(),
            )
            val host = DefaultDeviceHost(
                device = device.copy(services = device.services + silent),
                config = DeviceHostConfig(
                    interfaces = listOf(NetworkInterface.getByInetAddress(address)),
                    allowLoopback = true,
                    maxSubscriptionsPerService = 1,
                ),
                multicastPort = 19350,
                hostResolver = HostResolver {
                    resolving.complete(Unit)
                    runBlocking { withTimeout(10.seconds) { resume.await() } }
                    listOf(address)
                },
            )
            fun subscribe(
                path: String = "/event/0",
            ): Socket {
                val endpoint = host.endpoints.value.first()
                val socket = Socket(endpoint.address, endpoint.port)
                socket.soTimeout = 5.seconds.inWholeMilliseconds.toInt()
                val request = listOf(
                    "SUBSCRIBE $path HTTP/1.1",
                    "HOST: ${endpoint.address}:${endpoint.port}",
                    "CALLBACK: <http://callback.test:8080/notify>",
                    "NT: upnp:event",
                    "",
                    "",
                ).joinToString("\r\n")
                socket.getOutputStream().write(request.toByteArray())
                return socket
            }

            try {
                host.start()
                subscribe("/event/1").use { socket ->
                    assertThat(socket.getInputStream().bufferedReader().readLine()).startsWith("HTTP/1.1 404")
                }
                subscribe().use { socket ->
                    withTimeout(5.seconds) { resolving.await() }
                    val stopping = async(Dispatchers.Default) { host.stop() }
                    // 接続が閉じた時点で購読のクリアは完了している。
                    assertThat(socket.getInputStream().read()).isEqualTo(-1)
                    resume.complete(Unit)
                    stopping.await()
                }
                assertThat(host.subscriptionCount.value).isEqualTo(0)

                host.start()
                subscribe().use { socket ->
                    assertThat(socket.getInputStream().bufferedReader().readLine()).startsWith("HTTP/1.1 200")
                    assertThat(host.subscriptionCount.value).isEqualTo(1)
                }
            } finally {
                resume.complete(Unit)
                host.stop()
            }
        }

    @Test
    fun `GENA 配信待ちに購読期限が切れると差分通知を送信しない`(): Unit =
        verifyQueuedNotification(renew = false)

    @Test
    fun `GENA 配信待ちに購読を延長すると旧期限後も差分通知を送信する`(): Unit =
        verifyQueuedNotification(renew = true)

    private fun verifyQueuedNotification(
        renew: Boolean,
    ): Unit =
        runBlocking {
            val address = InetAddress.getByName("127.0.0.1")
            val clock = TestTimeSource()
            val host = DefaultDeviceHost(
                device = sampleDeviceDefinition(),
                config = DeviceHostConfig(
                    interfaces = listOf(NetworkInterface.getByInetAddress(address)),
                    allowLoopback = true,
                ),
                multicastPort = 19351,
                timeSource = clock,
                subscriptionCheckInterval = 60.seconds,
            )
            val initial = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val next = CompletableDeferred<String?>()
            val callback = HttpServer(
                port = 0,
                bindAddress = address,
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("NOTIFY"),
                handler = { request ->
                    val seq = request.headers["SEQ"]
                    if (seq == "0") {
                        initial.complete(Unit)
                        release.await()
                    } else {
                        next.complete(seq)
                    }
                    HttpResponse(
                        version = request.version,
                        statusCode = 200,
                        reasonPhrase = "OK",
                        headers = HttpHeaders.EMPTY,
                    )
                },
            )
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )
            val port = callback.start(this)
            try {
                host.start()
                val endpoint = host.endpoints.value.first()
                val url = "http://${endpoint.address}:${endpoint.port}/event/0"
                val response = rawClient.request(
                    method = "SUBSCRIBE",
                    url = url,
                    headers = HttpHeaders.of(
                        "CALLBACK" to "<http://127.0.0.1:$port/notify>",
                        "NT" to "upnp:event",
                        "TIMEOUT" to "Second-1",
                    ),
                )
                assertThat(response.statusCode).isEqualTo(200)
                withTimeout(5.seconds) { initial.await() }
                host.updateStateVariables(serviceId, mapOf("LastMessage" to "Updated"))
                if (renew) {
                    val renewal = rawClient.request(
                        method = "SUBSCRIBE",
                        url = url,
                        headers = HttpHeaders.of("SID" to response.headers["SID"]!!, "TIMEOUT" to "Second-10"),
                    )
                    assertThat(renewal.statusCode).isEqualTo(200)
                }
                clock += 2.seconds
                release.complete(Unit)
                if (renew) {
                    assertThat(withTimeout(5.seconds) { next.await() }).isEqualTo("1")
                } else {
                    withTimeout(5.seconds) { host.subscriptionCount.first { it == 0 } }
                    assertThat(next.isCompleted).isFalse()
                }
            } finally {
                release.complete(Unit)
                host.stop()
                callback.stop()
            }
        }

    @Test
    fun `GENA DeviceHostのCALLBACK同一セグメント拒否・ヘッダ違反・有効期限切れが仕様通りに処理される`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val multicastPort = 19214
            val testTime = TestTimeSource()
            val host = DefaultDeviceHost(
                device = sampleDeviceDefinition("uuid:00000000-0000-0000-0000-000000000504"),
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
                timeSource = testTime,
                subscriptionCheckInterval = 100.milliseconds,
            )
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )

            try {
                host.start()
                val endpoint = host.endpoints.value.first()
                val eventUrl = "http://${endpoint.address}:${endpoint.port}/event/0"

                // セグメント外の CALLBACK は 412 Precondition Failed で拒否される
                val outsideRes = rawClient.request(
                    method = "SUBSCRIBE",
                    url = eventUrl,
                    headers = HttpHeaders.of(
                        "CALLBACK" to "<http://93.184.216.34:8080/notify>",
                        "NT" to "upnp:event",
                        "TIMEOUT" to "Second-60",
                    ),
                )
                assertThat(outsideRes.statusCode).isEqualTo(412)
                assertThat(host.subscriptionCount.value).isEqualTo(0)

                // SID と NT の併用は 400 Incompatible header fields
                val incompatibleRes = rawClient.request(
                    method = "SUBSCRIBE",
                    url = eventUrl,
                    headers = HttpHeaders.of(
                        "SID" to "uuid:00000000-0000-0000-0000-000000000599",
                        "NT" to "upnp:event",
                    ),
                )
                assertThat(incompatibleRes.statusCode).isEqualTo(400)

                // 未知の SID 更新・解除は 412 Precondition Failed
                val unknownRenew = rawClient.request(
                    method = "SUBSCRIBE",
                    url = eventUrl,
                    headers = HttpHeaders.of("SID" to "uuid:00000000-0000-0000-0000-000000000599"),
                )
                assertThat(unknownRenew.statusCode).isEqualTo(412)

                val unknownUnsub = rawClient.request(
                    method = "UNSUBSCRIBE",
                    url = eventUrl,
                    headers = HttpHeaders.of("SID" to "uuid:00000000-0000-0000-0000-000000000599"),
                )
                assertThat(unknownUnsub.statusCode).isEqualTo(412)

                // 有効なループバック購読を登録し、TestTimeSource を進めると期限切れになる
                val validSub = rawClient.request(
                    method = "SUBSCRIBE",
                    url = eventUrl,
                    headers = HttpHeaders.of(
                        "CALLBACK" to "<http://127.0.0.1:1/unused>",
                        "NT" to "upnp:event",
                        "TIMEOUT" to "Second-10",
                    ),
                )
                assertThat(validSub.statusCode).isEqualTo(200)
                val sid = validSub.headers["SID"]!!
                assertThat(host.subscriptionCount.value).isEqualTo(1)

                testTime += 11.seconds
                val expiredRenew = rawClient.request(
                    method = "SUBSCRIBE",
                    url = eventUrl,
                    headers = HttpHeaders.of("SID" to sid),
                )
                assertThat(expiredRenew.statusCode).isEqualTo(412)
                assertThat(host.subscriptionCount.value).isEqualTo(0)
            } finally {
                host.stop()
            }
        }

    @Test
    fun `GENA ControlPointがSEQ欠落のhasGap検知と未知SIDへの412応答を行う`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val multicastPort = 19215
            val capturedCallback = AtomicReference<String?>(null)
            val sid = "uuid:00000000-0000-0000-0000-000000000588"
            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method == "SUBSCRIBE") {
                        capturedCallback.set(GenaCodec.parseCallbackUrls(request.headers["CALLBACK"])?.first())
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of(
                                "SID" to sid,
                                "TIMEOUT" to "Second-300",
                            ),
                        )
                    } else {
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.EMPTY,
                        )
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
                hostResolver = HostResolver.SYSTEM,
            )
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )

            val port = fakeServer.start(this)
            try {
                cp.start()
                val service = Service(
                    serviceType = serviceType,
                    serviceId = serviceId,
                    scpdUrl = "",
                    controlUrl = "",
                    eventSubUrl = "http://127.0.0.1:$port/event/0",
                )
                val sub = cp.subscribe(service = service, autoRenew = false)
                val callbackUrl = capturedCallback.get()!!

                val body0 = GenaCodec.buildPropertySetXml(mapOf("State" to "A"))
                    .toByteArray(StandardCharsets.UTF_8)
                val res0 = rawClient.request(
                    method = "NOTIFY",
                    url = callbackUrl,
                    headers = HttpHeaders.of(
                        "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                        "NT" to GenaCodec.NT_UPNP_EVENT,
                        "NTS" to GenaCodec.NTS_PROPCHANGE,
                        "SID" to sid,
                        "SEQ" to "0",
                    ),
                    body = body0,
                )
                assertThat(res0.statusCode).isEqualTo(200)

                // SEQ=1 を飛ばして SEQ=3 を送る -> hasGap=true
                val body3 = GenaCodec.buildPropertySetXml(mapOf("State" to "B"))
                    .toByteArray(StandardCharsets.UTF_8)
                val res3 = rawClient.request(
                    method = "NOTIFY",
                    url = callbackUrl,
                    headers = HttpHeaders.of(
                        "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                        "NT" to GenaCodec.NT_UPNP_EVENT,
                        "NTS" to GenaCodec.NTS_PROPCHANGE,
                        "SID" to sid,
                        "SEQ" to "3",
                    ),
                    body = body3,
                )
                assertThat(res3.statusCode).isEqualTo(200)

                // 未知の SID は 412 Precondition Failed
                val unknownSidRes = rawClient.request(
                    method = "NOTIFY",
                    url = callbackUrl,
                    headers = HttpHeaders.of(
                        "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                        "NT" to GenaCodec.NT_UPNP_EVENT,
                        "NTS" to GenaCodec.NTS_PROPCHANGE,
                        "SID" to "uuid:00000000-0000-0000-0000-000000000999",
                        "SEQ" to "0",
                    ),
                    body = body0,
                )
                assertThat(unknownSidRes.statusCode).isEqualTo(412)

                val received = mutableListOf<EventMessage>()
                val done = CompletableDeferred<Unit>()
                val job = launch {
                    sub.events.collect { event ->
                        received.add(event)
                        if (received.size == 2) {
                            done.complete(Unit)
                        }
                    }
                }
                withTimeout(5.seconds) { done.await() }
                job.cancel()

                assertThat(received[0].sequenceNumber).isEqualTo(0L)
                assertThat(received[0].hasGap).isFalse()
                assertThat(received[1].sequenceNumber).isEqualTo(3L)
                assertThat(received[1].hasGap).isTrue()
                assertThat(received[1]["State"]).isEqualTo("B")
            } finally {
                cp.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `GENA SUBSCRIBE応答返却前にSEQ0のNOTIFYが先行到着しても取りこぼさず受信できる`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val multicastPort = 19216
            val sid = "uuid:00000000-0000-0000-0000-000000000577"
            val earlyNotifyStatus = CompletableDeferred<Int>()
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )
            val serverScope = this
            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method == "SUBSCRIBE") {
                        val callbackUrl = GenaCodec.parseCallbackUrls(request.headers["CALLBACK"])!!.first()
                        val notifyLaunched = CompletableDeferred<Unit>()
                        // SUBSCRIBE の 200 OK を返す前に並行して SEQ: 0 NOTIFY を先行送信する
                        serverScope.launch {
                            notifyLaunched.complete(Unit)
                            val body = GenaCodec.buildPropertySetXml(mapOf("Early" to "yes"))
                                .toByteArray(StandardCharsets.UTF_8)
                            val res = rawClient.request(
                                method = "NOTIFY",
                                url = callbackUrl,
                                headers = HttpHeaders.of(
                                    "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                                    "NT" to GenaCodec.NT_UPNP_EVENT,
                                    "NTS" to GenaCodec.NTS_PROPCHANGE,
                                    "SID" to sid,
                                    "SEQ" to "0",
                                ),
                                body = body,
                            )
                            earlyNotifyStatus.complete(res.statusCode)
                        }
                        notifyLaunched.await()
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of(
                                "SID" to sid,
                                "TIMEOUT" to "Second-300",
                            ),
                        )
                    } else {
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.EMPTY,
                        )
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
                hostResolver = HostResolver.SYSTEM,
            )

            val port = fakeServer.start(this)
            try {
                cp.start()
                val service = Service(
                    serviceType = serviceType,
                    serviceId = serviceId,
                    scpdUrl = "",
                    controlUrl = "",
                    eventSubUrl = "http://127.0.0.1:$port/event/0",
                )
                val sub = cp.subscribe(service = service, autoRenew = false)
                assertThat(withTimeout(5.seconds) { earlyNotifyStatus.await() }).isEqualTo(200)
                val event = withTimeout(5.seconds) { sub.events.first() }
                assertThat(event.subscriptionId).isEqualTo(sid)
                assertThat(event.sequenceNumber).isEqualTo(0L)
                assertThat(event.hasGap).isFalse()
                assertThat(event["Early"]).isEqualTo("yes")
            } finally {
                cp.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `HTTP ヘッダに改行を含むSOAPや任意リクエストはソケット送信前に拒否される`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val receivedCount = AtomicInteger(0)
            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("POST", "GET"),
                handler = {
                    receivedCount.incrementAndGet()
                    HttpResponse(
                        version = HttpVersion.HTTP_1_1,
                        statusCode = 200,
                        reasonPhrase = "OK",
                        headers = HttpHeaders.EMPTY,
                    )
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19217,
                hostResolver = HostResolver.SYSTEM,
            )
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )
            val port = fakeServer.start(this)
            try {
                val evilService = Service(
                    serviceType = "urn:schemas-upnp-org:service:Sample:1\r\nX-Evil: injected",
                    serviceId = serviceId,
                    scpdUrl = "",
                    controlUrl = "http://127.0.0.1:$port/control/0",
                )
                val soapError = runCatching {
                    cp.invokeAction(evilService, "Ping")
                }.exceptionOrNull()
                assertThat(soapError).isInstanceOf(HttpProtocolException::class.java)

                val rawError = runCatching {
                    rawClient.request(
                        method = "GET",
                        url = "http://127.0.0.1:$port/test",
                        headers = HttpHeaders.of("X-Test" to "line1\r\nX-Injected: bad"),
                    )
                }.exceptionOrNull()
                assertThat(rawError).isInstanceOf(HttpProtocolException::class.java)
                assertThat(receivedCount.get()).isEqualTo(0)
            } finally {
                cp.close()
                fakeServer.stop()
            }
        }

    @Test
    fun `GENA 確立済み購読でも発行したコールバックパスと異なるパスへのNOTIFYは412で拒否される`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val capturedCallback = AtomicReference<String?>(null)
            val sid = "uuid:00000000-0000-0000-0000-000000000566"
            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method == "SUBSCRIBE") {
                        capturedCallback.set(GenaCodec.parseCallbackUrls(request.headers["CALLBACK"])?.first())
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("SID" to sid, "TIMEOUT" to "Second-300"),
                        )
                    } else {
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19218,
                hostResolver = HostResolver.SYSTEM,
            )
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )
            val port = fakeServer.start(this)
            try {
                cp.start()
                val service = Service(
                    serviceType = serviceType,
                    serviceId = serviceId,
                    scpdUrl = "",
                    controlUrl = "",
                    eventSubUrl = "http://127.0.0.1:$port/event/0",
                )
                val sub = cp.subscribe(service = service, autoRenew = false)
                val callbackUrl = capturedCallback.get()!!
                val baseUrl = callbackUrl.substringBefore("/event/")
                val body = GenaCodec.buildPropertySetXml(mapOf("V" to "1"))
                    .toByteArray(StandardCharsets.UTF_8)
                val notifyHeaders = HttpHeaders.of(
                    "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                    "NT" to GenaCodec.NT_UPNP_EVENT,
                    "NTS" to GenaCodec.NTS_PROPCHANGE,
                    "SID" to sid,
                    "SEQ" to "0",
                )

                // 正しい SID でも別トークンパスや任意パスは 412 で拒否
                val wrongTokenRes = rawClient.request(
                    method = "NOTIFY",
                    url = "$baseUrl/event/wrong-token",
                    headers = notifyHeaders,
                    body = body,
                )
                assertThat(wrongTokenRes.statusCode).isEqualTo(412)

                val wrongPathRes = rawClient.request(
                    method = "NOTIFY",
                    url = "$baseUrl/arbitrary",
                    headers = notifyHeaders,
                    body = body,
                )
                assertThat(wrongPathRes.statusCode).isEqualTo(412)

                // 正しいパス＋正しい SID のみ 200 で受理される
                val validRes = rawClient.request(
                    method = "NOTIFY",
                    url = callbackUrl,
                    headers = notifyHeaders,
                    body = body,
                )
                assertThat(validRes.statusCode).isEqualTo(200)
                val event = withTimeout(5.seconds) { sub.events.first() }
                assertThat(event["V"]).isEqualTo("1")
            } finally {
                cp.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `GENA 有効期間1秒で期限前に自動更新され手動renewによる期間短縮も即座に再スケジュールされる`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val sid1 = "uuid:00000000-0000-0000-0000-000000000551"
            val sid2 = "uuid:00000000-0000-0000-0000-000000000552"
            val shortRenewReceived = CompletableDeferred<Unit>()
            val rescheduledAutoRenewReceived = CompletableDeferred<Unit>()
            val sid2RenewCount = AtomicInteger(0)

            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method != "SUBSCRIBE") {
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    } else if (request.target == "/event/short") {
                        val reqSid = request.headers["SID"]
                        if (reqSid != null) {
                            shortRenewReceived.complete(Unit)
                        }
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("SID" to sid1, "TIMEOUT" to "Second-1"),
                        )
                    } else {
                        val reqSid = request.headers["SID"]
                        if (reqSid == null) {
                            HttpResponse(
                                version = HttpVersion.HTTP_1_1,
                                statusCode = 200,
                                reasonPhrase = "OK",
                                headers = HttpHeaders.of("SID" to sid2, "TIMEOUT" to "Second-300"),
                            )
                        } else {
                            val count = sid2RenewCount.incrementAndGet()
                            if (count >= 2) {
                                rescheduledAutoRenewReceived.complete(Unit)
                            }
                            HttpResponse(
                                version = HttpVersion.HTTP_1_1,
                                statusCode = 200,
                                reasonPhrase = "OK",
                                headers = HttpHeaders.of("SID" to sid2, "TIMEOUT" to "Second-2"),
                            )
                        }
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19219,
                hostResolver = HostResolver.SYSTEM,
            )
            val port = fakeServer.start(this)
            try {
                cp.start()
                // 1) 有効期間 1 秒の場合、1 秒未満（約 500ms）で自動更新が送信される
                val shortService = Service(
                    serviceType = serviceType,
                    serviceId = serviceId,
                    scpdUrl = "",
                    controlUrl = "",
                    eventSubUrl = "http://127.0.0.1:$port/event/short",
                )
                val shortSub = cp.subscribe(
                    service = shortService,
                    requestedTimeout = 1.seconds,
                    autoRenew = true,
                )
                withTimeout(950.milliseconds) {
                    shortRenewReceived.await()
                }
                shortSub.unsubscribe()

                // 2) 300 秒購読を手動 renew で 2 秒に短縮すると、150 秒待たずに約 1 秒後に自動更新される
                val longService = Service(
                    serviceType = serviceType,
                    serviceId = serviceId,
                    scpdUrl = "",
                    controlUrl = "",
                    eventSubUrl = "http://127.0.0.1:$port/event/reschedule",
                )
                val longSub = cp.subscribe(
                    service = longService,
                    requestedTimeout = 300.seconds,
                    autoRenew = true,
                )
                assertThat(longSub.timeout).isEqualTo(300.seconds)
                val shortened = longSub.renew(requestedTimeout = 2.seconds)
                assertThat(shortened).isEqualTo(2.seconds)
                withTimeout(3.seconds) {
                    rescheduledAutoRenewReceived.await()
                }
                longSub.unsubscribe()
            } finally {
                cp.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `SOAP 空Bodyや別アクションの200応答はIOExceptionとなりOUT引数なし正当応答は成功する`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("POST"),
                handler = { request ->
                    val xml = when (request.target) {
                        "/empty" -> """
                            <?xml version="1.0" encoding="utf-8"?>
                            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
                              <s:Body/>
                            </s:Envelope>
                        """.trimIndent()

                        "/wrong" -> """
                            <?xml version="1.0" encoding="utf-8"?>
                            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
                              <s:Body>
                                <u:DifferentResponse xmlns:u="$serviceType"/>
                              </s:Body>
                            </s:Envelope>
                        """.trimIndent()

                        else -> """
                            <?xml version="1.0" encoding="utf-8"?>
                            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
                              <s:Body>
                                <u:NoOutResponse xmlns:u="$serviceType"/>
                              </s:Body>
                            </s:Envelope>
                        """.trimIndent()
                    }
                    HttpResponse(
                        version = HttpVersion.HTTP_1_1,
                        statusCode = 200,
                        reasonPhrase = "OK",
                        headers = HttpHeaders.of("CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8),
                        body = xml.toByteArray(StandardCharsets.UTF_8),
                    )
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19220,
                hostResolver = HostResolver.SYSTEM,
            )
            val port = fakeServer.start(this)
            try {
                val emptyService = Service(serviceType, serviceId, "", "http://127.0.0.1:$port/empty")
                assertThat(runCatching { cp.invokeAction(emptyService, "NoOut") }.exceptionOrNull())
                    .isInstanceOf(IOException::class.java)

                val wrongService = Service(serviceType, serviceId, "", "http://127.0.0.1:$port/wrong")
                assertThat(runCatching { cp.invokeAction(wrongService, "NoOut") }.exceptionOrNull())
                    .isInstanceOf(IOException::class.java)

                val okService = Service(serviceType, serviceId, "", "http://127.0.0.1:$port/ok")
                assertThat(cp.invokeAction(okService, "NoOut")).isEqualTo(ActionResult.Success(emptyMap()))
            } finally {
                cp.close()
                fakeServer.stop()
            }
        }

    @Test
    fun `GENA 通知が集中してもDeviceHostとControlPoint双方でSEQ0初期イベントが消失せず溢れを検知できる`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val multicastPort = 19221
            val udn = "uuid:00000000-0000-0000-0000-000000000505"
            lateinit var host: DefaultDeviceHost
            host = DefaultDeviceHost(
                device = sampleDeviceDefinition(udn),
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
                onBeforeSubscribeResponse = {
                    // SUBSCRIBE 応答返却前に大量の差分更新を発生させても SEQ: 0 が押し出されないこと
                    for (i in 1..80) {
                        host.updateStateVariables(
                            serviceId = serviceId,
                            values = mapOf("Counter" to i.toString()),
                        )
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = multicastPort,
                hostResolver = HostResolver.SYSTEM,
            )

            try {
                cp.start()
                host.start()
                val endpoint = host.endpoints.value.first()
                val service = Service(
                    serviceType = serviceType,
                    serviceId = serviceId,
                    scpdUrl = "",
                    controlUrl = "",
                    eventSubUrl = "http://${endpoint.address}:${endpoint.port}/event/0",
                )
                val sub = cp.subscribe(service = service, autoRenew = false)
                val firstEvent = withTimeout(5.seconds) { sub.events.first() }
                assertThat(firstEvent.sequenceNumber).isEqualTo(0L)
                assertThat(firstEvent["LastMessage"]).isEqualTo("Initial")
                assertThat(firstEvent["Counter"]).isEqualTo("0")
                sub.unsubscribe()
            } finally {
                cp.stop()
                host.stop()
            }

            // ControlPoint 受信側のバッファ溢れでも SEQ: 0 が保護され、溢れ後に hasGap=true が立つこと
            val capturedCallback = AtomicReference<String?>(null)
            val sid = "uuid:00000000-0000-0000-0000-000000000544"
            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method == "SUBSCRIBE") {
                        capturedCallback.set(GenaCodec.parseCallbackUrls(request.headers["CALLBACK"])?.first())
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("SID" to sid, "TIMEOUT" to "Second-300"),
                        )
                    } else {
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    }
                },
            )
            val cp2 = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19222,
                hostResolver = HostResolver.SYSTEM,
            )
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )
            val fakePort = fakeServer.start(this)
            try {
                cp2.start()
                val service = Service(serviceType, serviceId, "", "", "http://127.0.0.1:$fakePort/event/0")
                val sub = cp2.subscribe(service = service, autoRenew = false)
                val callbackUrl = capturedCallback.get()!!

                // コレクター未開始のまま 80 件（SEQ 0..79）を送りバッファ（64）を溢れさせる
                for (seq in 0L..79L) {
                    val body = GenaCodec.buildPropertySetXml(mapOf("Count" to seq.toString()))
                        .toByteArray(StandardCharsets.UTF_8)
                    val res = rawClient.request(
                        method = "NOTIFY",
                        url = callbackUrl,
                        headers = HttpHeaders.of(
                            "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                            "NT" to GenaCodec.NT_UPNP_EVENT,
                            "NTS" to GenaCodec.NTS_PROPCHANGE,
                            "SID" to sid,
                            "SEQ" to seq.toString(),
                        ),
                        body = body,
                    )
                    assertThat(res.statusCode).isEqualTo(200)
                }

                sub.close()
                val collected = withTimeout(5.seconds) { sub.events.toList() }
                assertThat(collected.first().sequenceNumber).isEqualTo(0L)
                assertThat(collected.first().hasGap).isFalse()
                assertThat(collected[1].hasGap).isTrue()
                assertThat(collected.last().sequenceNumber).isEqualTo(79L)
            } finally {
                cp2.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `SOAP DeviceHostがIN引数の欠落・重複・順序不正を402で拒否し未知要素は無視して処理する`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val handlerCalls = AtomicInteger(0)
            val host = DefaultDeviceHost(
                device = sampleDeviceDefinition("uuid:00000000-0000-0000-0000-000000000506"),
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19223,
            )
            host.setActionHandler(serviceId) { request ->
                handlerCalls.incrementAndGet()
                assertThat(request.arguments.keys.toList()).containsExactly("First", "Second").inOrder()
                ActionResult.Success(mapOf("Joined" to "${request["First"]}:${request["Second"]}"))
            }
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )
            try {
                host.start()
                val endpoint = host.endpoints.value.first()
                val controlUrl = "http://${endpoint.address}:${endpoint.port}/control/0"
                val soapHeaders = HttpHeaders.of(
                    "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                    "SOAPACTION" to SoapCodec.buildSoapActionHeader(serviceType, "Combine"),
                )

                suspend fun postRaw(
                    innerXml: String,
                ): Pair<Int, ActionResult> {
                    val xml = """
                        <?xml version="1.0" encoding="utf-8"?>
                        <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"
                            s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
                          <s:Body>
                            <u:Combine xmlns:u="$serviceType">$innerXml</u:Combine>
                          </s:Body>
                        </s:Envelope>
                    """.trimIndent()
                    val res = rawClient.request(
                        method = "POST",
                        url = controlUrl,
                        headers = soapHeaders,
                        body = xml.toByteArray(StandardCharsets.UTF_8),
                    )
                    return res.statusCode to SoapCodec.parseActionResponse(
                        statusCode = res.statusCode,
                        xml = res.bodyAsString(),
                        expectedActionName = "Combine",
                    )
                }

                // 必須引数欠落 -> 402
                val [missingStatus, missingRes] = postRaw("<First>A</First>")
                assertThat(missingStatus).isEqualTo(500)
                assertThat(missingRes).isEqualTo(ActionResult.Fault(UpnpError.INVALID_ARGS))

                // 重複引数 -> 402
                val [dupStatus, dupRes] = postRaw("<First>A</First><First>B</First><Second>C</Second>")
                assertThat(dupStatus).isEqualTo(500)
                assertThat(dupRes).isEqualTo(ActionResult.Fault(UpnpError.INVALID_ARGS))

                // 順序不正 -> 402
                val [orderStatus, orderRes] = postRaw("<Second>B</Second><First>A</First>")
                assertThat(orderStatus).isEqualTo(500)
                assertThat(orderRes).isEqualTo(ActionResult.Fault(UpnpError.INVALID_ARGS))

                assertThat(handlerCalls.get()).isEqualTo(0)

                // 未知の拡張要素が混ざっていても定義済み IN 引数が正順で揃っていれば成功
                val [okStatus, okRes] = postRaw(
                    "<VendorExtra>x</VendorExtra><First>A</First><Second>B</Second>",
                )
                assertThat(okStatus).isEqualTo(200)
                assertThat(okRes).isEqualTo(ActionResult.Success(mapOf("Joined" to "A:B")))
                assertThat(handlerCalls.get()).isEqualTo(1)
            } finally {
                host.stop()
            }
        }

    @Test
    fun `GENA ControlPointが購読有効期限を管理し手動延長後の期限切れで412拒否と解放およびストリーム終了を行う`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val testTime = TestTimeSource()
            val sidCounter = AtomicInteger(0)
            val callbackBySid = Collections.synchronizedMap(mutableMapOf<String, String>())
            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method != "SUBSCRIBE") {
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    } else {
                        val reqSid = request.headers["SID"]
                        val timeoutHeader = request.headers["TIMEOUT"] ?: "Second-10"
                        if (reqSid == null) {
                            val newSid = "uuid:00000000-0000-0000-0000-00000000060${sidCounter.incrementAndGet()}"
                            callbackBySid[newSid] = GenaCodec.parseCallbackUrls(request.headers["CALLBACK"])!!.first()
                            HttpResponse(
                                version = HttpVersion.HTTP_1_1,
                                statusCode = 200,
                                reasonPhrase = "OK",
                                headers = HttpHeaders.of("SID" to newSid, "TIMEOUT" to timeoutHeader),
                            )
                        } else {
                            HttpResponse(
                                version = HttpVersion.HTTP_1_1,
                                statusCode = 200,
                                reasonPhrase = "OK",
                                headers = HttpHeaders.of("SID" to reqSid, "TIMEOUT" to timeoutHeader),
                            )
                        }
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19224,
                hostResolver = HostResolver.SYSTEM,
                timeSource = testTime,
                expirationCheckInterval = 50.milliseconds,
            )
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )
            val port = fakeServer.start(this)
            try {
                cp.start()
                val service = Service(serviceType, serviceId, "", "", "http://127.0.0.1:$port/event/0")

                // パターン A: 手動 renew で期限延長したのち、延長後の期限切れで NOTIFY が 412 になり解放・終了する
                val subA = cp.subscribe(
                    service = service,
                    requestedTimeout = 10.seconds,
                    autoRenew = false,
                )
                val callbackA = callbackBySid.getValue(subA.subscriptionId)
                val eventsA = mutableListOf<EventMessage>()
                val doneA = CompletableDeferred<Unit>()
                val jobA = launch {
                    subA.events.collect { eventsA.add(it) }
                    doneA.complete(Unit)
                }

                suspend fun sendNotify(
                    callbackUrl: String,
                    sid: String,
                    seq: Long,
                    value: String,
                ): Int =
                    rawClient.request(
                        method = "NOTIFY",
                        url = callbackUrl,
                        headers = HttpHeaders.of(
                            "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                            "NT" to GenaCodec.NT_UPNP_EVENT,
                            "NTS" to GenaCodec.NTS_PROPCHANGE,
                            "SID" to sid,
                            "SEQ" to seq.toString(),
                        ),
                        body = GenaCodec.buildPropertySetXml(mapOf("State" to value))
                            .toByteArray(StandardCharsets.UTF_8),
                    ).statusCode

                assertThat(sendNotify(callbackA, subA.subscriptionId, 0L, "s0")).isEqualTo(200)

                // 6 秒経過後に 20 秒へ手動延長（新期限は t=26s）
                testTime += 6.seconds
                assertThat(subA.renew(requestedTimeout = 20.seconds)).isEqualTo(20.seconds)

                // さらに 10 秒経過（t=16s：初回 10s を過ぎたが延長後 26s 未満なので有効）
                testTime += 10.seconds
                assertThat(sendNotify(callbackA, subA.subscriptionId, 1L, "s1")).isEqualTo(200)

                // さらに 11 秒経過（t=27s：延長後の期限 26s を超過）
                testTime += 11.seconds
                assertThat(sendNotify(callbackA, subA.subscriptionId, 2L, "s2")).isEqualTo(412)
                withTimeout(5.seconds) { doneA.await() }
                jobA.join()
                assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(0)
                assertThat(eventsA.map { it.sequenceNumber }).containsExactly(0L, 1L).inOrder()

                // パターン B: NOTIFY が届かなくても autoRenew=false の期限切れで自動解放・ストリーム終了する
                val subB = cp.subscribe(
                    service = service,
                    requestedTimeout = 5.seconds,
                    autoRenew = false,
                )
                val callbackB = callbackBySid.getValue(subB.subscriptionId)
                assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(1)
                val doneB = CompletableDeferred<Unit>()
                val jobB = launch {
                    subB.events.toList()
                    doneB.complete(Unit)
                }

                testTime += 6.seconds
                withTimeout(5.seconds) { doneB.await() }
                jobB.join()
                assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(0)
                assertThat(sendNotify(callbackB, subB.subscriptionId, 0L, "late")).isEqualTo(412)
            } finally {
                cp.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `GENA 自動更新と手動renewが競合しても手動更新成功後に古い自動更新が取り消される`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val sid = "uuid:00000000-0000-0000-0000-000000000610"
            val autoRenewAtLock = CompletableDeferred<Unit>()
            val allowAutoRenewProceed = CompletableDeferred<Unit>()
            val manualRenewInServer = CompletableDeferred<Unit>()
            val allowManualRenewReply = CompletableDeferred<Unit>()
            val staleAutoRenewSkipped = CompletableDeferred<Unit>()
            val receivedRenewTimeouts = Collections.synchronizedList(mutableListOf<String>())
            val autoRenewHitCount = AtomicInteger(0)

            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method != "SUBSCRIBE") {
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    } else {
                        val reqSid = request.headers["SID"]
                        if (reqSid == null) {
                            // 初回は Second-1 を返し、自動更新がすぐ待機位置へ到達するようにする
                            HttpResponse(
                                version = HttpVersion.HTTP_1_1,
                                statusCode = 200,
                                reasonPhrase = "OK",
                                headers = HttpHeaders.of("SID" to sid, "TIMEOUT" to "Second-1"),
                            )
                        } else {
                            val reqTimeout = request.headers["TIMEOUT"].orEmpty()
                            receivedRenewTimeouts.add(reqTimeout)
                            if (reqTimeout == "Second-10") {
                                manualRenewInServer.complete(Unit)
                                allowManualRenewReply.await()
                            }
                            HttpResponse(
                                version = HttpVersion.HTTP_1_1,
                                statusCode = 200,
                                reasonPhrase = "OK",
                                headers = HttpHeaders.of("SID" to sid, "TIMEOUT" to reqTimeout),
                            )
                        }
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19225,
                hostResolver = HostResolver.SYSTEM,
                onBeforeAutoRenewLock = {
                    if (autoRenewHitCount.incrementAndGet() == 1) {
                        autoRenewAtLock.complete(Unit)
                        allowAutoRenewProceed.await()
                    }
                },
                onAutoRenewSkippedStaleGeneration = {
                    staleAutoRenewSkipped.complete(Unit)
                },
            )
            val port = fakeServer.start(this)
            try {
                cp.start()
                val service = Service(serviceType, serviceId, "", "", "http://127.0.0.1:$port/event/0")
                val sub = cp.subscribe(
                    service = service,
                    requestedTimeout = 60.seconds,
                    autoRenew = true,
                )

                // 1) 自動更新が古い requestedTimeout=60s / generation=0 を読み取った直後で停止
                withTimeout(5.seconds) { autoRenewAtLock.await() }

                // 2) 手動 renew(10s) が先に renewMutex を獲得し、サーバー応答待ちに入る
                val manualJob = launch {
                    val actual = sub.renew(requestedTimeout = 10.seconds)
                    assertThat(actual).isEqualTo(10.seconds)
                }
                withTimeout(5.seconds) { manualRenewInServer.await() }

                // 3) 保留していた自動更新を解放し、renewMutex 待ちへ進めたあと手動 renew を完了させる
                allowAutoRenewProceed.complete(Unit)
                delay(50.milliseconds)
                allowManualRenewReply.complete(Unit)
                withTimeout(5.seconds) { manualJob.join() }

                // 4) 自動更新が renewMutex 取得後に古い世代を検出して取り消したことを同期確認
                withTimeout(5.seconds) { staleAutoRenewSkipped.await() }
                assertThat(receivedRenewTimeouts).containsExactly("Second-10")
                assertThat(sub.timeout).isEqualTo(10.seconds)

                sub.unsubscribe()
            } finally {
                allowAutoRenewProceed.complete(Unit)
                allowManualRenewReply.complete(Unit)
                cp.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `GENA コールバックサーバー起動直後のキャンセルで未登録サーバーが確実に停止し固定ポートを再利用できる`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val fixedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
            val callbackStarted = CompletableDeferred<Int>()
            val holdAfterStart = CompletableDeferred<Unit>()
            val firstAttempt = AtomicInteger(0)
            val sid = "uuid:00000000-0000-0000-0000-000000000620"

            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method == "SUBSCRIBE") {
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("SID" to sid, "TIMEOUT" to "Second-300"),
                        )
                    } else {
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                    eventCallbackPort = fixedPort,
                ),
                multicastPort = 19226,
                hostResolver = HostResolver.SYSTEM,
                onAfterCallbackServerStarted = { boundPort ->
                    if (firstAttempt.incrementAndGet() == 1) {
                        callbackStarted.complete(boundPort)
                        holdAfterStart.await()
                    }
                },
            )
            val port = fakeServer.start(this)
            try {
                cp.start()
                val service = Service(serviceType, serviceId, "", "", "http://127.0.0.1:$port/event/0")

                var caughtError: Throwable? = null
                val subscribeJob = launch {
                    try {
                        cp.subscribe(service = service, autoRenew = false)
                    } catch (e: CancellationException) {
                        caughtError = e
                        throw e
                    }
                }

                // server.start(cpScope) 成功直後・登録完了前で確実にキャンセルする
                val startedPort = withTimeout(5.seconds) { callbackStarted.await() }
                assertThat(startedPort).isEqualTo(fixedPort)
                subscribeJob.cancelAndJoin()
                assertThat(caughtError).isInstanceOf(CancellationException::class.java)

                // 未管理サーバーが残っておらず、固定ポートが即座に再利用できること
                ServerSocket().use { probe ->
                    probe.reuseAddress = true
                    probe.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), fixedPort))
                }

                // 同じ ControlPoint の次回購読でも同じ固定ポートで正常に確立できること
                val secondSub = cp.subscribe(service = service, autoRenew = false)
                assertThat(secondSub.subscriptionId).isEqualTo(sid)
                secondSub.unsubscribe()
            } finally {
                holdAfterStart.complete(Unit)
                cp.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `GENA 期限前開始の更新が旧期限をまたいで成功した場合に定期チェックで破棄されず更新が完了する`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val testTime = TestTimeSource()
            val sid = "uuid:00000000-0000-0000-0000-000000000630"
            val callbackRef = AtomicReference<String?>(null)
            val renewReceived = CompletableDeferred<Unit>()
            val allowRenewReply = CompletableDeferred<Unit>()
            val sweepAfterExpiry = AtomicReference<CompletableDeferred<Unit>?>(null)

            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method != "SUBSCRIBE") {
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    } else if (request.headers["SID"] == null) {
                        callbackRef.set(GenaCodec.parseCallbackUrls(request.headers["CALLBACK"])!!.first())
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("SID" to sid, "TIMEOUT" to "Second-10"),
                        )
                    } else {
                        renewReceived.complete(Unit)
                        allowRenewReply.await()
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("SID" to sid, "TIMEOUT" to "Second-20"),
                        )
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19227,
                hostResolver = HostResolver.SYSTEM,
                timeSource = testTime,
                expirationCheckInterval = 20.milliseconds,
                onAfterExpirationSweep = {
                    sweepAfterExpiry.get()?.complete(Unit)
                },
            )
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )
            val port = fakeServer.start(this)
            try {
                cp.start()
                val service = Service(serviceType, serviceId, "", "", "http://127.0.0.1:$port/event/0")
                val sub = cp.subscribe(
                    service = service,
                    requestedTimeout = 10.seconds,
                    autoRenew = false,
                )

                // 9 秒経過（期限内）で renew(20s) を開始し、サーバー側で応答を保留する
                testTime += 9.seconds
                val renewResult = CompletableDeferred<Duration>()
                val renewJob = launch {
                    renewResult.complete(sub.renew(requestedTimeout = 20.seconds))
                }
                withTimeout(5.seconds) { renewReceived.await() }

                // さらに 2 秒進めて旧期限（10s）を超過させ、定期チェックを確実に 1 回以上走らせる
                testTime += 2.seconds
                val sweepDone = CompletableDeferred<Unit>()
                sweepAfterExpiry.set(sweepDone)
                withTimeout(5.seconds) { sweepDone.await() }
                assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(1)

                // 更新成功の 200 OK を解放すると購読が継続され、後続の NOTIFY も 200 で受理される
                allowRenewReply.complete(Unit)
                assertThat(withTimeout(5.seconds) { renewResult.await() }).isEqualTo(20.seconds)
                renewJob.join()
                assertThat(sub.timeout).isEqualTo(20.seconds)
                assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(1)

                val notifyRes = rawClient.request(
                    method = "NOTIFY",
                    url = callbackRef.get()!!,
                    headers = HttpHeaders.of(
                        "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                        "NT" to GenaCodec.NT_UPNP_EVENT,
                        "NTS" to GenaCodec.NTS_PROPCHANGE,
                        "SID" to sid,
                        "SEQ" to "0",
                    ),
                    body = GenaCodec.buildPropertySetXml(mapOf("AfterRenew" to "ok"))
                        .toByteArray(StandardCharsets.UTF_8),
                )
                assertThat(notifyRes.statusCode).isEqualTo(200)
                val event = withTimeout(5.seconds) { sub.events.first() }
                assertThat(event["AfterRenew"]).isEqualTo("ok")
                sub.unsubscribe()
            } finally {
                allowRenewReply.complete(Unit)
                cp.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `GENA 旧期限をまたいで更新が拒否またはタイムアウトすると購読が解放されストリームも終了する`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val testTime = TestTimeSource()
            val sidCounter = AtomicInteger(0)
            val callbackBySid = Collections.synchronizedMap(mutableMapOf<String, String>())
            val rejectRenewReceived = CompletableDeferred<Unit>()
            val allowRejectReply = CompletableDeferred<Unit>()
            val timeoutRenewReceived = CompletableDeferred<Unit>()
            val releaseTimeoutHandler = CompletableDeferred<Unit>()

            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method != "SUBSCRIBE") {
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    } else if (request.headers["SID"] == null) {
                        val newSid = "uuid:00000000-0000-0000-0000-00000000064${sidCounter.incrementAndGet()}"
                        callbackBySid[newSid] = GenaCodec.parseCallbackUrls(request.headers["CALLBACK"])!!.first()
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("SID" to newSid, "TIMEOUT" to "Second-10"),
                        )
                    } else if (request.target == "/event/reject") {
                        rejectRenewReceived.complete(Unit)
                        allowRejectReply.await()
                        HttpServer.simpleErrorResponse(412, "Precondition Failed")
                    } else {
                        timeoutRenewReceived.complete(Unit)
                        releaseTimeoutHandler.await()
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                    httpReadTimeout = 300.milliseconds,
                    httpTotalTimeout = 300.milliseconds,
                ),
                multicastPort = 19228,
                hostResolver = HostResolver.SYSTEM,
                timeSource = testTime,
                expirationCheckInterval = 50.milliseconds,
            )
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )
            val port = fakeServer.start(this)
            try {
                cp.start()
                // 1) 旧期限をまたいで 412 拒否されるケース
                val rejectService = Service(serviceType, serviceId, "", "", "http://127.0.0.1:$port/event/reject")
                val subReject = cp.subscribe(rejectService, requestedTimeout = 10.seconds, autoRenew = false)
                val rejectStreamDone = CompletableDeferred<Unit>()
                val rejectCollector = launch {
                    subReject.events.toList()
                    rejectStreamDone.complete(Unit)
                }

                testTime += 9.seconds
                val rejectError = CompletableDeferred<Throwable?>()
                val rejectJob = launch {
                    rejectError.complete(runCatching { subReject.renew(20.seconds) }.exceptionOrNull())
                }
                withTimeout(5.seconds) { rejectRenewReceived.await() }
                testTime += 2.seconds
                allowRejectReply.complete(Unit)

                assertThat(withTimeout(5.seconds) { rejectError.await() }).isInstanceOf(IOException::class.java)
                rejectJob.join()
                withTimeout(5.seconds) { rejectStreamDone.await() }
                rejectCollector.join()
                assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(0)

                val postRejectNotify = rawClient.request(
                    method = "NOTIFY",
                    url = callbackBySid.getValue(subReject.subscriptionId),
                    headers = HttpHeaders.of(
                        "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                        "NT" to GenaCodec.NT_UPNP_EVENT,
                        "NTS" to GenaCodec.NTS_PROPCHANGE,
                        "SID" to subReject.subscriptionId,
                        "SEQ" to "0",
                    ),
                    body = GenaCodec.buildPropertySetXml(mapOf("X" to "1"))
                        .toByteArray(StandardCharsets.UTF_8),
                )
                assertThat(postRejectNotify.statusCode).isEqualTo(412)

                // 2) 旧期限をまたいでタイムアウト（IOException）するケース
                val timeoutService = Service(serviceType, serviceId, "", "", "http://127.0.0.1:$port/event/timeout")
                val subTimeout = cp.subscribe(timeoutService, requestedTimeout = 10.seconds, autoRenew = false)
                val timeoutStreamDone = CompletableDeferred<Unit>()
                val timeoutCollector = launch {
                    subTimeout.events.toList()
                    timeoutStreamDone.complete(Unit)
                }

                testTime += 9.seconds
                val timeoutError = CompletableDeferred<Throwable?>()
                val timeoutJob = launch {
                    timeoutError.complete(runCatching { subTimeout.renew(20.seconds) }.exceptionOrNull())
                }
                withTimeout(5.seconds) { timeoutRenewReceived.await() }
                testTime += 2.seconds

                assertThat(withTimeout(5.seconds) { timeoutError.await() }).isInstanceOf(IOException::class.java)
                timeoutJob.join()
                withTimeout(5.seconds) { timeoutStreamDone.await() }
                timeoutCollector.join()
                assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(0)
            } finally {
                allowRejectReply.complete(Unit)
                releaseTimeoutHandler.complete(Unit)
                cp.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `GENA 更新中に旧期限を超えてNOTIFYが到着しても更新成功なら200受理され更新失敗なら412拒否される`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val testTime = TestTimeSource()
            val sidCounter = AtomicInteger(0)
            val callbackBySid = Collections.synchronizedMap(mutableMapOf<String, String>())
            val renewReceivedRef = AtomicReference<CompletableDeferred<Unit>?>(null)
            val allowRenewReplyRef = AtomicReference<CompletableDeferred<Int>?>(null)
            val notifyWaitingRef = AtomicReference<CompletableDeferred<Unit>?>(null)

            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method != "SUBSCRIBE") {
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    } else if (request.headers["SID"] == null) {
                        val newSid = "uuid:00000000-0000-0000-0000-00000000065${sidCounter.incrementAndGet()}"
                        callbackBySid[newSid] = GenaCodec.parseCallbackUrls(request.headers["CALLBACK"])!!.first()
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("SID" to newSid, "TIMEOUT" to "Second-10"),
                        )
                    } else {
                        renewReceivedRef.get()?.complete(Unit)
                        val status = allowRenewReplyRef.get()?.await() ?: 200
                        if (status == 200) {
                            HttpResponse(
                                version = HttpVersion.HTTP_1_1,
                                statusCode = 200,
                                reasonPhrase = "OK",
                                headers = HttpHeaders.of(
                                    "SID" to request.headers["SID"].orEmpty(),
                                    "TIMEOUT" to "Second-20",
                                ),
                            )
                        } else {
                            HttpServer.simpleErrorResponse(status, "Precondition Failed")
                        }
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19229,
                hostResolver = HostResolver.SYSTEM,
                timeSource = testTime,
                expirationCheckInterval = 50.milliseconds,
                onNotifyWaitingForRenew = {
                    notifyWaitingRef.get()?.complete(Unit)
                },
            )
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )
            val port = fakeServer.start(this)
            try {
                cp.start()
                val service = Service(serviceType, serviceId, "", "", "http://127.0.0.1:$port/event/0")

                // ケース 1: 更新進行中に旧期限を超えて NOTIFY が到着し、その後に更新が 200 で成功 -> NOTIFY も 200 受理
                val subOk = cp.subscribe(service, requestedTimeout = 10.seconds, autoRenew = false)
                val okRenewReceived = CompletableDeferred<Unit>()
                val okAllowReply = CompletableDeferred<Int>()
                val okNotifyWaiting = CompletableDeferred<Unit>()
                renewReceivedRef.set(okRenewReceived)
                allowRenewReplyRef.set(okAllowReply)
                notifyWaitingRef.set(okNotifyWaiting)

                testTime += 9.seconds
                val okRenewJob = launch {
                    assertThat(subOk.renew(20.seconds)).isEqualTo(20.seconds)
                }
                withTimeout(5.seconds) { okRenewReceived.await() }
                testTime += 2.seconds

                val okNotifyStatus = CompletableDeferred<Int>()
                val okNotifyJob = launch {
                    val res = rawClient.request(
                        method = "NOTIFY",
                        url = callbackBySid.getValue(subOk.subscriptionId),
                        headers = HttpHeaders.of(
                            "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                            "NT" to GenaCodec.NT_UPNP_EVENT,
                            "NTS" to GenaCodec.NTS_PROPCHANGE,
                            "SID" to subOk.subscriptionId,
                            "SEQ" to "0",
                        ),
                        body = GenaCodec.buildPropertySetXml(mapOf("DuringRenew" to "delivered"))
                            .toByteArray(StandardCharsets.UTF_8),
                    )
                    okNotifyStatus.complete(res.statusCode)
                }
                // NOTIFY が更新確定待ちに入ったことを確認してから更新成功を返す
                withTimeout(5.seconds) { okNotifyWaiting.await() }
                okAllowReply.complete(200)

                assertThat(withTimeout(5.seconds) { okNotifyStatus.await() }).isEqualTo(200)
                okRenewJob.join()
                okNotifyJob.join()
                val delivered = withTimeout(5.seconds) { subOk.events.first() }
                assertThat(delivered["DuringRenew"]).isEqualTo("delivered")
                subOk.unsubscribe()

                // ケース 2: 更新進行中に旧期限を超えて NOTIFY が到着し、その後に更新が 412 で失敗 -> NOTIFY も 412 拒否
                val subFail = cp.subscribe(service, requestedTimeout = 10.seconds, autoRenew = false)
                val failRenewReceived = CompletableDeferred<Unit>()
                val failAllowReply = CompletableDeferred<Int>()
                val failNotifyWaiting = CompletableDeferred<Unit>()
                renewReceivedRef.set(failRenewReceived)
                allowRenewReplyRef.set(failAllowReply)
                notifyWaitingRef.set(failNotifyWaiting)

                testTime += 9.seconds
                val failRenewError = CompletableDeferred<Throwable?>()
                val failRenewJob = launch {
                    failRenewError.complete(runCatching { subFail.renew(20.seconds) }.exceptionOrNull())
                }
                withTimeout(5.seconds) { failRenewReceived.await() }
                testTime += 2.seconds

                val failNotifyStatus = CompletableDeferred<Int>()
                val failNotifyJob = launch {
                    val res = rawClient.request(
                        method = "NOTIFY",
                        url = callbackBySid.getValue(subFail.subscriptionId),
                        headers = HttpHeaders.of(
                            "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                            "NT" to GenaCodec.NT_UPNP_EVENT,
                            "NTS" to GenaCodec.NTS_PROPCHANGE,
                            "SID" to subFail.subscriptionId,
                            "SEQ" to "0",
                        ),
                        body = GenaCodec.buildPropertySetXml(mapOf("DuringRenew" to "rejected"))
                            .toByteArray(StandardCharsets.UTF_8),
                    )
                    failNotifyStatus.complete(res.statusCode)
                }
                withTimeout(5.seconds) { failNotifyWaiting.await() }
                failAllowReply.complete(412)

                assertThat(withTimeout(5.seconds) { failRenewError.await() }).isInstanceOf(IOException::class.java)
                assertThat(withTimeout(5.seconds) { failNotifyStatus.await() }).isEqualTo(412)
                failRenewJob.join()
                failNotifyJob.join()
                assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(0)
            } finally {
                allowRenewReplyRef.get()?.complete(412)
                cp.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `GENA 更新中に明示的なunsubscribe・stop・closeが呼ばれても遅延した更新成功応答で購読が復活しない`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val sidCounter = AtomicInteger(0)
            val callbackBySid = Collections.synchronizedMap(mutableMapOf<String, String>())
            val renewReceivedRef = AtomicReference<CompletableDeferred<Unit>?>(null)
            val allowRenewReplyRef = AtomicReference<CompletableDeferred<Unit>?>(null)

            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method != "SUBSCRIBE") {
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    } else if (request.headers["SID"] == null) {
                        val newSid = "uuid:00000000-0000-0000-0000-00000000066${sidCounter.incrementAndGet()}"
                        callbackBySid[newSid] = GenaCodec.parseCallbackUrls(request.headers["CALLBACK"])!!.first()
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("SID" to newSid, "TIMEOUT" to "Second-10"),
                        )
                    } else {
                        renewReceivedRef.get()?.complete(Unit)
                        allowRenewReplyRef.get()?.await()
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of(
                                "SID" to request.headers["SID"].orEmpty(),
                                "TIMEOUT" to "Second-30",
                            ),
                        )
                    }
                },
            )
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )
            val port = fakeServer.start(this)
            val service = Service(serviceType, serviceId, "", "", "http://127.0.0.1:$port/event/0")

            // 1) unsubscribe 後に遅延した 200 OK が届いても復活しない
            val cp1 = DefaultControlPoint(
                config = ControlPointConfig(interfaces = listOf(loopback), allowLoopback = true),
                multicastPort = 19230,
                hostResolver = HostResolver.SYSTEM,
            )
            try {
                cp1.start()
                val sub = cp1.subscribe(service, requestedTimeout = 10.seconds, autoRenew = false)
                val received = CompletableDeferred<Unit>()
                val allowReply = CompletableDeferred<Unit>()
                renewReceivedRef.set(received)
                allowRenewReplyRef.set(allowReply)

                val renewError = CompletableDeferred<Throwable?>()
                val renewJob = launch {
                    renewError.complete(runCatching { sub.renew(30.seconds) }.exceptionOrNull())
                }
                withTimeout(5.seconds) { received.await() }

                sub.unsubscribe()
                allowReply.complete(Unit)
                assertThat(withTimeout(5.seconds) { renewError.await() })
                    .isInstanceOf(IllegalStateException::class.java)
                renewJob.join()
                assertThat(cp1.activeSubscriptionCountForTest()).isEqualTo(0)

                val notifyAfterUnsub = rawClient.request(
                    method = "NOTIFY",
                    url = callbackBySid.getValue(sub.subscriptionId),
                    headers = HttpHeaders.of(
                        "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                        "NT" to GenaCodec.NT_UPNP_EVENT,
                        "NTS" to GenaCodec.NTS_PROPCHANGE,
                        "SID" to sub.subscriptionId,
                        "SEQ" to "0",
                    ),
                    body = GenaCodec.buildPropertySetXml(mapOf("X" to "1"))
                        .toByteArray(StandardCharsets.UTF_8),
                )
                assertThat(notifyAfterUnsub.statusCode).isEqualTo(412)
            } finally {
                allowRenewReplyRef.get()?.complete(Unit)
                cp1.stop()
            }

            // 2) stop() 後に遅延した 200 OK が届いても復活しない
            val cp2 = DefaultControlPoint(
                config = ControlPointConfig(interfaces = listOf(loopback), allowLoopback = true),
                multicastPort = 19231,
                hostResolver = HostResolver.SYSTEM,
            )
            try {
                cp2.start()
                val sub = cp2.subscribe(service, requestedTimeout = 10.seconds, autoRenew = false)
                val received = CompletableDeferred<Unit>()
                val allowReply = CompletableDeferred<Unit>()
                renewReceivedRef.set(received)
                allowRenewReplyRef.set(allowReply)

                val renewError = CompletableDeferred<Throwable?>()
                val renewJob = launch {
                    renewError.complete(runCatching { sub.renew(30.seconds) }.exceptionOrNull())
                }
                withTimeout(5.seconds) { received.await() }

                cp2.stop()
                allowReply.complete(Unit)
                assertThat(withTimeout(5.seconds) { renewError.await() })
                    .isInstanceOf(IllegalStateException::class.java)
                renewJob.join()
                assertThat(cp2.activeSubscriptionCountForTest()).isEqualTo(0)
            } finally {
                allowRenewReplyRef.get()?.complete(Unit)
                cp2.stop()
            }

            // 3) close() 後に遅延した 200 OK が届いても復活しない
            val cp3 = DefaultControlPoint(
                config = ControlPointConfig(interfaces = listOf(loopback), allowLoopback = true),
                multicastPort = 19232,
                hostResolver = HostResolver.SYSTEM,
            )
            try {
                cp3.start()
                val sub = cp3.subscribe(service, requestedTimeout = 10.seconds, autoRenew = false)
                val received = CompletableDeferred<Unit>()
                val allowReply = CompletableDeferred<Unit>()
                renewReceivedRef.set(received)
                allowRenewReplyRef.set(allowReply)

                val renewError = CompletableDeferred<Throwable?>()
                val renewJob = launch {
                    renewError.complete(runCatching { sub.renew(30.seconds) }.exceptionOrNull())
                }
                withTimeout(5.seconds) { received.await() }

                cp3.close()
                allowReply.complete(Unit)
                assertThat(withTimeout(5.seconds) { renewError.await() })
                    .isInstanceOf(IllegalStateException::class.java)
                renewJob.join()
                assertThat(cp3.activeSubscriptionCountForTest()).isEqualTo(0)
            } finally {
                allowRenewReplyRef.get()?.complete(Unit)
                cp3.close()
                fakeServer.stop()
            }
        }

    @Test
    fun `GENA 有効期限内の手動更新で412受信時は即時終了し5xxやタイムアウト時は購読を維持する`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val testTime = TestTimeSource()
            val sidCounter = AtomicInteger(0)
            val callbackBySid = Collections.synchronizedMap(mutableMapOf<String, String>())
            val transientAttempt = AtomicInteger(0)
            val releaseTimeoutHandler = CompletableDeferred<Unit>()

            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method != "SUBSCRIBE") {
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    } else if (request.headers["SID"] == null) {
                        val newSid = "uuid:00000000-0000-0000-0000-00000000067${sidCounter.incrementAndGet()}"
                        callbackBySid[newSid] = GenaCodec.parseCallbackUrls(request.headers["CALLBACK"])!!.first()
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("SID" to newSid, "TIMEOUT" to "Second-10"),
                        )
                    } else if (request.target == "/event/reject412") {
                        HttpServer.simpleErrorResponse(412, "Precondition Failed")
                    } else {
                        when (transientAttempt.incrementAndGet()) {
                            1 -> HttpServer.simpleErrorResponse(503, "Service Unavailable")

                            2 -> {
                                releaseTimeoutHandler.await()
                                HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                            }

                            else -> HttpResponse(
                                version = HttpVersion.HTTP_1_1,
                                statusCode = 200,
                                reasonPhrase = "OK",
                                headers = HttpHeaders.of(
                                    "SID" to request.headers["SID"].orEmpty(),
                                    "TIMEOUT" to "Second-20",
                                ),
                            )
                        }
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                    httpReadTimeout = 300.milliseconds,
                    httpTotalTimeout = 300.milliseconds,
                ),
                multicastPort = 19233,
                hostResolver = HostResolver.SYSTEM,
                timeSource = testTime,
                expirationCheckInterval = 50.milliseconds,
            )
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 5.seconds,
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )
            val port = fakeServer.start(this)
            try {
                cp.start()

                suspend fun sendNotify(
                    sid: String,
                    seq: Long,
                    value: String,
                ): Int =
                    rawClient.request(
                        method = "NOTIFY",
                        url = callbackBySid.getValue(sid),
                        headers = HttpHeaders.of(
                            "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                            "NT" to GenaCodec.NT_UPNP_EVENT,
                            "NTS" to GenaCodec.NTS_PROPCHANGE,
                            "SID" to sid,
                            "SEQ" to seq.toString(),
                        ),
                        body = GenaCodec.buildPropertySetXml(mapOf("State" to value))
                            .toByteArray(StandardCharsets.UTF_8),
                    ).statusCode

                // 1) 有効期限内（9s / 10s）の手動 renew が 412 で拒否された場合は即時終了・解放される
                val rejectService = Service(serviceType, serviceId, "", "", "http://127.0.0.1:$port/event/reject412")
                val sub412 = cp.subscribe(rejectService, requestedTimeout = 10.seconds, autoRenew = false)
                val streamDone412 = CompletableDeferred<Unit>()
                val collector412 = launch {
                    sub412.events.toList()
                    streamDone412.complete(Unit)
                }

                testTime += 9.seconds
                val error412 = runCatching { sub412.renew(20.seconds) }.exceptionOrNull()
                assertThat(error412).isInstanceOf(IOException::class.java)
                withTimeout(5.seconds) { streamDone412.await() }
                collector412.join()
                assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(0)
                assertThat(sendNotify(sub412.subscriptionId, 0L, "after412")).isEqualTo(412)

                // 2) 有効期限内の手動 renew が 503 やタイムアウトで失敗した場合は購読が維持され再試行できる
                val transientService = Service(
                    serviceType,
                    serviceId,
                    "",
                    "",
                    "http://127.0.0.1:$port/event/transient",
                )
                val subTransient = cp.subscribe(transientService, requestedTimeout = 10.seconds, autoRenew = false)
                testTime += 5.seconds

                val error503 = runCatching { subTransient.renew(20.seconds) }.exceptionOrNull()
                assertThat(error503).isInstanceOf(IOException::class.java)
                assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(1)
                assertThat(sendNotify(subTransient.subscriptionId, 0L, "after503")).isEqualTo(200)

                val errorTimeout = runCatching { subTransient.renew(20.seconds) }.exceptionOrNull()
                assertThat(errorTimeout).isInstanceOf(IOException::class.java)
                assertThat(cp.activeSubscriptionCountForTest()).isEqualTo(1)
                assertThat(sendNotify(subTransient.subscriptionId, 1L, "afterTimeout")).isEqualTo(200)

                // リトライした手動 renew が成功し、購読を継続できること
                assertThat(subTransient.renew(20.seconds)).isEqualTo(20.seconds)
                val received = mutableListOf<EventMessage>()
                val gotTwo = CompletableDeferred<Unit>()
                val collectorTransient = launch {
                    subTransient.events.collect { event ->
                        received.add(event)
                        if (received.size == 2) {
                            gotTwo.complete(Unit)
                        }
                    }
                }
                withTimeout(5.seconds) { gotTwo.await() }
                collectorTransient.cancel()
                assertThat(received.map { it["State"] }).containsExactly("after503", "afterTimeout").inOrder()
                subTransient.unsubscribe()
            } finally {
                releaseTimeoutHandler.complete(Unit)
                cp.stop()
                fakeServer.stop()
            }
        }

    @Test
    fun `GENA NTおよびNTSヘッダの大文字小文字揺れを含むSUBSCRIBEとNOTIFYを受理できる`(): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val rawClient = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 2.seconds,
                readTimeout = 2.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 0,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                userAgent = "Test/1.0",
            )

            // 1) DeviceHost 側: NT の大文字小文字が揺れた SUBSCRIBE（NT: UPnP:event）を受理する
            val host = DefaultDeviceHost(
                device = sampleDeviceDefinition(udn = "uuid:00000000-0000-0000-0000-000000000801"),
                config = DeviceHostConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                    advertisementMaxAge = 1800.seconds,
                ),
                multicastPort = 19231,
            )
            // 2) ControlPoint 側: NT / NTS の大文字小文字が揺れた NOTIFY を受信して EventMessage に配送する
            val sid = "uuid:00000000-0000-0000-0000-000000000802"
            val capturedCallback = CompletableDeferred<String>()
            val fakeServer = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 Fake/1.0",
                readTimeout = 5.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 16 * 1024,
                maxBodyBytes = 64 * 1024,
                maxConcurrentConnections = 8,
                allowedMethods = setOf("SUBSCRIBE", "UNSUBSCRIBE"),
                handler = { request ->
                    if (request.method == "SUBSCRIBE") {
                        val cb = GenaCodec.parseCallbackUrls(request.headers["CALLBACK"])?.firstOrNull()
                        if (cb != null) {
                            capturedCallback.complete(cb)
                        }
                        HttpResponse(
                            version = HttpVersion.HTTP_1_1,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("SID" to sid, "TIMEOUT" to "Second-60"),
                        )
                    } else {
                        HttpResponse(HttpVersion.HTTP_1_1, 200, "OK", HttpHeaders.EMPTY)
                    }
                },
            )
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19232,
                hostResolver = HostResolver.SYSTEM,
            )

            val fakePort = fakeServer.start(this)
            try {
                host.start()
                val hostPort = host.endpoints.value.first().port
                val subscribeResponse = rawClient.request(
                    method = "SUBSCRIBE",
                    url = "http://127.0.0.1:$hostPort/event/0",
                    headers = HttpHeaders.of(
                        "CALLBACK" to "<http://127.0.0.1:$fakePort/noop>",
                        "NT" to "UPnP:Event",
                        "TIMEOUT" to "Second-60",
                    ),
                )
                assertThat(subscribeResponse.statusCode).isEqualTo(200)
                val grantedSid = subscribeResponse.headers["SID"]
                assertThat(grantedSid).isNotEmpty()
                assertThat(host.subscriptionCount.value).isEqualTo(1)
                rawClient.request(
                    method = "UNSUBSCRIBE",
                    url = "http://127.0.0.1:$hostPort/event/0",
                    headers = HttpHeaders.of("SID" to grantedSid!!),
                )

                cp.start()
                val sub = cp.subscribe(
                    service = Service(
                        serviceType = serviceType,
                        serviceId = serviceId,
                        scpdUrl = "",
                        controlUrl = "",
                        eventSubUrl = "http://127.0.0.1:$fakePort/event",
                    ),
                    requestedTimeout = 60.seconds,
                    autoRenew = false,
                )
                val callbackUrl = withTimeout(5.seconds) { capturedCallback.await() }
                val notifyBody = GenaCodec
                    .buildPropertySetXml(mapOf("LastMessage" to "mixed-case"))
                    .toByteArray(StandardCharsets.UTF_8)
                val notifyResponse = rawClient.request(
                    method = "NOTIFY",
                    url = callbackUrl,
                    headers = HttpHeaders.of(
                        "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                        "NT" to "UPnP:Event",
                        "NTS" to "UPnP:PropChange",
                        "SID" to sid,
                        "SEQ" to "0",
                    ),
                    body = notifyBody,
                )
                assertThat(notifyResponse.statusCode).isEqualTo(200)
                val event = withTimeout(5.seconds) { sub.events.first() }
                assertThat(event.sequenceNumber).isEqualTo(0L)
                assertThat(event["LastMessage"]).isEqualTo("mixed-case")
                sub.unsubscribe()
            } finally {
                cp.stop()
                host.stop()
                fakeServer.stop()
            }
        }
}
