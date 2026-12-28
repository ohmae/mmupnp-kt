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

package net.mm2d.mmupnp.internal.gena

import net.mm2d.mmupnp.internal.xml.XmlParseException
import net.mm2d.mmupnp.internal.xml.XmlParser
import net.mm2d.mmupnp.internal.xml.XmlWriter
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * UDA 1.1 §4 に基づく GENA ヘッダおよびイベントメッセージ XML の生成・解析を行うコーデック。
 */
internal object GenaCodec {
    const val EVENT_NAMESPACE: String = "urn:schemas-upnp-org:event-1-0"
    const val NT_UPNP_EVENT: String = "upnp:event"
    const val NTS_PROPCHANGE: String = "upnp:propchange"
    const val MAX_EVENT_KEY: Long = 0xFFFF_FFFFL

    /**
     * `TIMEOUT` ヘッダ値（`Second-N`）を生成する。
     *
     * UDA 1.1 §4.1.1 に従い、`infinite` は使用せず正の秒数で出力する。
     */
    fun formatTimeoutHeader(
        duration: Duration,
    ): String {
        val seconds = duration.inWholeSeconds.coerceAtLeast(1L)
        return "Second-$seconds"
    }

    /**
     * `TIMEOUT` ヘッダ値（例: `Second-1800`）を解析する。
     *
     * UDA 1.1 §4.1.1 に従い、`Second-infinite` や不正形式は `null` として扱う。
     * カンマ区切りで複数候補を提示するクライアント（例: `Second-1800, Second-300`）に対しても、
     * 先頭から解釈可能な最初の正の秒数を採用する。
     */
    fun parseTimeoutHeader(
        header: String?,
    ): Duration? {
        val raw = header?.trim() ?: return null
        if (raw.isEmpty()) {
            return null
        }
        for (part in raw.split(',')) {
            val trimmed = part.trim()
            if (!trimmed.startsWith("Second-", ignoreCase = true)) {
                continue
            }
            val rawValue = trimmed.substring(7).trim()
            if (rawValue.equals("infinite", ignoreCase = true)) {
                continue
            }
            val seconds = rawValue.toLongOrNull() ?: continue
            if (seconds > 0L) {
                return seconds.seconds
            }
        }
        return null
    }

    /**
     * `CALLBACK` ヘッダ値（`<http://...><http://...>`）から配信先 URL 一覧を抽出する。
     *
     * 形式不正または URL が 0 件の場合は `null` を返す。
     */
    fun parseCallbackUrls(
        header: String?,
    ): List<String>? {
        val text = header?.trim() ?: return null
        if (text.isEmpty()) {
            return null
        }
        val urls = mutableListOf<String>()
        var pos = 0
        while (pos < text.length) {
            while (pos < text.length && text[pos].isWhitespace()) {
                pos++
            }
            if (pos >= text.length) {
                break
            }
            if (text[pos] != '<') {
                return null
            }
            val end = text.indexOf('>', pos + 1)
            if (end < 0) {
                return null
            }
            val url = text.substring(pos + 1, end).trim()
            if (url.isEmpty() || '<' in url) {
                return null
            }
            urls.add(url)
            pos = end + 1
        }
        return urls.takeIf { it.isNotEmpty() }
    }

    /**
     * 単一の配信先 URL を `CALLBACK` ヘッダ形式（`<url>`）へ整形する。
     */
    fun formatCallbackHeader(
        url: String,
    ): String =
        "<$url>"

    /**
     * `SEQ` ヘッダ値を 32 ビット符号なし整数（`0..4294967295`）として解析する。
     *
     * UDA 1.1 §4.3.2 に従い、先頭の `0`（例: `0001`）を許容する。
     */
    fun parseSeqHeader(
        header: String?,
    ): Long? {
        val trimmed = header?.trim() ?: return null
        if (trimmed.isEmpty() || !trimmed.all { it in '0'..'9' }) {
            return null
        }
        val normalized = trimmed.trimStart('0').ifEmpty { "0" }
        val value = normalized.toLongOrNull() ?: return null
        if (value !in 0L..MAX_EVENT_KEY) {
            return null
        }
        return value
    }

    /**
     * UDA 1.1 §4.3 に従い、次のイベントキー（`SEQ`）を算出する。
     *
     * `4294967295` の次は `0` ではなく `1` へ折り返す。
     */
    fun nextEventKey(
        current: Long,
    ): Long =
        if (current >= MAX_EVENT_KEY) 1L else current + 1L

    /**
     * UDA 1.1 §4.3.2 準拠の `<e:propertyset>` XML を生成する。
     */
    fun buildPropertySetXml(
        properties: Map<String, String>,
    ): String {
        val writer = XmlWriter()
        writer.declaration()
        if (properties.isEmpty()) {
            writer.emptyElement(
                name = "e:propertyset",
                attributes = mapOf("xmlns:e" to EVENT_NAMESPACE),
                indent = 0,
            )
            return writer.toString()
        }
        writer.element(
            name = "e:propertyset",
            attributes = mapOf("xmlns:e" to EVENT_NAMESPACE),
            indent = 0,
        ) {
            for ([name, value] in properties) {
                element(name = "e:property", indent = 1) {
                    textElement(
                        name = name,
                        value = value,
                        indent = 2,
                    )
                }
            }
        }
        return writer.toString()
    }

    /**
     * GENA `NOTIFY` ボディの `<propertyset>` XML を寛容に解析する。
     *
     * 1 つの `<property>` 内に複数の状態変数要素を含める実機 XML にも対応する。
     */
    fun parsePropertySetXml(
        xml: String,
    ): Map<String, String> {
        val root = XmlParser.parse(xml)
        if (!root.localName.equals("propertyset", ignoreCase = true)) {
            throw XmlParseException("Unexpected GENA root element: ${root.rawName}")
        }
        val result = linkedMapOf<String, String>()
        for (property in root.children("property")) {
            for (variable in property.children) {
                result[variable.localName] = variable.text
            }
        }
        return result
    }
}
