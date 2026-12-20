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

import net.mm2d.mmupnp.internal.toImmutableMap
import java.io.IOException

/**
 * UPnP SOAP Fault に含まれる `<UPnPError>` のエラーコードと説明。
 *
 * UDA 1.1 Table 3-3 で定義された標準エラーコードを定数として提供する。
 * サービス固有エラー（700〜799）やベンダー拡張エラー（800〜899）は任意の値で生成できる。
 *
 * @property code UPnP エラーコード（例: `401`、`402`、`501`、`701`）
 * @property description エラーの短い説明文
 */
public data class UpnpError(
    public val code: Int,
    public val description: String = "",
) {
    public companion object {
        /** 対象サービスに該当するアクションが存在しない（`401`）。 */
        public val INVALID_ACTION: UpnpError = UpnpError(401, "Invalid Action")

        /** 引数の不足・順序不正・型不一致など（`402`）。 */
        public val INVALID_ARGS: UpnpError = UpnpError(402, "Invalid Args")

        /** サービスの現在状態などによりアクションを実行できない（`501`）。 */
        public val ACTION_FAILED: UpnpError = UpnpError(501, "Action Failed")

        /** 引数の値が不正（`600`）。 */
        public val ARGUMENT_VALUE_INVALID: UpnpError = UpnpError(600, "Argument Value Invalid")

        /** 引数の値が許可値範囲・許可値一覧の外（`601`）。 */
        public val ARGUMENT_VALUE_OUT_OF_RANGE: UpnpError = UpnpError(601, "Argument Value Out of Range")

        /** オプションのアクションがデバイスに未実装（`602`）。 */
        public val OPTIONAL_ACTION_NOT_IMPLEMENTED: UpnpError = UpnpError(602, "Optional Action Not Implemented")

        /** デバイス側のメモリ不足により実行できない（`603`）。 */
        public val OUT_OF_MEMORY: UpnpError = UpnpError(603, "Out of Memory")

        /** デバイス側で人手による介入が必要（`604`）。 */
        public val HUMAN_INTERVENTION_REQUIRED: UpnpError = UpnpError(604, "Human Intervention Required")

        /** 文字列引数がデバイスの許容長を超過している（`605`）。 */
        public val STRING_ARGUMENT_TOO_LONG: UpnpError = UpnpError(605, "String Argument Too Long")
    }
}

/**
 * SOAP アクション実行の結果。
 *
 * ControlPoint からのアクション呼び出し結果、および DeviceHost のアクションハンドラ戻り値の
 * 双方で共通に利用する。ネットワーク障害や HTTP レベルの異常は [IOException] として送出され、
 * UPnP プロトコル上の SOAP Fault は [Fault] として表現される。
 */
public sealed interface ActionResult {
    /**
     * 成功時は出力引数マップを返し、[Fault] の場合は [SoapFaultException] を送出する。
     *
     * @throws SoapFaultException 結果が [Fault] の場合
     */
    public fun getOrThrow(): Map<String, String> =
        when (this) {
            is Success -> arguments

            is Fault -> throw SoapFaultException(
                error = error,
                faultCode = faultCode,
                faultString = faultString,
            )
        }

    /**
     * アクションが正常に完了した結果。
     *
     * 渡されたマップは防御的にコピーされるため、生成後に元の可変マップを変更しても影響を受けない。
     *
     * @property arguments 出力引数名と値のマップ（変更不可）
     */
    public class Success(
        arguments: Map<String, String> = emptyMap(),
    ) : ActionResult {
        public val arguments: Map<String, String> = arguments.toImmutableMap()

        /**
         * 指定した出力引数名の値を返す。存在しない場合は `null`。
         */
        public operator fun get(
            name: String,
        ): String? =
            arguments[name]

        /**
         * 一部のプロパティを差し替えた新しい [Success] を返す。
         */
        public fun copy(
            arguments: Map<String, String> = this.arguments,
        ): Success =
            Success(arguments = arguments)

        override fun equals(
            other: Any?,
        ): Boolean {
            if (this === other) return true
            if (other !is Success) return false
            return arguments == other.arguments
        }

        override fun hashCode(): Int =
            arguments.hashCode()

        override fun toString(): String =
            "ActionResult.Success(arguments=$arguments)"
    }

    /**
     * アクションが SOAP Fault を返した結果。
     *
     * @property error UPnP エラーコードおよび説明
     * @property faultCode SOAP `<faultcode>` 値（既定は `s:Client`）
     * @property faultString SOAP `<faultstring>` 値（既定は `UPnPError`）
     */
    public data class Fault(
        public val error: UpnpError,
        public val faultCode: String = DEFAULT_FAULT_CODE,
        public val faultString: String = DEFAULT_FAULT_STRING,
    ) : ActionResult {
        public companion object {
            /** UDA 1.1 §3.2.5 で規定される既定の `<faultcode>`。 */
            public const val DEFAULT_FAULT_CODE: String = "s:Client"

            /** UDA 1.1 §3.2.5 で規定される既定の `<faultstring>`。 */
            public const val DEFAULT_FAULT_STRING: String = "UPnPError"
        }
    }
}

/**
 * SOAP Fault を例外として扱う場合に送出される例外。
 *
 * [ActionResult.getOrThrow] により送出されるほか、DeviceHost のアクションハンドラから
 * 送出した場合は対応する SOAP Fault 応答としてクライアントへ返却される。
 *
 * @property error UPnP エラーコードおよび説明
 * @property faultCode SOAP `<faultcode>` 値
 * @property faultString SOAP `<faultstring>` 値
 */
public class SoapFaultException(
    public val error: UpnpError,
    public val faultCode: String = ActionResult.Fault.DEFAULT_FAULT_CODE,
    public val faultString: String = ActionResult.Fault.DEFAULT_FAULT_STRING,
) : IOException(
    buildString {
        append("SOAP Fault: code=").append(error.code)
        if (error.description.isNotEmpty()) {
            append(", description=").append(error.description)
        }
        if (faultString.isNotEmpty()) {
            append(" (").append(faultString).append(')')
        }
    },
)
