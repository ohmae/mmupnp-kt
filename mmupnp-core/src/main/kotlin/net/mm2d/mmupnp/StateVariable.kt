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

package net.mm2d.mmupnp

import net.mm2d.mmupnp.internal.toImmutableList

/**
 * UPnP サービス記述（SCPD）で定義される状態変数の不変モデル。
 *
 * @property name 状態変数名
 * @property dataType UPnP データ型名（例: `string`、`ui4`、`boolean`）
 * @property sendEvents イベント通知対象かどうか
 * @property defaultValue 既定値（未定義時は `null`）
 * @property allowedValues 許可値一覧（変更不可、未定義時は空リスト）
 * @property allowedValueRange 許可値範囲（未定義時は `null`）
 */
public class StateVariable(
    public val name: String,
    public val dataType: String,
    public val sendEvents: Boolean = true,
    public val defaultValue: String? = null,
    allowedValues: List<String> = emptyList(),
    public val allowedValueRange: AllowedValueRange? = null,
) {
    public val allowedValues: List<String> = allowedValues.toImmutableList()

    /**
     * 一部のプロパティを差し替えた新しい [StateVariable] を返す。
     */
    public fun copy(
        name: String = this.name,
        dataType: String = this.dataType,
        sendEvents: Boolean = this.sendEvents,
        defaultValue: String? = this.defaultValue,
        allowedValues: List<String> = this.allowedValues,
        allowedValueRange: AllowedValueRange? = this.allowedValueRange,
    ): StateVariable =
        StateVariable(
            name = name,
            dataType = dataType,
            sendEvents = sendEvents,
            defaultValue = defaultValue,
            allowedValues = allowedValues,
            allowedValueRange = allowedValueRange,
        )

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is StateVariable) return false
        return name == other.name &&
            dataType == other.dataType &&
            sendEvents == other.sendEvents &&
            defaultValue == other.defaultValue &&
            allowedValues == other.allowedValues &&
            allowedValueRange == other.allowedValueRange
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + dataType.hashCode()
        result = 31 * result + sendEvents.hashCode()
        result = 31 * result + (defaultValue?.hashCode() ?: 0)
        result = 31 * result + allowedValues.hashCode()
        result = 31 * result + (allowedValueRange?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "StateVariable(name=$name, dataType=$dataType, sendEvents=$sendEvents, " +
            "defaultValue=$defaultValue, allowedValues=$allowedValues, allowedValueRange=$allowedValueRange)"
}

/**
 * 状態変数の許可値範囲を表す不変モデル。
 *
 * @property minimum 最小値文字列表現
 * @property maximum 最大値文字列表現
 * @property step 刻み幅文字列表現（未定義時は `null`）
 */
public data class AllowedValueRange(
    public val minimum: String,
    public val maximum: String,
    public val step: String? = null,
)
