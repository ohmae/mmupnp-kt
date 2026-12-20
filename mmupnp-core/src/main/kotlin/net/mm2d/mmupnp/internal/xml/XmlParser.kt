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

import java.io.IOException

/**
 * XML パースに失敗した場合に送出される例外。
 */
internal class XmlParseException(
    message: String,
) : IOException(message)

/**
 * 寛容かつ安全にパースされた XML 要素。
 */
internal data class XmlElement(
    val rawName: String,
    val localName: String,
    val attributes: Map<String, String>,
    val children: List<XmlElement>,
    val text: String,
    val namespaces: Map<String, String> = emptyMap(),
) {
    /**
     * この要素自身の開始タグで宣言された名前空間 URI（該当プレフィックスまたはデフォルト `xmlns`）を返す。
     */
    fun declaredNamespaceUri(): String? {
        val colon = rawName.indexOf(':')
        return if (colon > 0) {
            namespaces[rawName.substring(0, colon)]
        } else {
            namespaces[""]
        }
    }

    /**
     * 指定したローカル名に一致する最初の子要素を返す（完全一致優先、なければ大文字小文字無視）。
     */
    fun child(
        name: String,
    ): XmlElement? =
        children.firstOrNull { it.localName == name }
            ?: children.firstOrNull { it.localName.equals(name, ignoreCase = true) }

    /**
     * 指定したローカル名に一致する子要素一覧を返す。
     */
    fun children(
        name: String,
    ): List<XmlElement> {
        val exact = children.filter { it.localName == name }
        if (exact.isNotEmpty()) {
            return exact
        }
        return children.filter { it.localName.equals(name, ignoreCase = true) }
    }

    /**
     * 指定したローカル名の子要素のテキスト内容をトリムして返す。
     */
    fun childText(
        name: String,
    ): String? =
        child(name)?.text?.trim()

    /**
     * 指定したローカル名の属性値を返す。
     */
    fun attribute(
        name: String,
    ): String? =
        attributes[name]
            ?: attributes.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

/**
 * JVM / Android 間で同一挙動し、XXE・外部 DTD・エンティティ展開 DoS を構造的に防ぐ
 * 寛容な XML パーサー。
 *
 * - `<!DOCTYPE` および `<!ENTITY` 宣言は拒否し、外部参照を一切行わない。
 * - 名前空間プレフィックス宣言が欠落した実機 XML でもローカル名で安全に解釈する。
 * - 不正な制御文字や未エスケープの `&` にも可能な範囲で耐える。
 */
internal object XmlParser {
    private const val DEFAULT_MAX_INPUT_CHARS: Int = 1024 * 1024
    private const val DEFAULT_MAX_DEPTH: Int = 64
    private const val DEFAULT_MAX_ELEMENTS: Int = 10_000

    /**
     * XML 文字列をパースしてルート要素を返す。
     */
    fun parse(
        input: String,
        maxInputChars: Int = DEFAULT_MAX_INPUT_CHARS,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
        maxElements: Int = DEFAULT_MAX_ELEMENTS,
    ): XmlElement {
        if (input.length > maxInputChars) {
            throw XmlParseException("XML input exceeds maximum length: ${input.length}")
        }
        val sanitized = sanitize(input)
        return ParserState(
            source = sanitized,
            maxDepth = maxDepth,
            maxElements = maxElements,
        ).parseRoot()
    }

    /**
     * 先頭 BOM と XML 1.0 で禁止された制御文字を取り除く。
     */
    private fun sanitize(
        input: String,
    ): String {
        val start = if (input.startsWith('\uFEFF')) 1 else 0
        val builder = StringBuilder(input.length - start)
        for (i in start until input.length) {
            val ch = input[i]
            val code = ch.code
            if (code >= 0x20 || ch == '\t' || ch == '\n' || ch == '\r') {
                builder.append(ch)
            }
        }
        return builder.toString()
    }

    private class ParserState(
        private val source: String,
        private val maxDepth: Int,
        private val maxElements: Int,
    ) {
        private var pos: Int = 0
        private var elementCount: Int = 0

        fun parseRoot(): XmlElement {
            skipProlog()
            if (pos >= source.length || source[pos] != '<') {
                throw XmlParseException("Missing root XML element")
            }
            return parseElement(depth = 1)
        }

        private fun skipProlog() {
            while (pos < source.length) {
                skipWhitespace()
                if (pos >= source.length) {
                    return
                }
                when {
                    startsWith("<?") -> skipUntil("?>")

                    startsWith("<!--") -> skipUntil("-->")

                    startsWithIgnoreCase("<!DOCTYPE") -> {
                        throw XmlParseException("DOCTYPE declaration is disallowed")
                    }

                    startsWithIgnoreCase("<!ENTITY") -> {
                        throw XmlParseException("ENTITY declaration is disallowed")
                    }

                    source[pos] == '<' -> return

                    else -> pos++
                }
            }
        }

        private fun parseElement(
            depth: Int,
        ): XmlElement {
            if (depth > maxDepth) {
                throw XmlParseException("XML nesting depth exceeds limit: $maxDepth")
            }
            elementCount++
            if (elementCount > maxElements) {
                throw XmlParseException("XML element count exceeds limit: $maxElements")
            }
            if (pos >= source.length || source[pos] != '<') {
                throw XmlParseException("Expected '<' at position $pos")
            }
            pos++ // '<'
            val rawName = readName()
            if (rawName.isEmpty()) {
                throw XmlParseException("Empty element name at position $pos")
            }
            val localName = extractLocalName(rawName)
            val parsedAttrs = parseAttributes()
            val attributes = parsedAttrs.attributes
            val namespaces = parsedAttrs.namespaces
            skipWhitespace()
            if (pos >= source.length) {
                throw XmlParseException("Unexpected end of XML in start tag <$rawName>")
            }
            if (startsWith("/>")) {
                pos += 2
                return XmlElement(
                    rawName = rawName,
                    localName = localName,
                    attributes = attributes,
                    children = emptyList(),
                    text = "",
                    namespaces = namespaces,
                )
            }
            if (source[pos] != '>') {
                throw XmlParseException("Expected '>' in start tag <$rawName> at position $pos")
            }
            pos++ // '>'

            val children = mutableListOf<XmlElement>()
            val textBuilder = StringBuilder()

            while (pos < source.length) {
                if (source[pos] != '<') {
                    val nextTag = source.indexOf('<', pos).let { if (it < 0) source.length else it }
                    textBuilder.append(decodeEntities(source.substring(pos, nextTag)))
                    pos = nextTag
                    continue
                }
                when {
                    startsWith("</") -> {
                        pos += 2
                        val closeName = readName()
                        skipWhitespace()
                        if (pos < source.length && source[pos] == '>') {
                            pos++
                        } else {
                            throw XmlParseException("Unclosed end tag </$closeName>")
                        }
                        if (!extractLocalName(closeName).equals(localName, ignoreCase = true)) {
                            throw XmlParseException(
                                "Mismatched closing tag </$closeName> for <$rawName>",
                            )
                        }
                        return XmlElement(
                            rawName = rawName,
                            localName = localName,
                            attributes = attributes,
                            children = children,
                            text = textBuilder.toString(),
                            namespaces = namespaces,
                        )
                    }

                    startsWith("<!--") -> skipUntil("-->")

                    startsWith("<![CDATA[") -> {
                        pos += 9
                        val end = source.indexOf("]]>", pos)
                        if (end < 0) {
                            throw XmlParseException("Unterminated CDATA section")
                        }
                        textBuilder.append(source.substring(pos, end))
                        pos = end + 3
                    }

                    startsWith("<?") -> skipUntil("?>")

                    startsWithIgnoreCase("<!DOCTYPE") -> {
                        throw XmlParseException("DOCTYPE declaration is disallowed")
                    }

                    startsWithIgnoreCase("<!ENTITY") -> {
                        throw XmlParseException("ENTITY declaration is disallowed")
                    }

                    else -> {
                        children.add(parseElement(depth = depth + 1))
                    }
                }
            }
            throw XmlParseException("Unterminated element <$rawName>")
        }

        private data class ParsedAttributes(
            val attributes: Map<String, String>,
            val namespaces: Map<String, String>,
        )

        private fun parseAttributes(): ParsedAttributes {
            val attrs = linkedMapOf<String, String>()
            val namespaces = linkedMapOf<String, String>()
            while (pos < source.length) {
                skipWhitespace()
                if (pos >= source.length || source[pos] == '>' || startsWith("/>")) {
                    break
                }
                val attrRawName = readName()
                if (attrRawName.isEmpty()) {
                    throw XmlParseException("Invalid attribute syntax at position $pos")
                }
                skipWhitespace()
                if (pos >= source.length || source[pos] != '=') {
                    // 値なし属性が混入した実機 XML への寛容対応
                    attrs[extractLocalName(attrRawName)] = ""
                    continue
                }
                pos++ // '='
                skipWhitespace()
                if (pos >= source.length) {
                    throw XmlParseException("Unexpected end of XML while reading attribute value")
                }
                val quote = source[pos]
                val rawValue = if (quote == '"' || quote == '\'') {
                    pos++
                    val end = source.indexOf(quote, pos)
                    if (end < 0) {
                        throw XmlParseException("Unterminated attribute value for $attrRawName")
                    }
                    val value = source.substring(pos, end)
                    pos = end + 1
                    value
                } else {
                    val start = pos
                    while (pos < source.length &&
                        !source[pos].isWhitespace() &&
                        source[pos] != '>' &&
                        source[pos] != '/'
                    ) {
                        pos++
                    }
                    source.substring(start, pos)
                }
                val decodedValue = decodeEntities(rawValue)
                if (attrRawName == "xmlns") {
                    namespaces[""] = decodedValue
                } else if (attrRawName.startsWith("xmlns:")) {
                    namespaces[attrRawName.substring(6)] = decodedValue
                }
                attrs[extractLocalName(attrRawName)] = decodedValue
            }
            return ParsedAttributes(
                attributes = attrs,
                namespaces = namespaces,
            )
        }

        private fun readName(): String {
            val start = pos
            while (pos < source.length && isNameChar(source[pos])) {
                pos++
            }
            return source.substring(start, pos)
        }

        private fun skipWhitespace() {
            while (pos < source.length && source[pos].isWhitespace()) {
                pos++
            }
        }

        private fun skipUntil(
            delimiter: String,
        ) {
            val end = source.indexOf(delimiter, pos)
            if (end < 0) {
                throw XmlParseException("Missing closing delimiter $delimiter")
            }
            pos = end + delimiter.length
        }

        private fun startsWith(
            prefix: String,
        ): Boolean =
            source.regionMatches(pos, prefix, 0, prefix.length, ignoreCase = false)

        private fun startsWithIgnoreCase(
            prefix: String,
        ): Boolean =
            source.regionMatches(pos, prefix, 0, prefix.length, ignoreCase = true)
    }

    private fun isNameChar(
        ch: Char,
    ): Boolean =
        ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == '.' || ch == ':'

    private fun extractLocalName(
        rawName: String,
    ): String {
        val colon = rawName.indexOf(':')
        return if (colon >= 0 && colon + 1 < rawName.length) {
            rawName.substring(colon + 1)
        } else {
            rawName
        }
    }

    /**
     * 定義済み 5 エンティティと文字参照のみを単一パスで展開する。
     * 未定義エンティティや未エスケープの `&` はそのまま残すことで、仕様違反 XML にも耐える。
     */
    private fun decodeEntities(
        text: String,
    ): String {
        if ('&' !in text) {
            return text
        }
        val builder = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            if (text[i] != '&') {
                builder.append(text[i])
                i++
                continue
            }
            val semi = text.indexOf(';', i + 1)
            if (semi < 0 || semi - i > 16) {
                builder.append('&')
                i++
                continue
            }
            val entity = text.substring(i + 1, semi)
            val decoded = resolveEntity(entity)
            if (decoded != null) {
                builder.append(decoded)
                i = semi + 1
            } else {
                builder.append('&')
                i++
            }
        }
        return builder.toString()
    }

    private fun resolveEntity(
        entity: String,
    ): String? =
        when (entity) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> resolveNumericEntity(entity)
        }

    private fun resolveNumericEntity(
        entity: String,
    ): String? {
        if (!entity.startsWith('#')) {
            return null
        }
        val codePoint = if (entity.startsWith("#x") || entity.startsWith("#X")) {
            entity.substring(2).toIntOrNull(16)
        } else {
            entity.substring(1).toIntOrNull(10)
        } ?: return null
        if (!Character.isValidCodePoint(codePoint)) {
            return null
        }
        if (codePoint < 0x20 && codePoint != 0x09 && codePoint != 0x0A && codePoint != 0x0D) {
            return null
        }
        return String(Character.toChars(codePoint))
    }
}
