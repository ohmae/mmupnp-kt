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

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.mm2d.mmupnp.Udn
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.SocketOption
import java.net.StandardProtocolFamily
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel

private const val SSDP_MULTICAST_ADDRESS: String = "239.255.255.250"
private const val SSDP_MULTICAST_PORT: Int = 1900
private const val DEVICE_TYPE: String = "urn:schemas-upnp-org:device:Basic:1"
private const val SERVICE_TYPE: String = "urn:schemas-upnp-org:service:Echo:1"
private const val SERVICE_ID: String = "urn:upnp-org:serviceId:Echo"

/**
 * `M-SEARCH` 返信の送信と DDD 配信でのカウント読み取りを同期化するカウンター。
 *
 * 送信処理と成功時の加算を同一ロック内で実行するため、
 * 送信に失敗した応答は一度もカウントに反映されず、
 * 送信に成功した応答を受け取った直後の DDD 読み取りには必ずその返信が反映される。
 */
internal class MSearchReplyCounter {
    private val lock: Any = Any()
    private var count: Int = 0

    /**
     * [sendAction] を実行し、例外なく完了した場合のみ返信回数を 1 加算して返す。
     */
    fun sendAndRecord(
        sendAction: () -> Unit,
    ): Int =
        synchronized(lock) {
            sendAction()
            count++
            count
        }

    /**
     * 送信に成功した返信回数の現在値を返す。
     */
    fun currentCount(): Int =
        synchronized(lock) { count }
}

/**
 * LAN 上の外部応答相手（Android 端末等からの疎通・権限検証用）をヘッドレス起動するエントリーポイント。
 *
 * `ssdp:alive` を送信せず、`M-SEARCH` の受信に対してのみユニキャスト応答と HTTP 記述配信を行う。
 * 受信・返信した `M-SEARCH` の回数は標準出力と DDD の `modelDescription` に記録するため、
 * 検証側で「応答相手が実際に M-SEARCH を受信して返信したこと」を直接確認できる。
 */
fun main(
    args: Array<String>,
): Unit =
    runBlocking {
        val udn = args.firstOrNull()?.takeIf { it.isNotBlank() } ?: Udn.random()
        val replyCounter = MSearchReplyCounter()
        val interfaces = selectLanIpv4Interfaces()
        require(interfaces.isNotEmpty()) { "No available non-loopback IPv4 interfaces" }

        val resources = mutableListOf<AutoCloseable>()
        val jobs = mutableListOf<Job>()
        val cleanup = {
            resources.forEach { resource -> closeQuietly(resource) }
        }
        Runtime.getRuntime().addShutdownHook(Thread { cleanup() })

        try {
            val groupAddress = InetAddress.getByName(SSDP_MULTICAST_ADDRESS)
            val anyIpv4 = InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0))
            var startedCount = 0

            for ((nic, ipv4) in interfaces) {
                val serverSocket = try {
                    ServerSocket(0, 16, ipv4)
                } catch (_: Exception) {
                    continue
                }
                val location = "http://${ipv4.hostAddress}:${serverSocket.localPort}/description.xml"
                val multicastChannel = try {
                    openMulticastChannel(
                        nic = nic,
                        groupAddress = groupAddress,
                        anyIpv4 = anyIpv4,
                    )
                } catch (_: Exception) {
                    closeQuietly(serverSocket)
                    continue
                }
                val unicastChannel = try {
                    openUnicastChannel(ipv4)
                } catch (_: Exception) {
                    closeQuietly(multicastChannel)
                    closeQuietly(serverSocket)
                    continue
                }
                resources.add(serverSocket)
                resources.add(multicastChannel)
                resources.add(unicastChannel)
                startedCount++

                jobs += launch(Dispatchers.IO) {
                    serveHttp(
                        serverSocket = serverSocket,
                        udn = udn,
                        replyCounter = replyCounter,
                    )
                }
                jobs += launch(Dispatchers.IO) {
                    serveSsdpMSearch(
                        multicastChannel = multicastChannel,
                        unicastChannel = unicastChannel,
                        udn = udn,
                        location = location,
                        replyCounter = replyCounter,
                    )
                }
            }

            require(startedCount > 0) { "Failed to start headless LAN responder on any interface" }
            println("READY endpoints=$startedCount mode=msearch-only")
            System.out.flush()

            awaitCancellation()
        } finally {
            cleanup()
            jobs.forEach { it.cancel() }
        }
    }

internal fun openMulticastChannel(
    nic: NetworkInterface,
    groupAddress: InetAddress,
    anyIpv4: InetAddress,
    port: Int = SSDP_MULTICAST_PORT,
    channelFactory: () -> DatagramChannel = { DatagramChannel.open(StandardProtocolFamily.INET) },
): DatagramChannel {
    val channel = channelFactory()
    try {
        channel.setOption(StandardSocketOptions.SO_REUSEADDR, true)
        enableReusePortIfSupported(channel)
        channel.bind(InetSocketAddress(anyIpv4, port))
        channel.setOption(StandardSocketOptions.IP_MULTICAST_IF, nic)
        channel.join(groupAddress, nic)
        return channel
    } catch (e: Throwable) {
        closeQuietly(channel)
        throw e
    }
}

internal fun openUnicastChannel(
    ipv4: Inet4Address,
    port: Int = 0,
    channelFactory: () -> DatagramChannel = { DatagramChannel.open(StandardProtocolFamily.INET) },
): DatagramChannel {
    val channel = channelFactory()
    try {
        channel.setOption(StandardSocketOptions.SO_REUSEADDR, true)
        channel.bind(InetSocketAddress(ipv4, port))
        return channel
    } catch (e: Throwable) {
        closeQuietly(channel)
        throw e
    }
}

private fun closeQuietly(
    resource: AutoCloseable,
) {
    try {
        resource.close()
    } catch (_: Throwable) {
        // 終了・失敗処理中の二次例外は無視する
    }
}

private fun selectLanIpv4Interfaces(): List<Pair<NetworkInterface, Inet4Address>> {
    val result = mutableListOf<Pair<NetworkInterface, Inet4Address>>()
    val enumeration = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
    while (enumeration.hasMoreElements()) {
        val nic = enumeration.nextElement()
        val usable = try {
            nic.isUp && !nic.isLoopback && nic.supportsMulticast()
        } catch (_: Exception) {
            false
        }
        if (!usable) continue
        val ipv4 = nic.interfaceAddresses
            .mapNotNull { it.address as? Inet4Address }
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?: continue
        result.add(nic to ipv4)
    }
    return result
}

@Suppress("UNCHECKED_CAST")
private fun enableReusePortIfSupported(
    channel: DatagramChannel,
) {
    val option = channel.supportedOptions()
        .firstOrNull { it.name() == "SO_REUSEPORT" && it.type() == Boolean::class.javaObjectType }
        as? SocketOption<Boolean>
        ?: return
    try {
        channel.setOption(option, true)
    } catch (_: Exception) {
        // 未対応環境では無視する
    }
}

internal fun serveSsdpMSearch(
    multicastChannel: DatagramChannel,
    unicastChannel: DatagramChannel,
    udn: String,
    location: String,
    replyCounter: MSearchReplyCounter,
) {
    val buffer = ByteBuffer.allocate(8192)
    while (!Thread.currentThread().isInterrupted && multicastChannel.isOpen) {
        buffer.clear()
        val sender = try {
            multicastChannel.receive(buffer) as? InetSocketAddress ?: continue
        } catch (_: Exception) {
            break
        }
        buffer.flip()
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        val packet = bytes.toString(Charsets.UTF_8)
        val parsed = parseMSearchTarget(packet) ?: continue
        if (!matchesTarget(st = parsed, udn = udn)) {
            continue
        }
        val response = buildMSearchResponse(
            st = parsed,
            udn = udn,
            location = location,
        )
        try {
            val count = replyCounter.sendAndRecord {
                unicastChannel.send(ByteBuffer.wrap(response.toByteArray(Charsets.UTF_8)), sender)
            }
            println("MSEARCH_REPLIED st=$parsed count=$count")
            System.out.flush()
        } catch (_: Exception) {
            // 送信失敗時はカウントを増やさず待機を継続する
        }
    }
}

private fun parseMSearchTarget(
    packet: String,
): String? {
    val lines = packet.split("\r\n", "\n")
    val startLine = lines.firstOrNull()?.trim() ?: return null
    if (!startLine.startsWith("M-SEARCH ", ignoreCase = true)) {
        return null
    }
    var man: String? = null
    var st: String? = null
    for (line in lines.drop(1)) {
        val colon = line.indexOf(':')
        if (colon <= 0) continue
        val name = line.substring(0, colon).trim()
        val value = line.substring(colon + 1).trim()
        if (name.equals("MAN", ignoreCase = true)) {
            man = value
        } else if (name.equals("ST", ignoreCase = true)) {
            st = value
        }
    }
    if (man?.trim('"')?.equals("ssdp:discover", ignoreCase = true) != true) {
        return null
    }
    return st
}

private fun matchesTarget(
    st: String,
    udn: String,
): Boolean =
    st.equals("ssdp:all", ignoreCase = true) ||
        st.equals("upnp:rootdevice", ignoreCase = true) ||
        st.equals(udn, ignoreCase = true) ||
        st.equals(DEVICE_TYPE, ignoreCase = true)

private fun buildMSearchResponse(
    st: String,
    udn: String,
    location: String,
): String {
    val usn = when {
        st.equals(udn, ignoreCase = true) -> udn
        st.equals("upnp:rootdevice", ignoreCase = true) -> "$udn::upnp:rootdevice"
        else -> "$udn::upnp:rootdevice"
    }
    return buildString {
        append("HTTP/1.1 200 OK\r\n")
        append("CACHE-CONTROL: max-age=1800\r\n")
        append("EXT:\r\n")
        append("LOCATION: ").append(location).append("\r\n")
        append("SERVER: OS/1.0 UPnP/1.1 HeadlessResponder/0.0.1\r\n")
        append("ST: ").append(st).append("\r\n")
        append("USN: ").append(usn).append("\r\n")
        append("\r\n")
    }
}

internal fun serveHttp(
    serverSocket: ServerSocket,
    udn: String,
    replyCounter: MSearchReplyCounter,
    onBeforeReadReplyCount: () -> Unit = {},
) {
    while (!Thread.currentThread().isInterrupted && !serverSocket.isClosed) {
        val client = try {
            serverSocket.accept()
        } catch (_: Exception) {
            break
        }
        try {
            client.use { socket ->
                socket.soTimeout = 5000
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
                val requestLine = reader.readLine() ?: return@use
                while (true) {
                    val headerLine = reader.readLine() ?: break
                    if (headerLine.isEmpty()) break
                }
                val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?') ?: "/"
                val (status, contentType, body) = when (path) {
                    "/description.xml" -> {
                        onBeforeReadReplyCount()
                        val replied = replyCounter.currentCount()
                        println("HTTP_SERVED path=/description.xml msearchReplied=$replied")
                        System.out.flush()
                        Triple("200 OK", "text/xml; charset=\"utf-8\"", buildDddXml(udn, replied))
                    }

                    "/scpd/0.xml" -> {
                        println("HTTP_SERVED path=/scpd/0.xml")
                        System.out.flush()
                        Triple("200 OK", "text/xml; charset=\"utf-8\"", buildScpdXml())
                    }

                    else -> {
                        Triple("404 Not Found", "text/plain; charset=\"utf-8\"", "Not Found")
                    }
                }
                val bodyBytes = body.toByteArray(Charsets.UTF_8)
                val header = buildString {
                    append("HTTP/1.1 ").append(status).append("\r\n")
                    append("Content-Type: ").append(contentType).append("\r\n")
                    append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                    append("Connection: close\r\n")
                    append("\r\n")
                }
                val output = socket.getOutputStream()
                output.write(header.toByteArray(Charsets.ISO_8859_1))
                output.write(bodyBytes)
                output.flush()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 接続エラーは単一クライアントの失敗として無視する
        }
    }
}

private fun buildDddXml(
    udn: String,
    mSearchReplied: Int,
): String =
    """
    |<?xml version="1.0" encoding="utf-8"?>
    |<root xmlns="urn:schemas-upnp-org:device-1-0">
    |  <specVersion><major>1</major><minor>1</minor></specVersion>
    |  <device>
    |    <deviceType>$DEVICE_TYPE</deviceType>
    |    <friendlyName>External LAN Verify Device</friendlyName>
    |    <manufacturer>mm2d.net</manufacturer>
    |    <modelDescription>msearch-replied=$mSearchReplied</modelDescription>
    |    <modelName>HeadlessResponder</modelName>
    |    <UDN>$udn</UDN>
    |    <serviceList>
    |      <service>
    |        <serviceType>$SERVICE_TYPE</serviceType>
    |        <serviceId>$SERVICE_ID</serviceId>
    |        <SCPDURL>/scpd/0.xml</SCPDURL>
    |        <controlURL>/control/0</controlURL>
    |        <eventSubURL>/event/0</eventSubURL>
    |      </service>
    |    </serviceList>
    |  </device>
    |</root>
    """.trimMargin()

private fun buildScpdXml(): String =
    """
    |<?xml version="1.0" encoding="utf-8"?>
    |<scpd xmlns="urn:schemas-upnp-org:service-1-0">
    |  <specVersion><major>1</major><minor>1</minor></specVersion>
    |  <actionList>
    |    <action>
    |      <name>Ping</name>
    |      <argumentList>
    |        <argument>
    |          <name>Message</name>
    |          <direction>in</direction>
    |          <relatedStateVariable>Status</relatedStateVariable>
    |        </argument>
    |      </argumentList>
    |    </action>
    |  </actionList>
    |  <serviceStateTable>
    |    <stateVariable sendEvents="yes">
    |      <name>Status</name>
    |      <dataType>string</dataType>
    |      <defaultValue>ready</defaultValue>
    |    </stateVariable>
    |  </serviceStateTable>
    |</scpd>
    """.trimMargin()
