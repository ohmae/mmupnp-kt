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
        request(
            method = "GET",
            url = url,
            followRedirects = true,
            sourceInterface = sourceInterface,
        )

    /**
     * 稼働中インターフェース候補を用いて URL を検証しながら HTTP GET リクエストを送信する。
     */
    suspend fun getForInterfaces(
        url: String,
        candidates: List<NetworkInterfaceInfo>,
    ): HttpResponse =
        requestWithValidator(
            method = "GET",
            url = url,
            headers = HttpHeaders.EMPTY,
            body = ByteArray(0),
            followRedirects = true,
            includeUserAgent = true,
            validateUrl = { targetUrl ->
                urlValidator.validateForInterfaces(
                    url = targetUrl,
                    candidates = candidates,
                ).first
            },
        )

    /**
     * 指定した URL に対して任意の HTTP メソッド・ヘッダ・ボディでリクエストを送信する。
     */
    suspend fun request(
        method: String,
        url: String,
        headers: HttpHeaders = HttpHeaders.EMPTY,
        body: ByteArray = ByteArray(0),
        followRedirects: Boolean = false,
        sourceInterface: NetworkInterfaceInfo? = null,
        includeUserAgent: Boolean = true,
    ): HttpResponse =
        requestWithValidator(
            method = method,
            url = url,
            headers = headers,
            body = body,
            followRedirects = followRedirects,
            includeUserAgent = includeUserAgent,
            validateUrl = { targetUrl ->
                urlValidator.validate(
                    url = targetUrl,
                    sourceInterface = sourceInterface,
                )
            },
        )

    private suspend fun requestWithValidator(
        method: String,
        url: String,
        headers: HttpHeaders,
        body: ByteArray,
        followRedirects: Boolean,
        includeUserAgent: Boolean,
        validateUrl: (String) -> ValidatedEndpoint,
    ): HttpResponse =
        withContext(ioDispatcher) {
            val startedAt = TimeSource.Monotonic.markNow()
            var currentUrl = url
            var redirectCount = 0

            while (true) {
                val endpoint = validateUrl(currentUrl)
                val response = executeSingleHop(
                    method = method,
                    endpoint = endpoint,
                    extraHeaders = headers,
                    body = body,
                    includeUserAgent = includeUserAgent,
                    startedAt = startedAt,
                )
                if (!followRedirects || !isRedirectStatus(response.statusCode)) {
                    return@withContext response.copy(finalUrl = endpoint.uri.toString())
                }
                val location = response.headers["Location"]?.takeIf { it.isNotBlank() }
                    ?: return@withContext response.copy(finalUrl = endpoint.uri.toString())
                if (redirectCount >= maxRedirects) {
                    throw HttpProtocolException("Redirect limit exceeded: $maxRedirects")
                }
                redirectCount++
                currentUrl = try {
                    endpoint.uri.resolve(location.trim()).toString()
                } catch (e: IllegalArgumentException) {
                    throw HttpProtocolException("Invalid redirect Location: $location", e)
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        }

    /**
     * すでに接続先検証を終えた [ValidatedEndpoint] に対して単一ホップの HTTP リクエストを送信する。
     *
     * DeviceHost からの GENA `NOTIFY` 配信など、独自の厳格な検証規則を通過した宛先へ直接接続する用途に使う。
     */
    suspend fun requestValidated(
        method: String,
        endpoint: ValidatedEndpoint,
        headers: HttpHeaders = HttpHeaders.EMPTY,
        body: ByteArray = ByteArray(0),
        includeUserAgent: Boolean = false,
    ): HttpResponse =
        withContext(ioDispatcher) {
            val startedAt = TimeSource.Monotonic.markNow()
            executeSingleHop(
                method = method,
                endpoint = endpoint,
                extraHeaders = headers,
                body = body,
                includeUserAgent = includeUserAgent,
                startedAt = startedAt,
            ).copy(finalUrl = endpoint.uri.toString())
        }

    private suspend fun executeSingleHop(
        method: String,
        endpoint: ValidatedEndpoint,
        extraHeaders: HttpHeaders,
        body: ByteArray,
        includeUserAgent: Boolean,
        startedAt: TimeSource.Monotonic.ValueTimeMark,
    ): HttpResponse {
        // ソケット接続前にリクエストラインおよび全ヘッダを検証し、改行・制御文字混入を送信前に拒否する
        val headerBytes = buildRequestHeaderBytes(
            method = method,
            endpoint = endpoint,
            extraHeaders = extraHeaders,
            bodyLength = body.size,
            includeUserAgent = includeUserAgent,
        )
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

            val output = socket.getOutputStream()
            output.write(headerBytes)
            if (body.isNotEmpty()) {
                output.write(body)
            }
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

    private fun buildRequestHeaderBytes(
        method: String,
        endpoint: ValidatedEndpoint,
        extraHeaders: HttpHeaders,
        bodyLength: Int,
        includeUserAgent: Boolean,
    ): ByteArray {
        HttpHeaders.validateStartLineToken(method, "method")
        HttpHeaders.validateStartLineToken(endpoint.requestTarget, "request-target")
        val merged = buildList {
            add("HOST" to endpoint.hostHeader)
            if (includeUserAgent && !extraHeaders.contains("USER-AGENT") && userAgent.isNotEmpty()) {
                add("USER-AGENT" to userAgent)
            }
            for ([name, value] in extraHeaders.entries) {
                if (!name.equals("HOST", ignoreCase = true) &&
                    !name.equals("CONNECTION", ignoreCase = true) &&
                    !name.equals("CONTENT-LENGTH", ignoreCase = true) &&
                    !name.equals("TRANSFER-ENCODING", ignoreCase = true)
                ) {
                    add(name to value)
                }
            }
            if (bodyLength > 0 || method.equals("POST", ignoreCase = true)) {
                add("CONTENT-LENGTH" to bodyLength.toString())
            }
            add("CONNECTION" to "close")
        }
        val wireHeaders = HttpHeaders.fromList(merged)
        wireHeaders.validateForWire()
        val builder = StringBuilder()
        builder.append(method).append(' ').append(endpoint.requestTarget).append(" HTTP/1.1\r\n")
        wireHeaders.appendTo(builder)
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
