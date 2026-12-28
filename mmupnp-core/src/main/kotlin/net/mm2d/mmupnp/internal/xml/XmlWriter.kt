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

package net.mm2d.mmupnp.internal.xml

/**
 * 仕様準拠の整形式 XML を構築するシンプルなライター。
 */
internal class XmlWriter {
    private val builder: StringBuilder = StringBuilder()

    /**
     * XML 宣言を書き出す。
     */
    fun declaration() {
        builder.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
    }

    /**
     * 子要素を持つ要素を書き出す。
     */
    fun element(
        name: String,
        attributes: Map<String, String> = emptyMap(),
        indent: Int = 0,
        body: XmlWriter.() -> Unit,
    ) {
        appendIndent(indent)
        builder.append('<').append(name)
        appendAttributes(attributes)
        builder.append(">\n")
        body()
        appendIndent(indent)
        builder.append("</").append(name).append(">\n")
    }

    /**
     * テキスト要素を書き出す。
     */
    fun textElement(
        name: String,
        value: String,
        attributes: Map<String, String> = emptyMap(),
        indent: Int = 0,
    ) {
        appendIndent(indent)
        builder.append('<').append(name)
        appendAttributes(attributes)
        builder.append('>')
        appendEscaped(value)
        builder.append("</").append(name).append(">\n")
    }

    /**
     * 空要素（`<name/>`）を書き出す。
     */
    fun emptyElement(
        name: String,
        attributes: Map<String, String> = emptyMap(),
        indent: Int = 0,
    ) {
        appendIndent(indent)
        builder.append('<').append(name)
        appendAttributes(attributes)
        builder.append("/>\n")
    }

    override fun toString(): String =
        builder.toString()

    private fun appendIndent(
        indent: Int,
    ) {
        repeat(indent) {
            builder.append("  ")
        }
    }

    private fun appendAttributes(
        attributes: Map<String, String>,
    ) {
        for ((key, value) in attributes) {
            builder.append(' ').append(key).append("=\"")
            appendEscaped(value)
            builder.append('"')
        }
    }

    private fun appendEscaped(
        value: String,
    ) {
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch.isHighSurrogate()) {
                if (i + 1 < value.length && value[i + 1].isLowSurrogate()) {
                    val low = value[i + 1]
                    val codePoint = Character.toCodePoint(ch, low)
                    if (isAllowedXmlCodePoint(codePoint)) {
                        builder.append(ch).append(low)
                    }
                    i += 2
                    continue
                }
                // 単独の上位サロゲートは XML 1.0 禁止文字のため除去する
                i++
                continue
            }
            if (ch.isLowSurrogate()) {
                // 単独の下位サロゲートは XML 1.0 禁止文字のため除去する
                i++
                continue
            }
            // XML 1.0 で禁止された制御文字・非文字は出力前に除去し、常に整形式 XML を保証する
            if (!isAllowedXmlCodePoint(ch.code)) {
                i++
                continue
            }
            when (ch) {
                '&' -> builder.append("&amp;")
                '<' -> builder.append("&lt;")
                '>' -> builder.append("&gt;")
                '"' -> builder.append("&quot;")
                '\'' -> builder.append("&apos;")
                else -> builder.append(ch)
            }
            i++
        }
    }

    companion object {
        /**
         * Unicode コードポイントが XML 1.0 §2.2 の `Char` 範囲に含まれるかを判定する。
         */
        fun isAllowedXmlCodePoint(
            codePoint: Int,
        ): Boolean =
            codePoint == 0x09 ||
                codePoint == 0x0A ||
                codePoint == 0x0D ||
                codePoint in 0x20..0xD7FF ||
                codePoint in 0xE000..0xFFFD ||
                codePoint in 0x10000..0x10FFFF

        /**
         * 文字列が XML 1.0 で許可された文字のみで構成されているか（単独サロゲートや禁止制御文字を含まないか）を判定する。
         */
        fun hasOnlyAllowedXmlChars(
            text: String,
        ): Boolean {
            var i = 0
            while (i < text.length) {
                val ch = text[i]
                if (ch.isHighSurrogate()) {
                    if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) {
                        return false
                    }
                    val codePoint = Character.toCodePoint(ch, text[i + 1])
                    if (!isAllowedXmlCodePoint(codePoint)) {
                        return false
                    }
                    i += 2
                    continue
                }
                if (ch.isLowSurrogate()) {
                    return false
                }
                if (!isAllowedXmlCodePoint(ch.code)) {
                    return false
                }
                i++
            }
            return true
        }
    }
}
