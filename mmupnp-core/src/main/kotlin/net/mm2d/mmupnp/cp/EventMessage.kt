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

package net.mm2d.mmupnp.cp

import net.mm2d.mmupnp.internal.toImmutableMap

/**
 * GENA `NOTIFY` により受信したサービス状態変数の変更通知。
 *
 * 渡されたマップは防御的にコピーされるため、生成後に元の可変マップを変更しても影響を受けない。
 *
 * @property subscriptionId 購読識別子（`SID`）
 * @property sequenceNumber イベントシーケンス番号（`SEQ`）。初回イベントは `0`、以降は 1 ずつ増加し、
 * 32 ビット符号なし上限（`4294967295`）の次は `1` へ折り返す
 * @property properties 通知された状態変数名と値のマップ（変更不可）
 * @property hasGap 直前の受信イベントから [sequenceNumber] が連続していない（欠落の可能性あり）かどうか
 */
public class EventMessage(
    public val subscriptionId: String,
    public val sequenceNumber: Long,
    properties: Map<String, String>,
    public val hasGap: Boolean = false,
) {
    public val properties: Map<String, String> = properties.toImmutableMap()

    /**
     * 指定した状態変数名の値を返す。含まれていない場合は `null`。
     */
    public operator fun get(
        variableName: String,
    ): String? =
        properties[variableName]

    /**
     * 一部のプロパティを差し替えた新しい [EventMessage] を返す。
     */
    public fun copy(
        subscriptionId: String = this.subscriptionId,
        sequenceNumber: Long = this.sequenceNumber,
        properties: Map<String, String> = this.properties,
        hasGap: Boolean = this.hasGap,
    ): EventMessage =
        EventMessage(
            subscriptionId = subscriptionId,
            sequenceNumber = sequenceNumber,
            properties = properties,
            hasGap = hasGap,
        )

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is EventMessage) return false
        return subscriptionId == other.subscriptionId &&
            sequenceNumber == other.sequenceNumber &&
            properties == other.properties &&
            hasGap == other.hasGap
    }

    override fun hashCode(): Int {
        var result = subscriptionId.hashCode()
        result = 31 * result + sequenceNumber.hashCode()
        result = 31 * result + properties.hashCode()
        result = 31 * result + hasGap.hashCode()
        return result
    }

    override fun toString(): String =
        "EventMessage(subscriptionId=$subscriptionId, sequenceNumber=$sequenceNumber, " +
            "hasGap=$hasGap, properties=$properties)"
}
