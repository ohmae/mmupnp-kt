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
 * UPnP サービス記述（SCPD）の取得・パースに成功して得られた詳細情報の不変モデル。
 *
 * [Service.description] が非 `null` であれば SCPD の取得に成功したことを示し、
 * アクションや状態変数が定義されていない空の SCPD も空リストとして区別できる。
 *
 * @property actions サービスが提供するアクション一覧（変更不可）
 * @property stateVariables サービスが保持する状態変数一覧（変更不可）
 */
public class ServiceDescription(
    actions: List<Action> = emptyList(),
    stateVariables: List<StateVariable> = emptyList(),
) {
    public val actions: List<Action> = actions.toImmutableList()
    public val stateVariables: List<StateVariable> = stateVariables.toImmutableList()

    /**
     * 指定した名前のアクションを検索する。
     */
    public fun findAction(
        name: String,
    ): Action? =
        actions.firstOrNull { it.name == name }

    /**
     * 指定した名前の状態変数を検索する。
     */
    public fun findStateVariable(
        name: String,
    ): StateVariable? =
        stateVariables.firstOrNull { it.name == name }

    /**
     * 一部のプロパティを差し替えた新しい [ServiceDescription] を返す。
     */
    public fun copy(
        actions: List<Action> = this.actions,
        stateVariables: List<StateVariable> = this.stateVariables,
    ): ServiceDescription =
        ServiceDescription(
            actions = actions,
            stateVariables = stateVariables,
        )

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is ServiceDescription) return false
        return actions == other.actions && stateVariables == other.stateVariables
    }

    override fun hashCode(): Int {
        var result = actions.hashCode()
        result = 31 * result + stateVariables.hashCode()
        return result
    }

    override fun toString(): String =
        "ServiceDescription(actions=$actions, stateVariables=$stateVariables)"
}

/**
 * UPnP サービスの不変モデル。
 *
 * デバイス記述（DDD）から構築され、SCPD の取得・パースに成功した場合は [description] が非 `null` となる。
 * SCPD 未取得・`scpdUrl` 不在・URL 検証拒否・通信／パース失敗時は [description] が `null` となる。
 *
 * @property serviceType サービス種別（例: `urn:schemas-upnp-org:service:ContentDirectory:1`）
 * @property serviceId サービス識別子（例: `urn:upnp-org:serviceId:ContentDirectory`）
 * @property scpdUrl サービス記述（SCPD）の URL（解決済み絶対 URL）
 * @property controlUrl SOAP 制御先 URL（解決済み絶対 URL）
 * @property eventSubUrl GENA イベント購読先 URL（解決済み絶対 URL、未提供時は空文字）
 * @property description 取得済みの SCPD 詳細。未取得または取得失敗時は `null`
 */
public data class Service(
    public val serviceType: String,
    public val serviceId: String,
    public val scpdUrl: String,
    public val controlUrl: String,
    public val eventSubUrl: String = "",
    public val description: ServiceDescription? = null,
) {
    /**
     * 指定した名前のアクションを検索する。
     *
     * [description] が `null`（SCPD 未取得・取得失敗）の場合、または一致するアクションが
     * 存在しない場合に `null` を返す。取得成否を区別したい場合は [description] を確認すること。
     */
    public fun findAction(
        name: String,
    ): Action? =
        description?.findAction(name)

    /**
     * 指定した名前の状態変数を検索する。
     *
     * [description] が `null`（SCPD 未取得・取得失敗）の場合、または一致する状態変数が
     * 存在しない場合に `null` を返す。取得成否を区別したい場合は [description] を確認すること。
     */
    public fun findStateVariable(
        name: String,
    ): StateVariable? =
        description?.findStateVariable(name)
}
