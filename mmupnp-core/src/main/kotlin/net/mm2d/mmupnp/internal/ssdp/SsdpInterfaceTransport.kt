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

package net.mm2d.mmupnp.internal.ssdp

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.mm2d.mmupnp.internal.net.NetworkInterfaceInfo
import net.mm2d.mmupnp.internal.net.closeQuietly
import net.mm2d.mmupnp.internal.net.ignoreIoException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketOption
import java.net.StandardProtocolFamily
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.DatagramChannel
import java.nio.channels.MembershipKey

/**
 * 特定ネットワークインターフェース上で IPv4 SSDP のマルチキャスト受信および
 * ユニキャスト／マルチキャスト送受信を行うトランスポート。
 *
 * [StandardProtocolFamily.INET] を明示することで、デュアルスタック環境（macOS 等）でも
 * `-Djava.net.preferIPv4Stack=true` に依存せず IPv4 マルチキャストを送受信できる。
 */
internal class SsdpInterfaceTransport(
    val interfaceInfo: NetworkInterfaceInfo,
    private val multicastPort: Int = SsdpMessage.MULTICAST_PORT,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val multicastGroup: InetAddress = InetAddress.getByName(SsdpMessage.MULTICAST_ADDRESS_V4)
    private val multicastTarget: InetSocketAddress = InetSocketAddress(multicastGroup, multicastPort)

    private var multicastChannel: DatagramChannel? = null
    private var membershipKey: MembershipKey? = null

    @Volatile
    private var unicastChannel: DatagramChannel? = null
    private val jobs: MutableList<Job> = mutableListOf()

    /**
     * マルチキャスト受信チャネルおよびユニキャスト送受信チャネルを開き、受信ループを開始する。
     */
    fun start(
        scope: CoroutineScope,
        onMulticastMessage: suspend (SsdpMessage) -> Unit,
        onUnicastMessage: (suspend (SsdpMessage) -> Unit)? = null,
    ) {
        var mcast: DatagramChannel? = null
        var key: MembershipKey? = null
        var ucast: DatagramChannel? = null
        try {
            val openedMcast = DatagramChannel.open(StandardProtocolFamily.INET)
            mcast = openedMcast
            openedMcast.setOption(StandardSocketOptions.SO_REUSEADDR, true)
            enableReusePortIfSupported(openedMcast)
            openedMcast.bind(InetSocketAddress(IPV4_ANY_ADDRESS, multicastPort))
            openedMcast.setOption(StandardSocketOptions.IP_MULTICAST_IF, interfaceInfo.networkInterface)
            openedMcast.setOption(StandardSocketOptions.IP_MULTICAST_TTL, DEFAULT_TTL)
            openedMcast.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, true)
            key = openedMcast.join(multicastGroup, interfaceInfo.networkInterface)

            val openedUcast = DatagramChannel.open(StandardProtocolFamily.INET)
            ucast = openedUcast
            openedUcast.setOption(StandardSocketOptions.SO_REUSEADDR, true)
            openedUcast.bind(InetSocketAddress(interfaceInfo.address, 0))
            openedUcast.setOption(StandardSocketOptions.IP_MULTICAST_IF, interfaceInfo.networkInterface)
            openedUcast.setOption(StandardSocketOptions.IP_MULTICAST_TTL, DEFAULT_TTL)
            openedUcast.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, true)

            multicastChannel = openedMcast
            membershipKey = key
            unicastChannel = openedUcast

            jobs += scope.launch(ioDispatcher) {
                receiveLoop(
                    channel = openedMcast,
                    onMessage = onMulticastMessage,
                )
            }
            if (onUnicastMessage != null) {
                jobs += scope.launch(ioDispatcher) {
                    receiveLoop(
                        channel = openedUcast,
                        onMessage = onUnicastMessage,
                    )
                }
            }
        } catch (e: Throwable) {
            stop()
            ignoreIoException { key?.drop() }
            closeQuietly(ucast)
            closeQuietly(mcast)
            throw e
        }
    }

    /**
     * マルチキャストアドレス（`239.255.255.250:port`）へ SSDP パケットを送信する。
     */
    suspend fun sendMulticast(
        payload: ByteArray,
    ) {
        withContext(ioDispatcher) {
            sendMulticastNow(payload)
        }
    }

    /**
     * 呼び出し元スレッドで即座にマルチキャストパケットを送信する（終了時の `ssdp:byebye` 用）。
     */
    fun sendMulticastNow(
        payload: ByteArray,
    ) {
        val channel = unicastChannel ?: throw ClosedChannelException()
        channel.send(ByteBuffer.wrap(payload), multicastTarget)
    }

    /**
     * 指定したユニキャスト宛先へ SSDP パケットを送信する。
     */
    suspend fun sendUnicast(
        payload: ByteArray,
        address: InetAddress,
        port: Int,
    ) {
        val channel = unicastChannel ?: return
        withContext(ioDispatcher) {
            channel.send(ByteBuffer.wrap(payload), InetSocketAddress(address, port))
        }
    }

    /**
     * チャネルを閉じて受信ループを停止する。
     */
    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        ignoreIoException {
            membershipKey?.drop()
        }
        membershipKey = null
        closeQuietly(multicastChannel)
        closeQuietly(unicastChannel)
        multicastChannel = null
        unicastChannel = null
    }

    private suspend fun receiveLoop(
        channel: DatagramChannel,
        onMessage: suspend (SsdpMessage) -> Unit,
    ) {
        val cancelWatcher = CoroutineScope(currentCoroutineContext()).launch(Dispatchers.Unconfined) {
            try {
                awaitCancellation()
            } finally {
                closeQuietly(channel)
            }
        }
        val buffer = ByteBuffer.allocate(MAX_UDP_PACKET_BYTES)
        try {
            while (currentCoroutineContext().isActive && channel.isOpen) {
                buffer.clear()
                val sender = try {
                    channel.receive(buffer) as? InetSocketAddress
                } catch (_: Exception) {
                    if (!channel.isOpen || !currentCoroutineContext().isActive) {
                        break
                    }
                    continue
                } ?: continue
                buffer.flip()
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                val parsed = SsdpMessage.parse(
                    data = bytes,
                    length = bytes.size,
                    remoteAddress = sender.address,
                    remotePort = sender.port,
                ) ?: continue
                onMessage(parsed)
            }
        } finally {
            cancelWatcher.cancel()
            closeQuietly(channel)
        }
    }

    /**
     * Android 12（API 31）では `StandardSocketOptions.SO_REUSEPORT` フィールドが存在しないため、
     * 静的参照を避けて `supportedOptions()` から対応可否を判定して設定する。
     */
    @Suppress("UNCHECKED_CAST")
    private fun enableReusePortIfSupported(
        channel: DatagramChannel,
    ) {
        val reusePort = channel.supportedOptions()
            .firstOrNull { option ->
                option.name() == "SO_REUSEPORT" && option.type() == Boolean::class.javaObjectType
            } as? SocketOption<Boolean>
        if (reusePort != null) {
            channel.setOption(reusePort, true)
        }
    }

    companion object {
        private const val DEFAULT_TTL: Int = 4
        private const val MAX_UDP_PACKET_BYTES: Int = 8192
        private val IPV4_ANY_ADDRESS: InetAddress = InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0))
    }
}
