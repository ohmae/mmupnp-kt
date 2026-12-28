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

package net.mm2d.mmupnp.internal.http

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.mm2d.mmupnp.UrlValidationPolicy
import net.mm2d.mmupnp.internal.net.TargetUrlValidationException
import net.mm2d.mmupnp.internal.net.TargetUrlValidator
import net.mm2d.mmupnp.internal.net.closeQuietly
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Suppress("NonAsciiCharacters")
class HttpFramingAndServerClientTest {
    @Test
    fun `HttpFraming RFC9112に従いContentLength不足やchunked終端欠落やヘッダ競合を拒否する`() {
        val shortFixed = "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\n12345"
        assertThrows(HttpProtocolException::class.java) {
            HttpFraming.readResponse(
                input = ByteArrayInputStream(shortFixed.toByteArray(StandardCharsets.ISO_8859_1)),
                isHeadRequest = false,
                maxHeaderBytes = 4096,
                maxBodyBytes = 4096,
            )
        }

        val incompleteChunked = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n4\r\nWiki\r\n"
        assertThrows(HttpProtocolException::class.java) {
            HttpFraming.readResponse(
                input = ByteArrayInputStream(incompleteChunked.toByteArray(StandardCharsets.ISO_8859_1)),
                isHeadRequest = false,
                maxHeaderBytes = 4096,
                maxBodyBytes = 4096,
            )
        }

        val conflicting = "HTTP/1.1 200 OK\r\n" +
            "Content-Length: 4\r\n" +
            "Transfer-Encoding: chunked\r\n\r\n" +
            "4\r\nWiki\r\n0\r\n\r\n"
        assertThrows(HttpProtocolException::class.java) {
            HttpFraming.readResponse(
                input = ByteArrayInputStream(conflicting.toByteArray(StandardCharsets.ISO_8859_1)),
                isHeadRequest = false,
                maxHeaderBytes = 4096,
                maxBodyBytes = 4096,
            )
        }

        val duplicateDifferentCl = "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nContent-Length: 5\r\n\r\n1234"
        assertThrows(HttpProtocolException::class.java) {
            HttpFraming.readResponse(
                input = ByteArrayInputStream(duplicateDifferentCl.toByteArray(StandardCharsets.ISO_8859_1)),
                isHeadRequest = false,
                maxHeaderBytes = 4096,
                maxBodyBytes = 4096,
            )
        }
    }

    @Test
    fun `HttpFraming 正常なchunked応答とHTTP10のEOF終端応答を読み取れる`() {
        val validChunked = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n4\r\nWiki\r\n5\r\npedia\r\n0\r\n\r\n"
        val chunkedResponse = HttpFraming.readResponse(
            input = ByteArrayInputStream(validChunked.toByteArray(StandardCharsets.ISO_8859_1)),
            isHeadRequest = false,
            maxHeaderBytes = 4096,
            maxBodyBytes = 4096,
        )
        assertThat(chunkedResponse.bodyAsString()).isEqualTo("Wikipedia")

        val http10Response = HttpFraming.readResponse(
            input = ByteArrayInputStream(
                "HTTP/1.0 200 OK\r\nContent-Type: text/xml\r\n\r\n<root/>".toByteArray(StandardCharsets.ISO_8859_1),
            ),
            isHeadRequest = false,
            maxHeaderBytes = 4096,
            maxBodyBytes = 4096,
        )
        assertThat(http10Response.version).isEqualTo(HttpVersion.HTTP_1_0)
        assertThat(http10Response.bodyAsString()).isEqualTo("<root/>")
    }

    @Test
    fun `HttpFraming 100 Continue中間応答を読み飛ばして最終応答を取得し過多な1xxは拒否する`() {
        val withContinue = "HTTP/1.1 100 Continue\r\n\r\n" +
            "HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\ndone"
        val response = HttpFraming.readResponse(
            input = ByteArrayInputStream(withContinue.toByteArray(StandardCharsets.ISO_8859_1)),
            isHeadRequest = false,
            maxHeaderBytes = 4096,
            maxBodyBytes = 4096,
        )
        assertThat(response.statusCode).isEqualTo(200)
        assertThat(response.bodyAsString()).isEqualTo("done")

        val tooManyInterim = "HTTP/1.1 100 Continue\r\n\r\n".repeat(6) +
            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"
        assertThrows(HttpProtocolException::class.java) {
            HttpFraming.readResponse(
                input = ByteArrayInputStream(tooManyInterim.toByteArray(StandardCharsets.ISO_8859_1)),
                isHeadRequest = false,
                maxHeaderBytes = 4096,
                maxBodyBytes = 4096,
            )
        }
    }

    @Test
    fun `HttpServer パーセントエンコーディングされたパストラバーサル変種をすべて拒否する`() {
        assertThat(HttpServer.isSafeTargetPath("/description.xml")).isTrue()
        assertThat(HttpServer.isSafeTargetPath("/scpd/0.xml?v=1")).isTrue()
        assertThat(HttpServer.isSafeTargetPath("/../etc/passwd")).isFalse()
        assertThat(HttpServer.isSafeTargetPath("/%2e%2e/etc/passwd")).isFalse()
        assertThat(HttpServer.isSafeTargetPath("/%2e./etc/passwd")).isFalse()
        assertThat(HttpServer.isSafeTargetPath("/.%2e/etc/passwd")).isFalse()
        assertThat(HttpServer.isSafeTargetPath("/foo%2fbar")).isFalse()
        assertThat(HttpServer.isSafeTargetPath("/foo%5cbar")).isFalse()
        assertThat(HttpServer.isSafeTargetPath("/foo%00bar")).isFalse()
        assertThat(HttpServer.isSafeTargetPath("/foo%2")).isFalse()
        assertThat(HttpServer.isSafeTargetPath("http://127.0.0.1/description.xml")).isFalse()
    }

    @Test
    fun `HttpServer HTTP10要求にはHTTP10で応答しパストラバーサルと未対応メソッドを拒否する`() =
        runBlocking {
            val server = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 mmupnp-kt/0.0.1",
                readTimeout = 3.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 4096,
                maxBodyBytes = 4096,
                maxConcurrentConnections = 8,
                handler = { req ->
                    HttpResponse(
                        version = req.version,
                        statusCode = 200,
                        reasonPhrase = "OK",
                        headers = HttpHeaders.of("CONTENT-TYPE" to "text/xml; charset=\"utf-8\""),
                        body = "<ok/>".toByteArray(StandardCharsets.UTF_8),
                    )
                },
            )
            val port = server.start(this)
            try {
                val http10Response =
                    sendRawRequest(port, "GET /description.xml HTTP/1.0\r\nHost: 127.0.0.1:$port\r\n\r\n")
                assertThat(http10Response.version).isEqualTo(HttpVersion.HTTP_1_0)
                assertThat(http10Response.statusCode).isEqualTo(200)
                assertThat(http10Response.headers["Transfer-Encoding"]).isNull()
                assertThat(http10Response.bodyAsString()).isEqualTo("<ok/>")

                val traversalResponse =
                    sendRawRequest(port, "GET /../etc/passwd HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n")
                assertThat(traversalResponse.statusCode).isEqualTo(400)

                val postResponse =
                    sendRawRequest(port, "POST /description.xml HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n")
                assertThat(postResponse.statusCode).isEqualTo(405)
            } finally {
                server.stop()
            }
        }

    @Test
    fun `HttpClient リダイレクト先のURL検証を適用し不正な外部リダイレクトを拒否する`() =
        runBlocking {
            val server = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 mmupnp-kt/0.0.1",
                readTimeout = 3.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 4096,
                maxBodyBytes = 4096,
                maxConcurrentConnections = 8,
                handler = { req ->
                    when (req.target) {
                        "/ok-redirect" -> HttpResponse(
                            version = req.version,
                            statusCode = 302,
                            reasonPhrase = "Found",
                            headers = HttpHeaders.of("Location" to "/final"),
                        )

                        "/evil-redirect" -> HttpResponse(
                            version = req.version,
                            statusCode = 302,
                            reasonPhrase = "Found",
                            headers = HttpHeaders.of("Location" to "http://198.51.100.10/evil"),
                        )

                        "/final" -> HttpResponse(
                            version = req.version,
                            statusCode = 200,
                            reasonPhrase = "OK",
                            headers = HttpHeaders.of("Content-Type" to "text/plain"),
                            body = "reached".toByteArray(StandardCharsets.UTF_8),
                        )

                        else -> HttpServer.simpleErrorResponse(404, "Not Found")
                    }
                },
            )
            val port = server.start(this)
            val client = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 2.seconds,
                readTimeout = 2.seconds,
                totalTimeout = 5.seconds,
                maxRedirects = 2,
                maxHeaderBytes = 4096,
                maxBodyBytes = 4096,
                userAgent = "Test/1.0",
            )
            try {
                val ok = client.get("http://127.0.0.1:$port/ok-redirect")
                assertThat(ok.statusCode).isEqualTo(200)
                assertThat(ok.bodyAsString()).isEqualTo("reached")

                val thrown = runCatching {
                    client.get("http://127.0.0.1:$port/evil-redirect")
                }.exceptionOrNull()
                assertThat(thrown).isInstanceOf(TargetUrlValidationException::class.java)
            } finally {
                server.stop()
            }
        }

    @Test
    fun `HttpClient 読取全体期限の超過でタイムアウトしCoroutineキャンセル時にソケットを解放する`() =
        runBlocking {
            val stalledServer = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
            val port = stalledServer.localPort
            val acceptJob = launch(Dispatchers.IO) {
                while (!stalledServer.isClosed) {
                    val accepted = runCatching { stalledServer.accept() }.getOrNull() ?: break
                    launch(Dispatchers.IO) {
                        delay(5.seconds)
                        closeQuietly(accepted)
                    }
                }
            }
            val client = HttpClient(
                urlValidator = TargetUrlValidator(
                    policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                    allowLoopback = true,
                ),
                connectTimeout = 2.seconds,
                readTimeout = 2.seconds,
                totalTimeout = 250.milliseconds,
                maxRedirects = 0,
                maxHeaderBytes = 4096,
                maxBodyBytes = 4096,
                userAgent = "Test/1.0",
            )
            try {
                val timeoutError = runCatching {
                    client.get("http://127.0.0.1:$port/slow")
                }.exceptionOrNull()
                assertThat(timeoutError).isInstanceOf(SocketTimeoutException::class.java)

                val longClient = HttpClient(
                    urlValidator = TargetUrlValidator(
                        policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
                        allowLoopback = true,
                    ),
                    connectTimeout = 5.seconds,
                    readTimeout = 5.seconds,
                    totalTimeout = 5.seconds,
                    maxRedirects = 0,
                    maxHeaderBytes = 4096,
                    maxBodyBytes = 4096,
                    userAgent = "Test/1.0",
                )
                var cancelled = false
                val requestJob = launch {
                    try {
                        longClient.get("http://127.0.0.1:$port/hang")
                    } catch (_: CancellationException) {
                        cancelled = true
                    }
                }
                delay(100.milliseconds)
                requestJob.cancel()
                requestJob.join()
                assertThat(cancelled).isTrue()
            } finally {
                acceptJob.cancel()
                closeQuietly(stalledServer)
            }
        }

    @Test
    fun `HttpServer accept済みで処理未開始の状態で親がキャンセルされても接続ソケットを確実に閉じる`(): Unit =
        runBlocking {
            val clientDispatched = CompletableDeferred<Unit>()
            val pendingClientTasks = mutableListOf<Runnable>()
            var handlerExecuted = false
            // 接続処理コルーチンを実行せずキューに留めることで accept 済み・処理未開始の状態を再現する
            val holdingDispatcher = object : CoroutineDispatcher() {
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    synchronized(pendingClientTasks) {
                        pendingClientTasks.add(block)
                    }
                    clientDispatched.complete(Unit)
                }
            }

            val serverJob = SupervisorJob()
            val serverScope = CoroutineScope(Dispatchers.Default + serverJob)
            val server = HttpServer(
                port = 0,
                bindAddress = InetAddress.getLoopbackAddress(),
                serverHeader = "Test/1.0 UPnP/1.1 mmupnp-kt/0.0.1",
                readTimeout = 3.seconds,
                totalTimeout = 5.seconds,
                maxHeaderBytes = 4096,
                maxBodyBytes = 4096,
                maxConcurrentConnections = 8,
                handler = { req ->
                    handlerExecuted = true
                    HttpResponse(
                        version = req.version,
                        statusCode = 200,
                        reasonPhrase = "OK",
                        headers = HttpHeaders.EMPTY,
                    )
                },
                ioDispatcher = Dispatchers.IO,
                clientDispatcher = holdingDispatcher,
            )
            val port = server.start(serverScope)
            val clientSocket = Socket(InetAddress.getLoopbackAddress(), port)
            try {
                clientSocket.soTimeout = 3000
                withTimeout(3.seconds) { clientDispatched.await() }

                // 処理本体を一度も実行しないまま親スコープをキャンセルする
                serverJob.cancel()

                // 保留タスクを消化する前に、相手側ソケットで切断（EOF または接続リセット）が観測できること
                // SocketTimeoutException はタイムアウト未切断のため失敗として再送出する
                val disconnected = try {
                    clientSocket.getInputStream().read() == -1
                } catch (e: SocketTimeoutException) {
                    throw e
                } catch (_: SocketException) {
                    true
                }
                assertThat(disconnected).isTrue()
                assertThat(handlerExecuted).isFalse()

                // キューに残ったキャンセル済みタスクを消化してもハンドラ本体は実行されないこと
                val drained = synchronized(pendingClientTasks) {
                    val copy = pendingClientTasks.toList()
                    pendingClientTasks.clear()
                    copy
                }
                drained.forEach { it.run() }
                serverJob.join()
                assertThat(handlerExecuted).isFalse()
            } finally {
                closeQuietly(clientSocket)
                server.stop()
                serverJob.cancel()
            }
        }

    private fun sendRawRequest(
        port: Int,
        rawRequest: String,
    ): HttpResponse {
        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            socket.soTimeout = 3000
            socket.getOutputStream().write(rawRequest.toByteArray(StandardCharsets.ISO_8859_1))
            socket.getOutputStream().flush()
            return HttpFraming.readResponse(
                input = socket.getInputStream(),
                isHeadRequest = false,
                maxHeaderBytes = 4096,
                maxBodyBytes = 4096,
            )
        }
    }
}
