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

package net.mm2d.mmupnp.internal.soap

import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.UpnpError
import net.mm2d.mmupnp.internal.http.HttpHeaders
import net.mm2d.mmupnp.internal.http.HttpProtocolException
import net.mm2d.mmupnp.internal.xml.XmlElement
import net.mm2d.mmupnp.internal.xml.XmlParseException
import net.mm2d.mmupnp.internal.xml.XmlParser
import net.mm2d.mmupnp.internal.xml.XmlWriter

/**
 * 解析済みの SOAP アクション実行リクエスト（DeviceHost 側）。
 *
 * @property serviceType 要求で指定されたサービス種別
 * @property actionName 要求で指定されたアクション名
 * @property rawArguments 受信した XML 子要素の出現順リスト（重複・順序検証用）
 */
internal data class ParsedSoapRequest(
    val serviceType: String,
    val actionName: String,
    val rawArguments: List<Pair<String, String>>,
) {
    /**
     * 受信引数のマップ表現。
     */
    val arguments: Map<String, String>
        get() = linkedMapOf<String, String>().also { map ->
            for ([name, value] in rawArguments) {
                map[name] = value
            }
        }
}

/**
 * UDA 1.1 §3 に基づく SOAP 1.1 メッセージの生成および寛容なパースを行うコーデック。
 */
internal object SoapCodec {
    const val SOAP_ENVELOPE_NAMESPACE: String = "http://schemas.xmlsoap.org/soap/envelope/"
    const val SOAP_ENCODING_STYLE: String = "http://schemas.xmlsoap.org/soap/encoding/"
    const val UPNP_CONTROL_NAMESPACE: String = "urn:schemas-upnp-org:control-1-0"
    const val CONTENT_TYPE_XML_UTF8: String = "text/xml; charset=\"utf-8\""

    /**
     * `SOAPACTION` ヘッダ値（`"serviceType#actionName"`）を生成する。
     *
     * 改行・制御文字・引用符・`#` の不正混入がある場合は [HttpProtocolException] を送出する。
     */
    fun buildSoapActionHeader(
        serviceType: String,
        actionName: String,
    ): String {
        HttpHeaders.validateHeaderValue(serviceType)
        HttpHeaders.validateHeaderValue(actionName)
        if ('"' in serviceType || '#' in serviceType) {
            throw HttpProtocolException("Invalid character in SOAP serviceType")
        }
        if ('"' in actionName || '#' in actionName) {
            throw HttpProtocolException("Invalid character in SOAP actionName")
        }
        return "\"$serviceType#$actionName\""
    }

    /**
     * `SOAPACTION` ヘッダ値を `(serviceType, actionName)` に分解する。
     *
     * 前後のダブルクォートが省略された実機ヘッダにも対応する。
     */
    fun parseSoapActionHeader(
        header: String?,
    ): Pair<String, String>? {
        val trimmed = header?.trim()?.trim('"')?.trim() ?: return null
        val hashIndex = trimmed.indexOf('#')
        if (hashIndex <= 0 || hashIndex >= trimmed.length - 1) {
            return null
        }
        val serviceType = trimmed.substring(0, hashIndex).trim()
        val actionName = trimmed.substring(hashIndex + 1).trim()
        if (serviceType.isEmpty() || actionName.isEmpty()) {
            return null
        }
        return serviceType to actionName
    }

    /**
     * `CONTENT-TYPE` が `text/xml` であるかを判定する（UDA 1.1 §3.2.1）。
     */
    fun isXmlContentType(
        contentType: String?,
    ): Boolean {
        val mediaType = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return false
        return mediaType == "text/xml"
    }

    /**
     * UDA 1.1 §3.2.1 準拠の SOAP アクション呼び出し XML を生成する。
     *
     * [actionDefinition] が指定された場合、`IN` 引数は SCPD の定義順に出力する。
     */
    fun buildActionRequest(
        serviceType: String,
        actionName: String,
        arguments: Map<String, String>,
        actionDefinition: Action? = null,
    ): String {
        val orderedArgs = orderInputArguments(
            arguments = arguments,
            actionDefinition = actionDefinition,
        )
        val writer = XmlWriter()
        writer.declaration()
        writer.element(
            name = "s:Envelope",
            attributes = linkedMapOf(
                "xmlns:s" to SOAP_ENVELOPE_NAMESPACE,
                "s:encodingStyle" to SOAP_ENCODING_STYLE,
            ),
            indent = 0,
        ) {
            element(name = "s:Body", indent = 1) {
                if (orderedArgs.isEmpty()) {
                    emptyElement(
                        name = "u:$actionName",
                        attributes = mapOf("xmlns:u" to serviceType),
                        indent = 2,
                    )
                } else {
                    element(
                        name = "u:$actionName",
                        attributes = mapOf("xmlns:u" to serviceType),
                        indent = 2,
                    ) {
                        for ([name, value] in orderedArgs) {
                            textElement(
                                name = name,
                                value = value,
                                indent = 3,
                            )
                        }
                    }
                }
            }
        }
        return writer.toString()
    }

    /**
     * UDA 1.1 §3.2.2 準拠の SOAP アクション正常応答 XML を生成する。
     *
     * [actionDefinition] が指定された場合、`<retval/>` 引数を先頭にして全 `OUT` 引数を
     * SCPD の定義順に出力する。
     */
    fun buildActionResponse(
        serviceType: String,
        actionName: String,
        arguments: Map<String, String>,
        actionDefinition: Action? = null,
    ): String {
        val orderedArgs = orderOutputArguments(
            arguments = arguments,
            actionDefinition = actionDefinition,
        )
        val writer = XmlWriter()
        writer.declaration()
        writer.element(
            name = "s:Envelope",
            attributes = linkedMapOf(
                "xmlns:s" to SOAP_ENVELOPE_NAMESPACE,
                "s:encodingStyle" to SOAP_ENCODING_STYLE,
            ),
            indent = 0,
        ) {
            element(name = "s:Body", indent = 1) {
                if (orderedArgs.isEmpty()) {
                    emptyElement(
                        name = "u:${actionName}Response",
                        attributes = mapOf("xmlns:u" to serviceType),
                        indent = 2,
                    )
                } else {
                    element(
                        name = "u:${actionName}Response",
                        attributes = mapOf("xmlns:u" to serviceType),
                        indent = 2,
                    ) {
                        for ([name, value] in orderedArgs) {
                            textElement(
                                name = name,
                                value = value,
                                indent = 3,
                            )
                        }
                    }
                }
            }
        }
        return writer.toString()
    }

    /**
     * UDA 1.1 §3.2.5 準拠の SOAP Fault XML を生成する。
     */
    fun buildFaultResponse(
        fault: ActionResult.Fault,
    ): String {
        val writer = XmlWriter()
        writer.declaration()
        writer.element(
            name = "s:Envelope",
            attributes = linkedMapOf(
                "xmlns:s" to SOAP_ENVELOPE_NAMESPACE,
                "s:encodingStyle" to SOAP_ENCODING_STYLE,
            ),
            indent = 0,
        ) {
            element(name = "s:Body", indent = 1) {
                element(name = "s:Fault", indent = 2) {
                    textElement(
                        name = "faultcode",
                        value = fault.faultCode.ifBlank { ActionResult.Fault.DEFAULT_FAULT_CODE },
                        indent = 3,
                    )
                    textElement(
                        name = "faultstring",
                        value = fault.faultString.ifBlank { ActionResult.Fault.DEFAULT_FAULT_STRING },
                        indent = 3,
                    )
                    element(name = "detail", indent = 3) {
                        element(
                            name = "UPnPError",
                            attributes = mapOf("xmlns" to UPNP_CONTROL_NAMESPACE),
                            indent = 4,
                        ) {
                            textElement(
                                name = "errorCode",
                                value = fault.error.code.toString(),
                                indent = 5,
                            )
                            textElement(
                                name = "errorDescription",
                                value = fault.error.description,
                                indent = 5,
                            )
                        }
                    }
                }
            }
        }
        return writer.toString()
    }

    /**
     * DeviceHost が受信した SOAP リクエスト XML を解析する。
     *
     * UDA 1.1 §3.2.1 に従い、`<Envelope>` の名前空間が SOAP 1.1 でない場合は [XmlParseException] を送出する。
     */
    fun parseActionRequest(
        xml: String,
        soapActionHeader: String?,
    ): ParsedSoapRequest {
        val headerPair = parseSoapActionHeader(soapActionHeader)
        val root = XmlParser.parse(xml)
        if (!root.localName.equals("Envelope", ignoreCase = true)) {
            throw XmlParseException("Missing SOAP Envelope element: ${root.rawName}")
        }
        val envelopeNamespace = root.declaredNamespaceUri()
        if (envelopeNamespace != null && envelopeNamespace != SOAP_ENVELOPE_NAMESPACE) {
            throw XmlParseException("Invalid SOAP Envelope namespace: $envelopeNamespace")
        }
        val body = root.child("Body")
            ?: throw XmlParseException("Missing SOAP Body element")
        val actionElement = body.children.firstOrNull()
            ?: throw XmlParseException("Missing SOAP action element inside Body")

        val xmlServiceType = actionElement.declaredNamespaceUri()
        val serviceType = xmlServiceType?.takeIf { it.isNotBlank() }
            ?: headerPair?.first
            ?: throw XmlParseException("Missing serviceType in SOAP action")
        val actionName = actionElement.localName.takeIf { it.isNotBlank() }
            ?: headerPair?.second
            ?: throw XmlParseException("Missing action name in SOAP body")

        if (headerPair != null) {
            if (headerPair.second != actionName) {
                throw XmlParseException(
                    "SOAPACTION mismatch: header=${headerPair.second}, body=$actionName",
                )
            }
            if (xmlServiceType != null && headerPair.first != xmlServiceType) {
                throw XmlParseException(
                    "SOAPACTION serviceType mismatch: header=${headerPair.first}, body=$xmlServiceType",
                )
            }
        }

        val rawArguments = actionElement.children.map { child ->
            child.localName to child.text
        }
        return ParsedSoapRequest(
            serviceType = serviceType,
            actionName = actionName,
            rawArguments = rawArguments,
        )
    }

    /**
     * UDA 1.1 §3.2.1・§3.2.5・§2.7 に基づき、受信した入力引数リストを SCPD の `IN` 引数定義と照合する。
     *
     * - SCPD に定義されたすべての `IN` 引数が欠落なく、重複せず、定義順で出現していることを検証する。
     * - SCPD に定義されていない未知の要素はベンダー拡張として無視する（UDA 1.1 §3.2.1・§2.7）。
     * - 欠落・重複・順序不正を検出した場合は `null` を返す（呼び出し元で `402 Invalid Args` を返却する）。
     */
    fun validateInputArguments(
        rawArguments: List<Pair<String, String>>,
        actionDefinition: Action,
    ): Map<String, String>? {
        val expectedInNames = actionDefinition.arguments
            .filter { it.direction == ArgumentDirection.IN }
            .map { it.name }
        val expectedSet = expectedInNames.toSet()

        val matchedNames = mutableListOf<String>()
        val validated = linkedMapOf<String, String>()
        for ([name, value] in rawArguments) {
            if (name !in expectedSet) {
                // UDA 1.1 §3.2.1 / §2.7: 未知要素は無視する
                continue
            }
            if (name in validated) {
                // 同一 IN 引数の重複は 402 Invalid Args
                return null
            }
            matchedNames.add(name)
            validated[name] = value
        }
        // 必須 IN 引数の欠落または順序不正は 402 Invalid Args
        if (matchedNames != expectedInNames) {
            return null
        }
        return validated
    }

    /**
     * ControlPoint が受信した SOAP レスポンス（HTTP 200 / HTTP 500）を解析する。
     *
     * HTTP ステータスが 500 以外でも `<Fault>` 要素が含まれていれば [ActionResult.Fault] として解釈する。
     * 正常応答では `<Body>` 内に応答要素が存在することを確認し、[expectedActionName] が指定された場合は
     * `<actionNameResponse>`（大文字小文字無視）であることを検証する。
     */
    fun parseActionResponse(
        statusCode: Int,
        xml: String,
        expectedActionName: String? = null,
    ): ActionResult {
        val root = XmlParser.parse(xml)
        val body = if (root.localName.equals("Envelope", ignoreCase = true)) {
            root.child("Body") ?: throw XmlParseException("Missing SOAP Body element")
        } else {
            throw XmlParseException("Unexpected SOAP root element: ${root.rawName}")
        }

        val faultElement = body.child("Fault")
        if (faultElement != null) {
            return parseFaultElement(faultElement)
        }
        if (statusCode == 500) {
            throw XmlParseException("HTTP 500 response does not contain SOAP Fault element")
        }

        val responseElement = body.children.firstOrNull()
            ?: throw XmlParseException("Missing SOAP action response element in Body")
        if (expectedActionName != null) {
            val expectedLocalName = "${expectedActionName}Response"
            if (!responseElement.localName.equals(expectedLocalName, ignoreCase = true)) {
                throw XmlParseException(
                    "Unexpected SOAP response element: expected $expectedLocalName, " +
                        "got ${responseElement.localName}",
                )
            }
        }
        val arguments = linkedMapOf<String, String>()
        for (child in responseElement.children) {
            arguments[child.localName] = child.text
        }
        return ActionResult.Success(arguments)
    }

    private fun parseFaultElement(
        faultElement: XmlElement,
    ): ActionResult.Fault {
        val faultCode = faultElement.childText("faultcode")
            ?.ifBlank { ActionResult.Fault.DEFAULT_FAULT_CODE }
            ?: ActionResult.Fault.DEFAULT_FAULT_CODE
        val faultString = faultElement.childText("faultstring")
            ?.ifBlank { ActionResult.Fault.DEFAULT_FAULT_STRING }
            ?: ActionResult.Fault.DEFAULT_FAULT_STRING
        val upnpError = faultElement.child("detail")?.child("UPnPError")
        val errorCode = upnpError?.childText("errorCode")?.toIntOrNull() ?: 501
        val errorDescription = upnpError?.childText("errorDescription")
            ?: faultString
        return ActionResult.Fault(
            error = UpnpError(
                code = errorCode,
                description = errorDescription,
            ),
            faultCode = faultCode,
            faultString = faultString,
        )
    }

    private fun orderInputArguments(
        arguments: Map<String, String>,
        actionDefinition: Action?,
    ): List<Pair<String, String>> {
        if (actionDefinition == null) {
            return arguments.entries.map { it.key to it.value }
        }
        val ordered = mutableListOf<Pair<String, String>>()
        val included = mutableSetOf<String>()
        for (arg in actionDefinition.arguments) {
            if (arg.direction == ArgumentDirection.IN) {
                val value = arguments[arg.name]
                if (value != null) {
                    ordered.add(arg.name to value)
                    included.add(arg.name)
                }
            }
        }
        for ([name, value] in arguments) {
            if (name !in included) {
                ordered.add(name to value)
            }
        }
        return ordered
    }

    private fun orderOutputArguments(
        arguments: Map<String, String>,
        actionDefinition: Action?,
    ): List<Pair<String, String>> {
        if (actionDefinition == null) {
            return arguments.entries.map { it.key to it.value }
        }
        val outArgs = actionDefinition.arguments.filter { it.direction == ArgumentDirection.OUT }
        val retvalFirst = outArgs.filter { it.isReturnValue } + outArgs.filterNot { it.isReturnValue }
        val ordered = mutableListOf<Pair<String, String>>()
        val included = mutableSetOf<String>()
        for (arg in retvalFirst) {
            ordered.add(arg.name to (arguments[arg.name] ?: ""))
            included.add(arg.name)
        }
        for ([name, value] in arguments) {
            if (name !in included) {
                ordered.add(name to value)
            }
        }
        return ordered
    }
}
