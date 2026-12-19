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
 * UPnP サービス記述（SCPD）で定義されるアクションの不変モデル。
 *
 * @property name アクション名
 * @property arguments 引数一覧（変更不可）
 */
public class Action(
    public val name: String,
    arguments: List<Argument> = emptyList(),
) {
    public val arguments: List<Argument> = arguments.toImmutableList()

    /**
     * 指定した名前の引数を検索する。
     */
    public fun findArgument(
        name: String,
    ): Argument? =
        arguments.firstOrNull { it.name == name }

    /**
     * 一部のプロパティを差し替えた新しい [Action] を返す。
     */
    public fun copy(
        name: String = this.name,
        arguments: List<Argument> = this.arguments,
    ): Action =
        Action(
            name = name,
            arguments = arguments,
        )

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is Action) return false
        return name == other.name && arguments == other.arguments
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + arguments.hashCode()
        return result
    }

    override fun toString(): String =
        "Action(name=$name, arguments=$arguments)"
}

/**
 * UPnP アクション引数の不変モデル。
 *
 * @property name 引数名
 * @property direction 引数の入出力方向
 * @property relatedStateVariableName 対応する状態変数名
 * @property isReturnValue 戻り値（`<retval/>`）を表すかどうか
 */
public data class Argument(
    public val name: String,
    public val direction: ArgumentDirection,
    public val relatedStateVariableName: String,
    public val isReturnValue: Boolean = false,
)

/**
 * UPnP アクション引数の入出力方向。
 */
public enum class ArgumentDirection {
    /** 入力引数（`in`）。 */
    IN,

    /** 出力引数（`out`）。 */
    OUT,
}
