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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.internal.http.HttpHeaders
import net.mm2d.mmupnp.internal.http.HttpRequest
import net.mm2d.mmupnp.internal.http.HttpResponse
import net.mm2d.mmupnp.internal.http.HttpServer
import net.mm2d.mmupnp.internal.http.HttpVersion
import net.mm2d.mmupnp.internal.net.HostResolver
import net.mm2d.mmupnp.internal.net.NetworkInterfaceInfo
import net.mm2d.mmupnp.internal.net.NetworkInterfaces
import net.mm2d.mmupnp.internal.ssdp.SsdpMessage
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource

@Suppress("NonAsciiCharacters")
class ControlPointFetchDeviceTest {
    @Test
    fun `fetchDevice 未起動状態でデフォルト引数によりDDDのみ取得しdevicesやeventsを変更しない`() =
        runBlocking {
            val scpdRequests = AtomicInteger(0)
            val server = createTestServer { request ->
                when (request.target) {
                    "/device.xml" -> xmlResponse(SAMPLE_DDD_XML)

                    "/scpd/content.xml" -> {
                        scpdRequests.incrementAndGet()
                        xmlResponse(SAMPLE_SCPD_XML)
                    }

                    else -> notFoundResponse()
                }
            }
            server.start(this)
            val cp = ControlPoint(ControlPointConfig(allowLoopback = true))
            val events = mutableListOf<DiscoveryEvent>()
            val collector = launch {
                cp.events.collect { events.add(it) }
            }
            try {
                val location = "http://127.0.0.1:${server.localPort}/device.xml"
                val device = cp.fetchDevice("  $location  ")

                assertThat(device.udn).isEqualTo(ROOT_UDN)
                assertThat(device.friendlyName).isEqualTo("Cached Media Server")
                assertThat(device.location).isEqualTo(location)
                assertThat(device.services).hasSize(1)
                val service = device.services.single()
                assertThat(service.serviceId).isEqualTo("urn:upnp-org:serviceId:ContentDirectory")
                assertThat(service.controlUrl).isEqualTo("http://127.0.0.1:${server.localPort}/control/content")
                assertThat(service.description).isNull()
                assertThat(scpdRequests.get()).isEqualTo(0)
                assertThat(cp.isRunning.value).isFalse()
                assertThat(cp.devices.value).isEmpty()
                assertThat(events).isEmpty()
            } finally {
                collector.cancel()
                cp.close()
                server.stop()
            }
        }

    @Test
    fun `fetchDevice fetchServiceDescriptionsがtrueのとき埋め込みデバイス含むSCPD取得とinvokeActionができる`() =
        runBlocking {
            val server = createTestServer { request ->
                when (request.target) {
                    "/device.xml" -> xmlResponse(EMBEDDED_DDD_XML)
                    "/scpd/content.xml" -> xmlResponse(SAMPLE_SCPD_XML)
                    "/scpd/embedded.xml" -> xmlResponse(EMBEDDED_SCPD_XML)
                    "/control/content" -> xmlResponse(BROWSE_SOAP_RESPONSE_XML)
                    else -> notFoundResponse()
                }
            }
            server.start(this)
            val cp = ControlPoint(ControlPointConfig(allowLoopback = true))
            try {
                val location = "http://127.0.0.1:${server.localPort}/device.xml"
                val device = cp.fetchDevice(
                    location = location,
                    fetchServiceDescriptions = true,
                )

                val rootService = device.findServiceById("urn:upnp-org:serviceId:ContentDirectory")
                assertThat(rootService).isNotNull()
                assertThat(rootService?.description).isNotNull()
                assertThat(rootService?.findAction("Browse")).isNotNull()

                val embedded = device.findDeviceByUdn(EMBEDDED_UDN)
                assertThat(embedded).isNotNull()
                val embeddedService = embedded?.findServiceById("urn:upnp-org:serviceId:Helper")
                assertThat(embeddedService?.description).isNotNull()
                assertThat(embeddedService?.findAction("Ping")).isNotNull()

                val actionResult = cp.invokeAction(
                    service = rootService!!,
                    actionName = "Browse",
                    arguments = mapOf("ObjectID" to "0"),
                )
                assertThat(actionResult).isInstanceOf(ActionResult.Success::class.java)
                val success = actionResult as ActionResult.Success
                assertThat(success.arguments["Result"]).isEqualTo("ok")
            } finally {
                cp.close()
                server.stop()
            }
        }

    @Test
    fun `fetchDevice 一部サービスのSCPD取得失敗時は該当サービスのdescriptionのみnullで成功する`() =
        verifyPartialFailure(xmlResponse(SAMPLE_SCPD_XML), notFoundResponse())

    @Test
    fun `fetchDevice HTTP 200で空のSCPDとHTMLが返るとHTMLのサービスだけdescriptionがnullになる`() =
        verifyPartialFailure(
            xmlResponse("""<s:scpd xmlns:s="urn:schemas-upnp-org:service-1-0"/>"""),
            xmlResponse("<html><body>Unavailable</body></html>"),
        )

    private fun verifyPartialFailure(
        validResponse: HttpResponse,
        brokenResponse: HttpResponse,
    ) =
        runBlocking {
            val server = createTestServer { request ->
                when (request.target) {
                    "/device.xml" -> xmlResponse(TWO_SERVICES_DDD_XML)
                    "/scpd/content.xml" -> validResponse
                    "/scpd/broken.xml" -> brokenResponse
                    else -> notFoundResponse()
                }
            }
            server.start(this)
            val cp = ControlPoint(ControlPointConfig(allowLoopback = true))
            try {
                val device = cp.fetchDevice(
                    location = "http://127.0.0.1:${server.localPort}/device.xml",
                    fetchServiceDescriptions = true,
                )

                val okService = device.findServiceById("urn:upnp-org:serviceId:ContentDirectory")
                val brokenService = device.findServiceById("urn:upnp-org:serviceId:BrokenService")
                assertThat(okService?.description).isNotNull()
                assertThat(checkNotNull(brokenService).description).isNull()
            } finally {
                cp.close()
                server.stop()
            }
        }

    @Test
    fun `fetchDevice リダイレクト追従後の最終URLを基準に相対URLを解決する`() =
        runBlocking {
            val server = createTestServer { request ->
                when (request.target) {
                    "/old/device.xml" -> HttpResponse(
                        version = HttpVersion.HTTP_1_1,
                        statusCode = 302,
                        reasonPhrase = "Found",
                        headers = HttpHeaders.of("LOCATION" to "/v2/desc/device.xml"),
                    )

                    "/v2/desc/device.xml" -> xmlResponse(RELATIVE_PATH_DDD_XML)

                    else -> notFoundResponse()
                }
            }
            server.start(this)
            val cp = ControlPoint(ControlPointConfig(allowLoopback = true))
            try {
                val originalLocation = "http://127.0.0.1:${server.localPort}/old/device.xml"
                val device = cp.fetchDevice(originalLocation)

                assertThat(device.location).isEqualTo(originalLocation)
                assertThat(device.baseUrl).isEqualTo("http://127.0.0.1:${server.localPort}/v2/desc/device.xml")
                val service = device.services.single()
                assertThat(service.controlUrl)
                    .isEqualTo("http://127.0.0.1:${server.localPort}/v2/desc/control/content")
            } finally {
                cp.close()
                server.stop()
            }
        }

    @Test
    fun `fetchDevice 不正な引数やclose済みおよびHTTPエラーやURL検証拒否で規約通りの例外を送出する`() =
        runBlocking {
            val server = createTestServer { request ->
                when (request.target) {
                    "/notfound.xml" -> notFoundResponse()
                    "/invalid.xml" -> xmlResponse("<root><notDevice/></root>")
                    else -> notFoundResponse()
                }
            }
            server.start(this)
            val cpStrict = ControlPoint(ControlPointConfig(allowLoopback = false))
            val cpLoopback = ControlPoint(ControlPointConfig(allowLoopback = true))
            try {
                val blankResult = runCatching { cpLoopback.fetchDevice("   ") }
                assertThat(blankResult.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)

                val deniedLoopback = runCatching {
                    cpStrict.fetchDevice("http://127.0.0.1:${server.localPort}/notfound.xml")
                }
                assertThat(deniedLoopback.exceptionOrNull()).isInstanceOf(IOException::class.java)

                val deniedScheme = runCatching {
                    cpLoopback.fetchDevice("https://127.0.0.1:${server.localPort}/device.xml")
                }
                assertThat(deniedScheme.exceptionOrNull()).isInstanceOf(IOException::class.java)

                val notFoundResult = runCatching {
                    cpLoopback.fetchDevice("http://127.0.0.1:${server.localPort}/notfound.xml")
                }
                assertThat(notFoundResult.exceptionOrNull()).isInstanceOf(IOException::class.java)

                val invalidXmlResult = runCatching {
                    cpLoopback.fetchDevice("http://127.0.0.1:${server.localPort}/invalid.xml")
                }
                assertThat(invalidXmlResult.exceptionOrNull()).isInstanceOf(IOException::class.java)

                cpLoopback.close()
                val closedResult = runCatching {
                    cpLoopback.fetchDevice("http://127.0.0.1:${server.localPort}/notfound.xml")
                }
                assertThat(closedResult.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
            } finally {
                cpStrict.close()
                cpLoopback.close()
                server.stop()
            }
        }

    @Test
    fun `fetchDevice 不正なリダイレクト先Locationを受信した場合にIOExceptionを送出する`() =
        runBlocking {
            val server = createTestServer { request ->
                when (request.target) {
                    "/bad-redirect.xml" -> HttpResponse(
                        version = HttpVersion.HTTP_1_1,
                        statusCode = 302,
                        reasonPhrase = "Found",
                        headers = HttpHeaders.of("LOCATION" to "http://[invalid"),
                    )

                    else -> notFoundResponse()
                }
            }
            server.start(this)
            val cp = ControlPoint(ControlPointConfig(allowLoopback = true))
            try {
                val result = runCatching {
                    cp.fetchDevice("http://127.0.0.1:${server.localPort}/bad-redirect.xml")
                }
                assertThat(result.exceptionOrNull()).isInstanceOf(IOException::class.java)
            } finally {
                cp.close()
                server.stop()
            }
        }

    @Test
    fun `fetchDevice 稼働中のインターフェース候補を使用してDDDとSCPDを取得できる`() =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val server = createTestServer { request ->
                when (request.target) {
                    "/device.xml" -> xmlResponse(SAMPLE_DDD_XML)
                    "/scpd/content.xml" -> xmlResponse(SAMPLE_SCPD_XML)
                    else -> notFoundResponse()
                }
            }
            server.start(this)
            val cp = DefaultControlPoint(
                config = ControlPointConfig(
                    interfaces = listOf(loopback),
                    allowLoopback = true,
                ),
                multicastPort = 19198,
                hostResolver = HostResolver.SYSTEM,
            )
            try {
                cp.start()
                assertThat(cp.isRunning.value).isTrue()

                val device = cp.fetchDevice(
                    location = "http://127.0.0.1:${server.localPort}/device.xml",
                    fetchServiceDescriptions = true,
                )

                assertThat(device.udn).isEqualTo(ROOT_UDN)
                val service = device.findServiceById("urn:upnp-org:serviceId:ContentDirectory")
                assertThat(service?.description).isNotNull()
                assertThat(service?.findAction("Browse")).isNotNull()
                assertThat(cp.devices.value).isEmpty()
            } finally {
                cp.stop()
                cp.close()
                server.stop()
            }
        }

    @Test
    fun `fetchDevice 応答遅延時にwithTimeoutでコルーチンキャンセルし速やかに中断できる`() =
        runBlocking {
            val server = createTestServer {
                awaitCancellation()
            }
            server.start(this)
            val cp = ControlPoint(
                ControlPointConfig(
                    allowLoopback = true,
                    httpReadTimeout = 10.seconds,
                    httpTotalTimeout = 10.seconds,
                ),
            )
            try {
                val startedAt = TimeSource.Monotonic.markNow()
                val result = runCatching {
                    withTimeout(300.milliseconds) {
                        cp.fetchDevice("http://127.0.0.1:${server.localPort}/slow.xml")
                    }
                }
                val elapsed = startedAt.elapsedNow()
                assertThat(result.exceptionOrNull()).isInstanceOf(TimeoutCancellationException::class.java)
                assertThat(elapsed).isLessThan(3.seconds)
            } finally {
                cp.close()
                server.stop()
            }
        }

    @Test
    fun `devices 一方のbyebyeで残る経路に切り替え最後の撤回時だけLostを通知する`() {
        verifyRouteRemoval(expire = false)
    }

    @Test
    fun `devices 同一LOCATIONでも経路ごとに期限を管理し最後の期限切れ時だけLostを通知する`() {
        verifyRouteRemoval(expire = true)
    }

    @Test
    fun `devices byebye受信時に残る経路がすでに期限切れなら直ちにLostを通知する`() {
        verifyRouteRemoval(expire = false, expireBackup = true)
    }

    private fun verifyRouteRemoval(
        expire: Boolean,
        expireBackup: Boolean = false,
    ): Unit =
        runBlocking {
            val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
            val first = NetworkInterfaces.selectIpv4Interfaces(listOf(loopback), allowLoopback = true).first()
            // 同じループバック上で受信元インターフェースを区別する。
            val second = first.copy(prefixLength = if (first.prefixLength.toInt() == 32) 8 else 32)
            val server = createTestServer { request ->
                if (request.target.startsWith("/scpd/")) {
                    xmlResponse(SAMPLE_SCPD_XML)
                } else {
                    xmlResponse(SAMPLE_DDD_XML)
                }
            }
            val clock = TestTimeSource()
            val cp = DefaultControlPoint(
                config = ControlPointConfig(interfaces = listOf(loopback), allowLoopback = true),
                multicastPort = 19235,
                hostResolver = HostResolver.SYSTEM,
                timeSource = clock,
                expirationCheckInterval = if (expire) 20.milliseconds else 1.seconds,
            )
            val events = Channel<DiscoveryEvent>(Channel.UNLIMITED)
            val collector = launch(start = CoroutineStart.UNDISPATCHED) { cp.events.collect { events.send(it) } }
            val usn = "$ROOT_UDN::${SsdpMessage.ROOT_DEVICE}"
            fun receive(
                network: NetworkInterfaceInfo,
                payload: ByteArray,
            ) {
                cp.receiveForTest(checkNotNull(SsdpMessage.parse(payload)), network, this)
            }

            fun alive(
                location: String,
                age: Int,
            ): ByteArray =
                SsdpMessage.buildNotifyAlive(
                    location = location,
                    nt = SsdpMessage.ROOT_DEVICE,
                    usn = usn,
                    maxAge = age.seconds,
                    server = "Test/1.0 UPnP/1.1",
                    bootId = 1,
                    configId = 1,
                    multicastPort = 19235,
                )

            val byebye = SsdpMessage.buildNotifyByebye(
                nt = SsdpMessage.ROOT_DEVICE,
                usn = usn,
                bootId = 1,
                configId = 1,
                multicastPort = 19235,
            )
            try {
                server.start(this)
                cp.start()
                withTimeout(5.seconds) {
                    val location = "http://127.0.0.1:${server.localPort}/first.xml"
                    val other = if (expire) location else "http://127.0.0.1:${server.localPort}/second.xml"
                    receive(first, alive(location, if (expireBackup) 5 else 60))
                    val original = events.receive() as DiscoveryEvent.Found
                    receive(second, alive(other, 10))
                    assertThat((events.receive() as DiscoveryEvent.Updated).device.location).isEqualTo(other)
                    assertThat(cp.devices.value).hasSize(1)

                    if (expireBackup) {
                        clock += 6.seconds
                        receive(second, byebye)
                        assertThat(events.receive()).isInstanceOf(DiscoveryEvent.Lost::class.java)
                        assertThat(cp.devices.value).isEmpty()
                        return@withTimeout
                    }
                    if (expire) clock += 11.seconds else receive(second, byebye)
                    assertThat((events.receive() as DiscoveryEvent.Updated).device).isSameInstanceAs(original.device)
                    assertThat(cp.devices.value).containsExactly(original.device)

                    if (expire) clock += 50.seconds else receive(first, byebye)
                    assertThat(events.receive()).isEqualTo(DiscoveryEvent.Lost(original.device))
                    assertThat(cp.devices.value).isEmpty()
                }
            } finally {
                collector.cancel()
                cp.stop()
                cp.close()
                server.stop()
            }
        }

    private fun createTestServer(
        handler: suspend (HttpRequest) -> HttpResponse,
    ): HttpServer =
        HttpServer(
            port = 0,
            bindAddress = InetAddress.getLoopbackAddress(),
            serverHeader = "Test/1.0 UPnP/1.1 Test/1.0",
            readTimeout = 5.seconds,
            totalTimeout = 10.seconds,
            maxHeaderBytes = 16 * 1024,
            maxBodyBytes = 64 * 1024,
            maxConcurrentConnections = 16,
            allowedMethods = setOf("GET", "HEAD", "POST"),
            handler = handler,
        )

    private fun xmlResponse(
        body: String,
    ): HttpResponse =
        HttpResponse(
            version = HttpVersion.HTTP_1_1,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of("CONTENT-TYPE" to "text/xml; charset=\"utf-8\""),
            body = body.toByteArray(StandardCharsets.UTF_8),
        )

    private fun notFoundResponse(): HttpResponse =
        HttpResponse(
            version = HttpVersion.HTTP_1_1,
            statusCode = 404,
            reasonPhrase = "Not Found",
            headers = HttpHeaders.EMPTY,
        )

    private companion object {
        const val ROOT_UDN: String = "uuid:00000000-0000-0000-0000-000000000901"
        const val EMBEDDED_UDN: String = "uuid:00000000-0000-0000-0000-000000000902"

        val SAMPLE_DDD_XML: String = """
            <?xml version="1.0" encoding="utf-8"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType>
                <friendlyName>Cached Media Server</friendlyName>
                <manufacturer>mm2d.net</manufacturer>
                <modelName>CacheModel</modelName>
                <UDN>$ROOT_UDN</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType>
                    <serviceId>urn:upnp-org:serviceId:ContentDirectory</serviceId>
                    <SCPDURL>/scpd/content.xml</SCPDURL>
                    <controlURL>/control/content</controlURL>
                    <eventSubURL>/event/content</eventSubURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()

        val RELATIVE_PATH_DDD_XML: String = """
            <?xml version="1.0" encoding="utf-8"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType>
                <friendlyName>Redirected Media Server</friendlyName>
                <UDN>$ROOT_UDN</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType>
                    <serviceId>urn:upnp-org:serviceId:ContentDirectory</serviceId>
                    <SCPDURL>scpd/content.xml</SCPDURL>
                    <controlURL>control/content</controlURL>
                    <eventSubURL>event/content</eventSubURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()

        val EMBEDDED_DDD_XML: String = """
            <?xml version="1.0" encoding="utf-8"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType>
                <friendlyName>Root Server</friendlyName>
                <UDN>$ROOT_UDN</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType>
                    <serviceId>urn:upnp-org:serviceId:ContentDirectory</serviceId>
                    <SCPDURL>/scpd/content.xml</SCPDURL>
                    <controlURL>/control/content</controlURL>
                    <eventSubURL>/event/content</eventSubURL>
                  </service>
                </serviceList>
                <deviceList>
                  <device>
                    <deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>
                    <friendlyName>Embedded Helper</friendlyName>
                    <UDN>$EMBEDDED_UDN</UDN>
                    <serviceList>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:Helper:1</serviceType>
                        <serviceId>urn:upnp-org:serviceId:Helper</serviceId>
                        <SCPDURL>/scpd/embedded.xml</SCPDURL>
                        <controlURL>/control/embedded</controlURL>
                        <eventSubURL>/event/embedded</eventSubURL>
                      </service>
                    </serviceList>
                  </device>
                </deviceList>
              </device>
            </root>
        """.trimIndent()

        val TWO_SERVICES_DDD_XML: String = """
            <?xml version="1.0" encoding="utf-8"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType>
                <friendlyName>Partial SCPD Server</friendlyName>
                <UDN>$ROOT_UDN</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType>
                    <serviceId>urn:upnp-org:serviceId:ContentDirectory</serviceId>
                    <SCPDURL>/scpd/content.xml</SCPDURL>
                    <controlURL>/control/content</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:Broken:1</serviceType>
                    <serviceId>urn:upnp-org:serviceId:BrokenService</serviceId>
                    <SCPDURL>/scpd/broken.xml</SCPDURL>
                    <controlURL>/control/broken</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()

        val SAMPLE_SCPD_XML: String = """
            <?xml version="1.0" encoding="utf-8"?>
            <scpd xmlns="urn:schemas-upnp-org:service-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <actionList>
                <action>
                  <name>Browse</name>
                  <argumentList>
                    <argument>
                      <name>ObjectID</name>
                      <direction>in</direction>
                      <relatedStateVariable>A_ARG_TYPE_ObjectID</relatedStateVariable>
                    </argument>
                    <argument>
                      <name>Result</name>
                      <direction>out</direction>
                      <relatedStateVariable>A_ARG_TYPE_Result</relatedStateVariable>
                    </argument>
                  </argumentList>
                </action>
              </actionList>
              <serviceStateTable>
                <stateVariable sendEvents="no">
                  <name>A_ARG_TYPE_ObjectID</name>
                  <dataType>string</dataType>
                </stateVariable>
                <stateVariable sendEvents="no">
                  <name>A_ARG_TYPE_Result</name>
                  <dataType>string</dataType>
                </stateVariable>
              </serviceStateTable>
            </scpd>
        """.trimIndent()

        val EMBEDDED_SCPD_XML: String = """
            <?xml version="1.0" encoding="utf-8"?>
            <scpd xmlns="urn:schemas-upnp-org:service-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <actionList>
                <action>
                  <name>Ping</name>
                </action>
              </actionList>
              <serviceStateTable/>
            </scpd>
        """.trimIndent()

        val BROWSE_SOAP_RESPONSE_XML: String = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"
                        s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                <u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1">
                  <Result>ok</Result>
                </u:BrowseResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
    }
}
