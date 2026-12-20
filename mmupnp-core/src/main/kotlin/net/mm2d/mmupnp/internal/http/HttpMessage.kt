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

import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * HTTP プロトコル違反や不完全なフレーミングを検出した際に送出される例外。
 */
internal class HttpProtocolException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * HTTP プロトコルバージョン。
 */
internal enum class HttpVersion(
    val wireValue: String,
) {
    HTTP_1_0("HTTP/1.0"),
    HTTP_1_1("HTTP/1.1"),
    ;

    companion object {
        fun parse(
            value: String,
        ): HttpVersion =
            when (value.uppercase()) {
                "HTTP/1.0" -> HTTP_1_0
                "HTTP/1.1" -> HTTP_1_1
                else -> throw HttpProtocolException("Unsupported HTTP version: $value")
            }
    }
}

/**
 * HTTP リクエストメッセージ。
 */
internal data class HttpRequest(
    val method: String,
    val target: String,
    val version: HttpVersion,
    val headers: HttpHeaders,
    val body: ByteArray = ByteArray(0),
) {
    /**
     * `Content-Type` の `charset` パラメータ（未指定・不正時は UTF-8）でボディを文字列へ復号する。
     */
    fun bodyAsString(): String {
        val charset = HttpResponse.resolveCharset(headers["Content-Type"])
        return String(body, charset)
    }

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is HttpRequest) return false
        return method == other.method &&
            target == other.target &&
            version == other.version &&
            headers == other.headers &&
            body.contentEquals(other.body)
    }

    override fun hashCode(): Int {
        var result = method.hashCode()
        result = 31 * result + target.hashCode()
        result = 31 * result + version.hashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + body.contentHashCode()
        return result
    }
}

/**
 * HTTP レスポンスメッセージ。
 */
internal data class HttpResponse(
    val version: HttpVersion,
    val statusCode: Int,
    val reasonPhrase: String,
    val headers: HttpHeaders,
    val body: ByteArray = ByteArray(0),
    val finalUrl: String = "",
    val onAfterClose: ((Boolean) -> Unit)? = null,
) {
    /**
     * `Content-Type` の `charset` パラメータ（未指定・不正時は UTF-8）でボディを文字列へ復号する。
     */
    fun bodyAsString(): String {
        val charset = resolveCharset(headers["Content-Type"])
        return String(body, charset)
    }

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is HttpResponse) return false
        return version == other.version &&
            statusCode == other.statusCode &&
            reasonPhrase == other.reasonPhrase &&
            headers == other.headers &&
            body.contentEquals(other.body) &&
            finalUrl == other.finalUrl
    }

    override fun hashCode(): Int {
        var result = version.hashCode()
        result = 31 * result + statusCode
        result = 31 * result + reasonPhrase.hashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + body.contentHashCode()
        result = 31 * result + finalUrl.hashCode()
        return result
    }

    companion object {
        internal fun resolveCharset(
            contentType: String?,
        ): Charset {
            if (contentType == null) {
                return StandardCharsets.UTF_8
            }
            val match = CHARSET_REGEX.find(contentType) ?: return StandardCharsets.UTF_8
            val name = match.groupValues[1].trim().trim('"', '\'')
            return runCatching { Charset.forName(name) }.getOrDefault(StandardCharsets.UTF_8)
        }

        private val CHARSET_REGEX: Regex = Regex("charset\\s*=\\s*([^;\\s]+)", RegexOption.IGNORE_CASE)
    }
}
