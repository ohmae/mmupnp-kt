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

/**
 * 大文字・小文字を区別せずに参照できる HTTP / SSDP ヘッダ集合。
 */
internal class HttpHeaders private constructor(
    val entries: List<Pair<String, String>>,
) {
    /**
     * 指定したヘッダ名に一致する最初の値を返す。
     */
    operator fun get(
        name: String,
    ): String? =
        entries.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    /**
     * 指定したヘッダ名に一致するすべての値を返す。
     */
    fun getAll(
        name: String,
    ): List<String> =
        entries.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }

    /**
     * 指定したヘッダ名が含まれるかを返す。
     */
    fun contains(
        name: String,
    ): Boolean =
        entries.any { it.first.equals(name, ignoreCase = true) }

    /**
     * HTTP メッセージ形式（`Name: Value\r\n`）の文字列を書き出す。
     */
    fun appendTo(
        builder: StringBuilder,
    ) {
        for ([name, value] in entries) {
            validateHeaderName(name)
            validateHeaderValue(value)
            builder.append(name).append(": ").append(value).append("\r\n")
        }
    }

    /**
     * 送信前にすべてのヘッダ名・値に改行や不正制御文字が含まれていないことを検証する。
     *
     * @throws HttpProtocolException 不正な文字が含まれる場合
     */
    fun validateForWire() {
        for ([name, value] in entries) {
            validateHeaderName(name)
            validateHeaderValue(value)
        }
    }

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is HttpHeaders) return false
        return entries == other.entries
    }

    override fun hashCode(): Int =
        entries.hashCode()

    override fun toString(): String =
        entries.joinToString(prefix = "{", postfix = "}") { "${it.first}=${it.second}" }

    companion object {
        val EMPTY: HttpHeaders = HttpHeaders(emptyList())

        fun of(
            vararg pairs: Pair<String, String>,
        ): HttpHeaders =
            HttpHeaders(pairs.toList())

        fun fromList(
            entries: List<Pair<String, String>>,
        ): HttpHeaders =
            HttpHeaders(entries.toList())

        /**
         * HTTP ヘッダ名が RFC 9110 のトークン制約を満たすことを検証する。
         */
        fun validateHeaderName(
            name: String,
        ) {
            if (name.isEmpty()) {
                throw HttpProtocolException("HTTP header name must not be empty")
            }
            for (ch in name) {
                val code = ch.code
                if (code !in 0x21..<0x7F || ch == ':') {
                    throw HttpProtocolException("Invalid character in HTTP header name: $name")
                }
            }
        }

        /**
         * HTTP ヘッダ値に CR/LF や不正な制御文字が含まれないかを判定する。
         */
        fun isValidHeaderValue(
            value: String,
        ): Boolean {
            for (ch in value) {
                val code = ch.code
                if (ch == '\r' || ch == '\n' || (code < 0x20 && ch != '\t') || code == 0x7F) {
                    return false
                }
            }
            return true
        }

        /**
         * HTTP ヘッダ値に CR/LF や不正な制御文字が含まれないことを検証する。
         */
        fun validateHeaderValue(
            value: String,
        ) {
            if (!isValidHeaderValue(value)) {
                throw HttpProtocolException("Invalid control character in HTTP header value")
            }
        }

        /**
         * HTTP リクエストラインのトークン（メソッド・ターゲット）に改行や不正制御文字が含まれないことを検証する。
         */
        fun validateStartLineToken(
            token: String,
            label: String,
        ) {
            if (token.isEmpty()) {
                throw HttpProtocolException("HTTP $label must not be empty")
            }
            for (ch in token) {
                val code = ch.code
                if (code !in 0x21..<0x7F) {
                    throw HttpProtocolException("Invalid character in HTTP $label")
                }
            }
        }
    }
}
