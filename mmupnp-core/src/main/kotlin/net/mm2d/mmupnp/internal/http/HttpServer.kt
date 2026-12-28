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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import net.mm2d.mmupnp.internal.net.closeQuietly
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * DeviceHost 向けの軽量 HTTP サーバー。
 *
 * UDA 1.1 §2.1・§2.11 に従い、HTTP/1.0 要求には HTTP/1.0（非 chunked）で応答して接続を閉じる。
 * 同時接続数上限、ヘッダ／ボディサイズ上限、パストラバーサル防止、および読取全体期限を適用する。
 */
internal class HttpServer(
    private val port: Int,
    private val bindAddress: InetAddress? = null,
    private val serverHeader: String,
    private val readTimeout: Duration,
    private val totalTimeout: Duration,
    private val maxHeaderBytes: Int,
    private val maxBodyBytes: Int,
    private val maxConcurrentConnections: Int,
    private val allowedMethods: Set<String> = DEFAULT_ALLOWED_METHODS,
    private val handler: suspend (HttpRequest) -> HttpResponse,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clientDispatcher: CoroutineDispatcher = ioDispatcher,
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val activeClientsLock: Any = Any()
    private val activeClients: MutableSet<Socket> = mutableSetOf()

    /**
     * バインドされた待受ポート番号（起動前は `null`）。
     */
    val localPort: Int?
        get() = serverSocket?.localPort

    /**
     * サーバーを起動し、指定スコープ上で接続受付を開始する。
     */
    fun start(
        scope: CoroutineScope,
    ): Int {
        val socket = ServerSocket()
        try {
            socket.reuseAddress = true
            val address = if (bindAddress != null) {
                InetSocketAddress(bindAddress, port)
            } else {
                InetSocketAddress(port)
            }
            socket.bind(address, 50)
            serverSocket = socket
        } catch (e: Throwable) {
            closeQuietly(socket)
            throw e
        }

        val semaphore = Semaphore(maxConcurrentConnections)
        acceptJob = scope.launch(ioDispatcher) {
            val cancelWatcher = launch(Dispatchers.Unconfined) {
                try {
                    awaitCancellation()
                } finally {
                    closeQuietly(socket)
                    closeAllClients()
                }
            }
            try {
                while (isActive && !socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    if (!isActive || !semaphore.tryAcquire()) {
                        closeQuietly(client)
                        continue
                    }
                    synchronized(activeClientsLock) {
                        activeClients.add(client)
                    }
                    var handedOff = false
                    try {
                        val clientJob = launch(clientDispatcher) {
                            var afterClose: (() -> Unit)? = null
                            try {
                                afterClose = handleClient(client)
                            } finally {
                                closeClient(client)
                            }
                            afterClose?.invoke()
                        }
                        clientJob.invokeOnCompletion {
                            closeClient(client)
                            semaphore.release()
                        }
                        handedOff = true
                    } finally {
                        if (!handedOff) {
                            closeClient(client)
                            semaphore.release()
                        }
                    }
                }
            } finally {
                cancelWatcher.cancel()
                closeQuietly(socket)
                closeAllClients()
            }
        }
        return socket.localPort
    }

    /**
     * サーバーを停止し、待受ソケットをクローズする。
     */
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        closeQuietly(serverSocket)
        serverSocket = null
        closeAllClients()
    }

    private fun closeClient(
        client: Socket,
    ) {
        synchronized(activeClientsLock) {
            activeClients.remove(client)
        }
        closeQuietly(client)
    }

    private fun closeAllClients() {
        val snapshot = synchronized(activeClientsLock) {
            val copy = activeClients.toList()
            activeClients.clear()
            copy
        }
        snapshot.forEach { closeQuietly(it) }
    }

    private suspend fun handleClient(
        client: Socket,
    ): (() -> Unit)? {
        val cancelWatcher = CoroutineScope(currentCoroutineContext()).launch(Dispatchers.Unconfined) {
            try {
                awaitCancellation()
            } finally {
                closeQuietly(client)
            }
        }
        try {
            val startedAt = TimeSource.Monotonic.markNow()
            val deadline = DeadlineGuard(
                startedAt = startedAt,
                totalTimeout = totalTimeout,
                perReadTimeout = readTimeout,
                setSocketTimeoutMillis = { millis -> client.soTimeout = millis },
            )
            val input = BufferedInputStream(client.getInputStream())
            val request = try {
                HttpFraming.readRequest(
                    input = input,
                    maxHeaderBytes = maxHeaderBytes,
                    maxBodyBytes = maxBodyBytes,
                    deadline = deadline,
                )
            } catch (_: HttpProtocolException) {
                writeResponse(
                    socket = client,
                    requestVersion = HttpVersion.HTTP_1_1,
                    isHead = false,
                    response = simpleErrorResponse(
                        statusCode = 400,
                        reasonPhrase = "Bad Request",
                    ),
                )
                return null
            }

            val response = if (!isSafeTargetPath(request.target)) {
                simpleErrorResponse(
                    statusCode = 400,
                    reasonPhrase = "Bad Request",
                )
            } else if (request.method !in allowedMethods) {
                simpleErrorResponse(
                    statusCode = 405,
                    reasonPhrase = "Method Not Allowed",
                )
            } else {
                handler(request)
            }
            val callback = response.onAfterClose
            return try {
                writeResponse(
                    socket = client,
                    requestVersion = request.version,
                    isHead = request.method == "HEAD",
                    response = response,
                )
                if (callback != null) {
                    { callback(true) }
                } else {
                    null
                }
            } catch (_: Exception) {
                if (callback != null) {
                    { callback(false) }
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            // 接続切断やタイムアウト時は静かにクローズする
            return null
        } finally {
            cancelWatcher.cancel()
        }
    }

    private fun writeResponse(
        socket: Socket,
        requestVersion: HttpVersion,
        isHead: Boolean,
        response: HttpResponse,
    ) {
        // UDA 1.1 §2.1・§2.11: HTTP/1.0 要求には HTTP/1.0（非 chunked）で応答する
        val wireVersion = if (requestVersion == HttpVersion.HTTP_1_0) {
            HttpVersion.HTTP_1_0
        } else {
            HttpVersion.HTTP_1_1
        }
        val headers = buildList {
            for (entry in response.headers.entries) {
                if (!entry.first.equals("Transfer-Encoding", ignoreCase = true) &&
                    !entry.first.equals("Content-Length", ignoreCase = true) &&
                    !entry.first.equals("Connection", ignoreCase = true)
                ) {
                    add(entry)
                }
            }
            if (!response.headers.contains("DATE")) {
                add("DATE" to httpDateNow())
            }
            if (!response.headers.contains("SERVER")) {
                add("SERVER" to serverHeader)
            }
            add("CONTENT-LENGTH" to response.body.size.toString())
            if (wireVersion == HttpVersion.HTTP_1_1) {
                add("CONNECTION" to "close")
            }
        }
        val wireHeaders = HttpHeaders.fromList(headers)
        wireHeaders.validateForWire()
        HttpHeaders.validateHeaderValue(response.reasonPhrase)
        val headerBuilder = StringBuilder()
        headerBuilder
            .append(wireVersion.wireValue)
            .append(' ')
            .append(response.statusCode)
            .append(' ')
            .append(response.reasonPhrase)
            .append("\r\n")
        wireHeaders.appendTo(headerBuilder)
        headerBuilder.append("\r\n")

        val output = socket.getOutputStream()
        output.write(headerBuilder.toString().toByteArray(StandardCharsets.ISO_8859_1))
        if (!isHead && response.body.isNotEmpty()) {
            output.write(response.body)
        }
        output.flush()
    }

    companion object {
        private val HTTP_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.RFC_1123_DATE_TIME
        private val DEFAULT_ALLOWED_METHODS: Set<String> = setOf("GET", "HEAD")

        internal fun httpDateNow(): String =
            ZonedDateTime.now(ZoneOffset.UTC).format(HTTP_DATE_FORMATTER)

        internal fun isSafeTargetPath(
            target: String,
        ): Boolean {
            if (!target.startsWith('/')) {
                return false
            }
            val pathOnly = target.substringBefore('?')
            return isSafePath(pathOnly)
        }

        /**
         * クエリを除いたパス文字列が HTTP サーバーで安全に受理できる形式かを検証する。
         *
         * [net.mm2d.mmupnp.internal.xml.DescriptionGenerator] の配信パス検証とも共有し、
         * 登録時とリクエスト受付時の判定を一致させる。
         */
        internal fun isSafePath(
            path: String,
        ): Boolean {
            if (!path.startsWith('/')) {
                return false
            }
            if ('\u0000' in path || '\\' in path) {
                return false
            }
            val decoded = decodePercentPath(path) ?: return false
            if ('\u0000' in decoded || '\\' in decoded) {
                return false
            }
            // エンコードされたスラッシュ（%2F）やバックスラッシュ（%5C）による境界回避も拒否する
            val lower = path.lowercase()
            if ("%2f" in lower || "%5c" in lower || "%00" in lower) {
                return false
            }
            val rawSegments = path.split('/')
            val decodedSegments = decoded.split('/')
            return rawSegments.none { it == ".." } && decodedSegments.none { it == ".." }
        }

        private fun decodePercentPath(
            path: String,
        ): String? {
            if ('%' !in path) {
                return path
            }
            val builder = StringBuilder(path.length)
            var i = 0
            while (i < path.length) {
                val ch = path[i]
                if (ch != '%') {
                    builder.append(ch)
                    i++
                    continue
                }
                if (i + 2 >= path.length) {
                    return null
                }
                val hi = path[i + 1].digitToIntOrNull(16) ?: return null
                val lo = path[i + 2].digitToIntOrNull(16) ?: return null
                builder.append(((hi shl 4) or lo).toChar())
                i += 3
            }
            return builder.toString()
        }

        internal fun simpleErrorResponse(
            statusCode: Int,
            reasonPhrase: String,
        ): HttpResponse =
            HttpResponse(
                version = HttpVersion.HTTP_1_1,
                statusCode = statusCode,
                reasonPhrase = reasonPhrase,
                headers = HttpHeaders.of("CONTENT-TYPE" to "text/plain; charset=\"utf-8\""),
                body = reasonPhrase.toByteArray(StandardCharsets.UTF_8),
            )
    }
}
