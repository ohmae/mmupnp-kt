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

import net.mm2d.mmupnp.internal.http.HttpHeaders
import net.mm2d.mmupnp.internal.http.HttpServer
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * SSDP（HTTP-over-UDP）メッセージ表現およびパース／生成ユーティリティ。
 */
internal sealed interface SsdpMessage {
    val headers: HttpHeaders
    val remoteAddress: InetAddress?
    val remotePort: Int

    val location: String?
        get() = headers["LOCATION"]?.trim()?.takeIf { it.isNotEmpty() }

    val usn: String?
        get() = headers["USN"]?.trim()?.takeIf { it.isNotEmpty() }

    val udn: String?
        get() = extractUdn(usn)

    val nt: String?
        get() = headers["NT"]?.trim()?.takeIf { it.isNotEmpty() }

    val nts: String?
        get() = headers["NTS"]?.trim()?.takeIf { it.isNotEmpty() }

    val st: String?
        get() = headers["ST"]?.trim()?.takeIf { it.isNotEmpty() }

    val bootId: Int?
        get() = parseBootId(headers["BOOTID.UPNP.ORG"])

    fun nextBootId(): Int? {
        val current = bootId ?: return null
        return parseBootId(headers["NEXTBOOTID.UPNP.ORG"])?.takeIf { it > current }
    }

    val configId: Int?
        get() = headers["CONFIGID.UPNP.ORG"]?.trim()?.toIntOrNull()

    val cacheControlMaxAge: Duration?
        get() = parseMaxAge(headers["CACHE-CONTROL"])

    val mx: Duration?
        get() = headers["MX"]?.trim()?.toIntOrNull()?.coerceIn(1, 5)?.seconds

    /**
     * SSDP リクエスト（`M-SEARCH` / `NOTIFY`）。
     */
    data class Request(
        val method: String,
        override val headers: HttpHeaders,
        override val remoteAddress: InetAddress? = null,
        override val remotePort: Int = 0,
    ) : SsdpMessage

    /**
     * SSDP レスポンス（`HTTP/1.1 200 OK` 等）。
     */
    data class Response(
        val statusCode: Int,
        override val headers: HttpHeaders,
        override val remoteAddress: InetAddress? = null,
        override val remotePort: Int = 0,
    ) : SsdpMessage

    companion object {
        private fun parseBootId(
            value: String?,
        ): Int? =
            value?.trim()?.takeIf { digits -> digits.all { it in '0'..'9' } }?.toIntOrNull()

        const val MULTICAST_ADDRESS_V4: String = "239.255.255.250"
        const val MULTICAST_PORT: Int = 1900
        const val ROOT_DEVICE: String = "upnp:rootdevice"
        const val SSDP_ALL: String = "ssdp:all"
        const val NTS_ALIVE: String = "ssdp:alive"
        const val NTS_BYEBYE: String = "ssdp:byebye"
        const val NTS_UPDATE: String = "ssdp:update"

        private val MAX_AGE_REGEX: Regex = Regex("max-age\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE)
        private val WHITESPACE_REGEX: Regex = Regex("\\s+")

        /**
         * UDP パケットのバイト列を SSDP メッセージへパースする。不正なパケットは `null` を返す。
         *
         * 実機ルーター・家電の中には先頭に空行を含むパケットや、ステータス行に複数の空白を含む
         * （例: `HTTP/1.1  200 OK`）パケットを送る機器があるため、寛容に解釈する。
         */
        fun parse(
            data: ByteArray,
            length: Int = data.size,
            remoteAddress: InetAddress? = null,
            remotePort: Int = 0,
        ): SsdpMessage? {
            if (length <= 0) {
                return null
            }
            val text = String(data, 0, length, StandardCharsets.ISO_8859_1)
            val lines = text.split("\r\n", "\n")
            val startIndex = lines.indexOfFirst { it.trim().isNotEmpty() }
            if (startIndex < 0) {
                return null
            }
            val startLine = lines[startIndex].trim()
            val entries = mutableListOf<Pair<String, String>>()
            for (i in (startIndex + 1) until lines.size) {
                val line = lines[i]
                if (line.isEmpty()) {
                    break
                }
                val colon = line.indexOf(':')
                if (colon <= 0) {
                    continue
                }
                val name = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                if (name.isNotEmpty()) {
                    entries.add(name to value)
                }
            }
            val headers = HttpHeaders.fromList(entries)
            return if (startLine.startsWith("HTTP/", ignoreCase = true)) {
                val parts = startLine.split(WHITESPACE_REGEX)
                val statusCode = parts.getOrNull(1)?.toIntOrNull() ?: return null
                Response(
                    statusCode = statusCode,
                    headers = headers,
                    remoteAddress = remoteAddress,
                    remotePort = remotePort,
                )
            } else {
                val method = startLine.split(WHITESPACE_REGEX).firstOrNull()?.uppercase().orEmpty()
                if (method.isEmpty()) {
                    return null
                }
                Request(
                    method = method,
                    headers = headers,
                    remoteAddress = remoteAddress,
                    remotePort = remotePort,
                )
            }
        }

        /**
         * `M-SEARCH` リクエストパケットを生成する。
         */
        fun buildSearchRequest(
            st: String,
            mx: Duration,
            userAgent: String,
            multicastPort: Int = MULTICAST_PORT,
        ): ByteArray {
            val mxSeconds = mx.inWholeSeconds.coerceIn(1L, 5L)
            val headers = HttpHeaders.of(
                "HOST" to "$MULTICAST_ADDRESS_V4:$multicastPort",
                "MAN" to "\"ssdp:discover\"",
                "MX" to mxSeconds.toString(),
                "ST" to st,
                "USER-AGENT" to userAgent,
            )
            val builder = StringBuilder()
            builder.append("M-SEARCH * HTTP/1.1\r\n")
            headers.appendTo(builder)
            builder.append("\r\n")
            return builder.toString().toByteArray(StandardCharsets.ISO_8859_1)
        }

        /**
         * `NOTIFY` (`ssdp:alive`) 広告パケットを生成する。
         */
        fun buildNotifyAlive(
            location: String,
            nt: String,
            usn: String,
            maxAge: Duration,
            server: String,
            bootId: Int,
            configId: Int,
            multicastPort: Int = MULTICAST_PORT,
        ): ByteArray {
            val maxAgeSeconds = maxAge.inWholeSeconds.coerceAtLeast(1L)
            val headers = HttpHeaders.of(
                "HOST" to "$MULTICAST_ADDRESS_V4:$multicastPort",
                "CACHE-CONTROL" to "max-age=$maxAgeSeconds",
                "LOCATION" to location,
                "NT" to nt,
                "NTS" to NTS_ALIVE,
                "SERVER" to server,
                "USN" to usn,
                "BOOTID.UPNP.ORG" to bootId.toString(),
                "CONFIGID.UPNP.ORG" to configId.toString(),
            )
            val builder = StringBuilder()
            builder.append("NOTIFY * HTTP/1.1\r\n")
            headers.appendTo(builder)
            builder.append("\r\n")
            return builder.toString().toByteArray(StandardCharsets.ISO_8859_1)
        }

        /**
         * `NOTIFY` (`ssdp:byebye`) 終了通知パケットを生成する。
         */
        fun buildNotifyByebye(
            nt: String,
            usn: String,
            bootId: Int,
            configId: Int,
            multicastPort: Int = MULTICAST_PORT,
        ): ByteArray {
            val headers = HttpHeaders.of(
                "HOST" to "$MULTICAST_ADDRESS_V4:$multicastPort",
                "NT" to nt,
                "NTS" to NTS_BYEBYE,
                "USN" to usn,
                "BOOTID.UPNP.ORG" to bootId.toString(),
                "CONFIGID.UPNP.ORG" to configId.toString(),
            )
            val builder = StringBuilder()
            builder.append("NOTIFY * HTTP/1.1\r\n")
            headers.appendTo(builder)
            builder.append("\r\n")
            return builder.toString().toByteArray(StandardCharsets.ISO_8859_1)
        }

        /**
         * `M-SEARCH` への `HTTP/1.1 200 OK` 応答パケットを生成する。
         */
        fun buildSearchResponse(
            location: String,
            st: String,
            usn: String,
            maxAge: Duration,
            server: String,
            bootId: Int,
            configId: Int,
        ): ByteArray {
            val maxAgeSeconds = maxAge.inWholeSeconds.coerceAtLeast(1L)
            val headers = HttpHeaders.of(
                "CACHE-CONTROL" to "max-age=$maxAgeSeconds",
                "DATE" to HttpServer.httpDateNow(),
                "EXT" to "",
                "LOCATION" to location,
                "SERVER" to server,
                "ST" to st,
                "USN" to usn,
                "BOOTID.UPNP.ORG" to bootId.toString(),
                "CONFIGID.UPNP.ORG" to configId.toString(),
            )
            val builder = StringBuilder()
            builder.append("HTTP/1.1 200 OK\r\n")
            headers.appendTo(builder)
            builder.append("\r\n")
            return builder.toString().toByteArray(StandardCharsets.ISO_8859_1)
        }

        internal fun extractUdn(
            usn: String?,
        ): String? {
            if (usn.isNullOrBlank()) {
                return null
            }
            val delimiter = usn.indexOf("::")
            val candidate = if (delimiter >= 0) usn.substring(0, delimiter) else usn
            return candidate.trim().takeIf { it.isNotEmpty() }
        }

        internal fun parseMaxAge(
            cacheControl: String?,
        ): Duration? {
            if (cacheControl.isNullOrBlank()) {
                return null
            }
            val match = MAX_AGE_REGEX.find(cacheControl) ?: return null
            val seconds = match.groupValues[1].toLongOrNull() ?: return null
            return seconds.coerceAtLeast(1L).seconds
        }
    }
}
