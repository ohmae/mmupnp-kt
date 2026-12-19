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
        for (ch in value) {
            when (ch) {
                '&' -> builder.append("&amp;")
                '<' -> builder.append("&lt;")
                '>' -> builder.append("&gt;")
                '"' -> builder.append("&quot;")
                '\'' -> builder.append("&apos;")
                else -> builder.append(ch)
            }
        }
    }
}
