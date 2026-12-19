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

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.mm2d.mmupnp.internal.net.NetworkInterfaceInfo
import net.mm2d.mmupnp.internal.net.TargetUrlValidator
import net.mm2d.mmupnp.internal.net.ValidatedEndpoint
import net.mm2d.mmupnp.internal.net.withCancellableResource
import java.io.BufferedInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * LAN 内平文 HTTP（HTTP/1.1 および HTTP/1.0 応答対応）用の軽量クライアント。
 *
 * 接続前に [TargetUrlValidator] で名前解決後の IP アドレスを検証し、
 * 検証済みの IP アドレスへ直接接続することで DNS リバインディングを防ぐ。
 * Coroutine キャンセル時はソケットを即座にクローズしてブロッキング I/O を解放する。
 */
internal class HttpClient(
    private val urlValidator: TargetUrlValidator,
    private val connectTimeout: Duration,
    private val readTimeout: Duration,
    private val totalTimeout: Duration,
    private val maxRedirects: Int,
    private val maxHeaderBytes: Int,
    private val maxBodyBytes: Int,
    private val userAgent: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * 指定した URL に対して HTTP GET リクエストを送信し、レスポンスを返す。
     */
    suspend fun get(
        url: String,
        sourceInterface: NetworkInterfaceInfo? = null,
    ): HttpResponse =
        execute(
            method = "GET",
            url = url,
            sourceInterface = sourceInterface,
        )

    private suspend fun execute(
        method: String,
        url: String,
        sourceInterface: NetworkInterfaceInfo?,
    ): HttpResponse =
        withContext(ioDispatcher) {
            val startedAt = TimeSource.Monotonic.markNow()
            var currentUrl = url
            var redirectCount = 0

            while (true) {
                val endpoint = urlValidator.validate(
                    url = currentUrl,
                    sourceInterface = sourceInterface,
                )
                val response = executeSingleHop(
                    method = method,
                    endpoint = endpoint,
                    startedAt = startedAt,
                )
                if (!isRedirectStatus(response.statusCode)) {
                    return@withContext response.copy(finalUrl = endpoint.uri.toString())
                }
                val location = response.headers["Location"]?.takeIf { it.isNotBlank() }
                    ?: return@withContext response.copy(finalUrl = endpoint.uri.toString())
                if (redirectCount >= maxRedirects) {
                    throw HttpProtocolException("Redirect limit exceeded: $maxRedirects")
                }
                redirectCount++
                currentUrl = endpoint.uri.resolve(location).toString()
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        }

    private suspend fun executeSingleHop(
        method: String,
        endpoint: ValidatedEndpoint,
        startedAt: TimeSource.Monotonic.ValueTimeMark,
    ): HttpResponse {
        val socket = Socket()
        return withCancellableResource(
            resource = socket,
            dispatcher = ioDispatcher,
        ) {
            val remainingForConnect = totalTimeout - startedAt.elapsedNow()
            if (remainingForConnect <= Duration.ZERO) {
                throw HttpProtocolException("HTTP request exceeded total timeout before connect")
            }
            val effectiveConnect = minOf(connectTimeout, remainingForConnect)
            val connectMillis = effectiveConnect.inWholeMilliseconds
                .coerceIn(1L, Int.MAX_VALUE.toLong())
                .toInt()
            socket.connect(
                InetSocketAddress(endpoint.address, endpoint.port),
                connectMillis,
            )

            val requestBytes = buildRequestBytes(
                method = method,
                endpoint = endpoint,
            )
            val output = socket.getOutputStream()
            output.write(requestBytes)
            output.flush()

            val deadline = DeadlineGuard(
                startedAt = startedAt,
                totalTimeout = totalTimeout,
                perReadTimeout = readTimeout,
                setSocketTimeoutMillis = { millis -> socket.soTimeout = millis },
            )
            val input = BufferedInputStream(socket.getInputStream())
            HttpFraming.readResponse(
                input = input,
                isHeadRequest = method.equals("HEAD", ignoreCase = true),
                maxHeaderBytes = maxHeaderBytes,
                maxBodyBytes = maxBodyBytes,
                deadline = deadline,
            )
        }
    }

    private fun buildRequestBytes(
        method: String,
        endpoint: ValidatedEndpoint,
    ): ByteArray {
        val headers = HttpHeaders.of(
            "HOST" to endpoint.hostHeader,
            "USER-AGENT" to userAgent,
            "CONNECTION" to "close",
        )
        val builder = StringBuilder()
        builder.append(method).append(' ').append(endpoint.requestTarget).append(" HTTP/1.1\r\n")
        headers.appendTo(builder)
        builder.append("\r\n")
        return builder.toString().toByteArray(StandardCharsets.ISO_8859_1)
    }

    private fun isRedirectStatus(
        statusCode: Int,
    ): Boolean =
        statusCode == 301 ||
            statusCode == 302 ||
            statusCode == 303 ||
            statusCode == 307 ||
            statusCode == 308
}
