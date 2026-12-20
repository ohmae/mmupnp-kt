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

package net.mm2d.mmupnp.host

import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.internal.toImmutableMap

/**
 * [DeviceHost] が受信した SOAP アクション実行要求。
 *
 * 渡された引数マップは防御的にコピーされるため、生成後に元の可変マップを変更しても影響を受けない。
 *
 * @property serviceId 対象サービスの `serviceId`
 * @property serviceType 要求で指定された `serviceType`
 * @property actionName 呼び出されたアクション名
 * @property arguments 入力引数名と値のマップ（変更不可）
 */
public class ActionRequest(
    public val serviceId: String,
    public val serviceType: String,
    public val actionName: String,
    arguments: Map<String, String> = emptyMap(),
) {
    public val arguments: Map<String, String> = arguments.toImmutableMap()

    /**
     * 指定した入力引数名の値を返す。存在しない場合は `null`。
     */
    public operator fun get(
        name: String,
    ): String? =
        arguments[name]

    /**
     * 一部のプロパティを差し替えた新しい [ActionRequest] を返す。
     */
    public fun copy(
        serviceId: String = this.serviceId,
        serviceType: String = this.serviceType,
        actionName: String = this.actionName,
        arguments: Map<String, String> = this.arguments,
    ): ActionRequest =
        ActionRequest(
            serviceId = serviceId,
            serviceType = serviceType,
            actionName = actionName,
            arguments = arguments,
        )

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is ActionRequest) return false
        return serviceId == other.serviceId &&
            serviceType == other.serviceType &&
            actionName == other.actionName &&
            arguments == other.arguments
    }

    override fun hashCode(): Int {
        var result = serviceId.hashCode()
        result = 31 * result + serviceType.hashCode()
        result = 31 * result + actionName.hashCode()
        result = 31 * result + arguments.hashCode()
        return result
    }

    override fun toString(): String =
        "ActionRequest(serviceId=$serviceId, serviceType=$serviceType, " +
            "actionName=$actionName, arguments=$arguments)"
}

/**
 * [DeviceHost] が受信した SOAP アクション要求を処理するハンドラ。
 *
 * 正常完了時は [ActionResult.Success]、UPnP エラーを返す場合は [ActionResult.Fault] を返す
 * （[net.mm2d.mmupnp.SoapFaultException] を送出した場合も対応する SOAP Fault として返却される）。
 *
 * ### 検証責務の分担
 * - **[DeviceHost]（ライブラリ側）**: SOAP 構文、`Content-Type`、`SOAPACTION`、対象アクションの存在確認
 *   （未定義時は `401 Invalid Action`）、および SCPD の `IN` 引数定義に基づく必須引数の存在・重複禁止・
 *   出現順序の検証（違反時は `402 Invalid Args`）を行う。SCPD に定義されていない未知の要素は
 *   UDA 1.1 §3.2.1・§2.7 に従い無視される。
 * - **[ActionHandler]（利用者側）**: 各引数の値に対するデータ型変換、許可値・範囲チェック、
 *   およびサービス現在状態に基づく業務ロジック上の検証を行い、必要に応じて
 *   [net.mm2d.mmupnp.UpnpError.INVALID_ARGS]（`402`）、[net.mm2d.mmupnp.UpnpError.ARGUMENT_VALUE_INVALID]（`600`）、
 *   [net.mm2d.mmupnp.UpnpError.ARGUMENT_VALUE_OUT_OF_RANGE]（`601`）、サービス固有エラー（`700`〜`799`）などを返す。
 */
public fun interface ActionHandler {
    public suspend fun handle(
        request: ActionRequest,
    ): ActionResult
}
