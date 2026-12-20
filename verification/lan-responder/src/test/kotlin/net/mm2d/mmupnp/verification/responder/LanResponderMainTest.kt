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

package net.mm2d.mmupnp.verification.responder

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.StandardProtocolFamily
import java.nio.channels.DatagramChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@Suppress("NonAsciiCharacters")
class LanResponderMainTest {
    @Test
    fun `MSearchReplyCounter 送信成功とDDD読み取りが重なっても返信直後のDDDに返信が反映される`() {
        val counter = MSearchReplyCounter()
        val udn = "uuid:00000000-0000-0000-0000-00000000d001"
        val serverSocket = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        val executor = Executors.newFixedThreadPool(3)
        val dddReadReached = CountDownLatch(1)
        try {
            executor.submit {
                serveHttp(
                    serverSocket = serverSocket,
                    udn = udn,
                    replyCounter = counter,
                    onBeforeReadReplyCount = { dddReadReached.countDown() },
                )
            }

            val sendEntered = CountDownLatch(1)
            val allowSendComplete = CountDownLatch(1)
            val sendFuture = executor.submit<Int> {
                counter.sendAndRecord {
                    sendEntered.countDown()
                    check(allowSendComplete.await(5, TimeUnit.SECONDS))
                }
            }
            assertThat(sendEntered.await(5, TimeUnit.SECONDS)).isTrue()

            // 送信完了前に DDD 読み取りを同じロックへ到達させて重ねる
            val httpFuture = executor.submit<String> {
                httpGetDescription(serverSocket.localPort)
            }
            assertThat(dddReadReached.await(5, TimeUnit.SECONDS)).isTrue()
            assertThat(httpFuture.isDone).isFalse()

            allowSendComplete.countDown()

            assertThat(sendFuture.get(5, TimeUnit.SECONDS)).isEqualTo(1)
            val ddd = httpFuture.get(5, TimeUnit.SECONDS)
            assertThat(ddd).contains("<modelDescription>msearch-replied=1</modelDescription>")
        } finally {
            serverSocket.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `MSearchReplyCounter 送信失敗とDDD読み取りが重なっても失敗分はカウントに反映されない`() {
        val counter = MSearchReplyCounter()
        val udn = "uuid:00000000-0000-0000-0000-00000000d002"
        val serverSocket = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        val executor = Executors.newFixedThreadPool(3)
        val dddReadLatch = AtomicReference(CountDownLatch(1))
        try {
            executor.submit {
                serveHttp(
                    serverSocket = serverSocket,
                    udn = udn,
                    replyCounter = counter,
                    onBeforeReadReplyCount = { dddReadLatch.get().countDown() },
                )
            }

            val sendEntered = CountDownLatch(1)
            val allowSendFailure = CountDownLatch(1)
            val sendFuture = executor.submit<Throwable?> {
                runCatching {
                    counter.sendAndRecord {
                        sendEntered.countDown()
                        check(allowSendFailure.await(5, TimeUnit.SECONDS))
                        throw IOException("simulated send failure")
                    }
                }.exceptionOrNull()
            }
            assertThat(sendEntered.await(5, TimeUnit.SECONDS)).isTrue()

            // 送信失敗の実行中に DDD 読み取りを重ねても、仮加算値は見えず 0 のまま返る
            val httpFuture = executor.submit<String> {
                httpGetDescription(serverSocket.localPort)
            }
            assertThat(dddReadLatch.get().await(5, TimeUnit.SECONDS)).isTrue()
            assertThat(httpFuture.isDone).isFalse()

            allowSendFailure.countDown()

            assertThat(sendFuture.get(5, TimeUnit.SECONDS)).isInstanceOf(IOException::class.java)
            val dddAfterFirstFailure = httpFuture.get(5, TimeUnit.SECONDS)
            assertThat(dddAfterFirstFailure).contains("<modelDescription>msearch-replied=0</modelDescription>")
            assertThat(counter.currentCount()).isEqualTo(0)

            // 1 回成功したあとに再び送信失敗と DDD 読み取りが重なっても 1 のまま増えない
            assertThat(counter.sendAndRecord {}).isEqualTo(1)
            dddReadLatch.set(CountDownLatch(1))
            val secondSendEntered = CountDownLatch(1)
            val allowSecondFailure = CountDownLatch(1)
            val secondSendFuture = executor.submit<Throwable?> {
                runCatching {
                    counter.sendAndRecord {
                        secondSendEntered.countDown()
                        check(allowSecondFailure.await(5, TimeUnit.SECONDS))
                        throw IOException("simulated second failure")
                    }
                }.exceptionOrNull()
            }
            assertThat(secondSendEntered.await(5, TimeUnit.SECONDS)).isTrue()

            val secondHttpFuture = executor.submit<String> {
                httpGetDescription(serverSocket.localPort)
            }
            assertThat(dddReadLatch.get().await(5, TimeUnit.SECONDS)).isTrue()
            assertThat(secondHttpFuture.isDone).isFalse()

            allowSecondFailure.countDown()

            assertThat(secondSendFuture.get(5, TimeUnit.SECONDS)).isInstanceOf(IOException::class.java)
            val dddAfterSecondFailure = secondHttpFuture.get(5, TimeUnit.SECONDS)
            assertThat(dddAfterSecondFailure).contains("<modelDescription>msearch-replied=1</modelDescription>")
            assertThat(counter.currentCount()).isEqualTo(1)
        } finally {
            serverSocket.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `openMulticastChannel bind失敗時に生成済みDatagramChannelをその場で閉じる`() {
        val loopbackNic = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
        var captured: DatagramChannel? = null

        assertThrows(IOException::class.java) {
            openMulticastChannel(
                nic = loopbackNic,
                groupAddress = InetAddress.getByName("239.255.255.250"),
                // ローカルに割り当てられていない TEST-NET-1 アドレスで bind を確実に失敗させる
                anyIpv4 = InetAddress.getByName("192.0.2.1"),
                port = 0,
                channelFactory = {
                    DatagramChannel.open(StandardProtocolFamily.INET).also { captured = it }
                },
            )
        }

        assertThat(captured).isNotNull()
        assertThat(captured?.isOpen).isFalse()
    }

    @Test
    fun `openMulticastChannel join失敗時に生成済みDatagramChannelをその場で閉じる`() {
        val loopbackNic = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
        var captured: DatagramChannel? = null

        assertThrows(IllegalArgumentException::class.java) {
            openMulticastChannel(
                nic = loopbackNic,
                // 非マルチキャストアドレスを渡し、bind 成功後の join を確実に失敗させる
                groupAddress = InetAddress.getByName("127.0.0.1"),
                anyIpv4 = InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0)),
                port = 0,
                channelFactory = {
                    DatagramChannel.open(StandardProtocolFamily.INET).also { captured = it }
                },
            )
        }

        assertThat(captured).isNotNull()
        assertThat(captured?.isOpen).isFalse()
    }

    @Test
    fun `openUnicastChannel bind失敗時に生成済みDatagramChannelをその場で閉じる`() {
        var captured: DatagramChannel? = null

        assertThrows(IOException::class.java) {
            openUnicastChannel(
                ipv4 = InetAddress.getByName("192.0.2.1") as Inet4Address,
                port = 0,
                channelFactory = {
                    DatagramChannel.open(StandardProtocolFamily.INET).also { captured = it }
                },
            )
        }

        assertThat(captured).isNotNull()
        assertThat(captured?.isOpen).isFalse()
    }

    private fun httpGetDescription(
        port: Int,
    ): String =
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5000
            val out = socket.getOutputStream()
            val request = "GET /description.xml HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Connection: close\r\n\r\n"
            out.write(request.toByteArray(Charsets.ISO_8859_1))
            out.flush()
            socket.getInputStream().readBytes().toString(Charsets.UTF_8)
        }
}
