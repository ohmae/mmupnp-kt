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

    /**
     * XML ボディを文字列へ復号する。
     *
     * `Content-Type` に有効な `charset` がある場合はそれを優先し、未指定時は BOM または
     * XML 宣言の `encoding` 属性（Shift_JIS 等）を検出して復号する。
     */
    fun bodyAsXmlString(): String =
        HttpResponse.decodeXmlBody(body, headers["Content-Type"])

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

    /**
     * XML ボディを文字列へ復号する。
     *
     * `Content-Type` に有効な `charset` がある場合はそれを優先し、未指定時は BOM または
     * XML 宣言の `encoding` 属性（国内レコーダー・TV 実機の Shift_JIS 等）を検出して復号する。
     */
    fun bodyAsXmlString(): String =
        decodeXmlBody(body, headers["Content-Type"])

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
        ): Charset =
            extractExplicitCharset(contentType) ?: StandardCharsets.UTF_8

        /**
         * HTTP `Content-Type`・BOM・XML 宣言の `encoding` 属性から文字コードを判定して XML を復号する。
         *
         * 実機（特に国内レコーダー・TV 等）では `Content-Type: text/xml`（charset 省略）のまま
         * `<?xml version="1.0" encoding="Shift_JIS"?>` などを返す場合があるため、
         * 明示 charset がない場合に限り BOM と XML 宣言を参照する。
         */
        internal fun decodeXmlBody(
            body: ByteArray,
            contentType: String?,
        ): String {
            if (body.isEmpty()) {
                return ""
            }
            val explicit = extractExplicitCharset(contentType)
            if (explicit != null) {
                return String(body, explicit)
            }
            val bomCharset = detectBomCharset(body)
            if (bomCharset != null) {
                return String(body, bomCharset)
            }
            val xmlDeclared = detectXmlDeclaredCharset(body)
            return String(body, xmlDeclared ?: StandardCharsets.UTF_8)
        }

        /**
         * RFC 9110 §5.6.6 に従い、`Content-Type` の独立した `charset` パラメータのみを抽出する。
         *
         * `x-charset=...` のような部分一致や、他パラメータの引用符内に現れる `charset=` を誤検出しない。
         */
        private fun extractExplicitCharset(
            contentType: String?,
        ): Charset? {
            if (contentType == null) {
                return null
            }
            var pos = contentType.indexOf(';')
            if (pos < 0) {
                return null
            }
            val length = contentType.length
            while (pos < length) {
                // セミコロンと空白を読み飛ばす
                while (pos < length && (contentType[pos] == ';' || contentType[pos].isWhitespace())) {
                    pos++
                }
                if (pos >= length) {
                    break
                }
                val nameStart = pos
                while (pos < length && contentType[pos] != '=' && contentType[pos] != ';') {
                    pos++
                }
                val name = contentType.substring(nameStart, pos).trim()
                if (pos >= length || contentType[pos] == ';') {
                    continue
                }
                pos++ // '='
                while (pos < length && contentType[pos].isWhitespace()) {
                    pos++
                }
                if (pos >= length) {
                    break
                }
                val value = if (contentType[pos] == '"' || contentType[pos] == '\'') {
                    val quote = contentType[pos]
                    pos++
                    val valueBuilder = StringBuilder()
                    while (pos < length) {
                        val ch = contentType[pos]
                        if (ch == '\\' && quote == '"' && pos + 1 < length) {
                            valueBuilder.append(contentType[pos + 1])
                            pos += 2
                            continue
                        }
                        if (ch == quote) {
                            pos++
                            break
                        }
                        valueBuilder.append(ch)
                        pos++
                    }
                    // 閉じ引用符後の余分な文字は次の ';' まで飛ばす
                    while (pos < length && contentType[pos] != ';') {
                        pos++
                    }
                    valueBuilder.toString().trim()
                } else {
                    val valueStart = pos
                    while (pos < length && contentType[pos] != ';') {
                        pos++
                    }
                    contentType.substring(valueStart, pos).trim()
                }
                if (name.equals("charset", ignoreCase = true) && value.isNotEmpty()) {
                    val resolved = runCatching { Charset.forName(value) }.getOrNull()
                    if (resolved != null) {
                        return resolved
                    }
                }
            }
            return null
        }

        private fun detectBomCharset(
            body: ByteArray,
        ): Charset? {
            if (body.size >= 3 &&
                body[0] == 0xEF.toByte() &&
                body[1] == 0xBB.toByte() &&
                body[2] == 0xBF.toByte()
            ) {
                return StandardCharsets.UTF_8
            }
            if (body.size >= 2) {
                if (body[0] == 0xFE.toByte() && body[1] == 0xFF.toByte()) {
                    return StandardCharsets.UTF_16BE
                }
                if (body[0] == 0xFF.toByte() && body[1] == 0xFE.toByte()) {
                    return StandardCharsets.UTF_16LE
                }
            }
            return null
        }

        private fun detectXmlDeclaredCharset(
            body: ByteArray,
        ): Charset? {
            // XML 1.0 §2.8: XML 宣言は文書先頭に `<?xml` + 空白文字で開始する場合のみ有効とする。
            // `<?xml-stylesheet ...?>`、コメント、CDATA、本文中の文字列からの誤検出を防ぐ。
            if (body.size < 6) {
                return null
            }
            val headLength = minOf(body.size, XML_DECLARATION_SCAN_BYTES)
            val head = String(body, 0, headLength, StandardCharsets.ISO_8859_1)
            if (!head.startsWith("<?xml")) {
                return null
            }
            val afterPrefix = head[5]
            if (afterPrefix != ' ' && afterPrefix != '\t' && afterPrefix != '\r' && afterPrefix != '\n') {
                return null
            }
            val declEnd = head.indexOf("?>", startIndex = 6)
            if (declEnd < 0) {
                return null
            }
            val declarationBody = head.substring(6, declEnd)
            val match = XML_ENCODING_ATTR_REGEX.find(declarationBody) ?: return null
            val encodingName = (match.groupValues[1].ifEmpty { match.groupValues[2] }).trim()
            if (encodingName.isEmpty()) {
                return null
            }
            return runCatching { Charset.forName(encodingName) }.getOrNull()
        }

        private const val XML_DECLARATION_SCAN_BYTES: Int = 256
        private val XML_ENCODING_ATTR_REGEX: Regex = Regex(
            "(?:^|[\\s])encoding\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)')",
            RegexOption.IGNORE_CASE,
        )
    }
}
