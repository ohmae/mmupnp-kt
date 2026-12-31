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

import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.AllowedValueRange
import net.mm2d.mmupnp.Argument
import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.Device
import net.mm2d.mmupnp.Icon
import net.mm2d.mmupnp.Service
import net.mm2d.mmupnp.ServiceDescription
import net.mm2d.mmupnp.StateVariable
import java.net.URI
import java.net.URISyntaxException

/**
 * デバイス記述（DDD）およびサービス記述（SCPD）の XML パーサー。
 */
internal object DescriptionParser {
    /**
     * デバイス記述 XML（DDD）を [Device] にパースする。
     *
     * `<URLBase>` が指定されていない場合は、リダイレクト後の最終取得 URL（[effectiveUrl]）を
     * 相対 URL 解決の基準 URL とする。
     */
    fun parseDeviceDescription(
        xml: String,
        location: String,
        effectiveUrl: String = location,
    ): Device {
        val root = XmlParser.parse(xml)
        val fallbackBaseUrl = effectiveUrl.ifBlank { location }
        // 実機には <URLBase> に不正な文字列や相対パスを書く例があるため、有効な絶対 URI の場合のみ採用する
        val urlBase = root.childText("URLBase")
            ?.takeIf { isValidAbsoluteUrl(it) }
            ?: fallbackBaseUrl
        val deviceElement = root.child("device")
            ?: throw XmlParseException("Missing <device> element in device description")
        return parseDeviceElement(
            element = deviceElement,
            location = location,
            baseUrl = urlBase,
        )
    }

    /**
     * サービス記述 XML（SCPD）を [ServiceDescription] にパースする。
     */
    fun parseServiceDescription(
        xml: String,
    ): ServiceDescription {
        val root = XmlParser.parse(xml)
        if (root.localName != "scpd") {
            throw XmlParseException("Expected <scpd> as the root element of service description")
        }
        val actions = root.child("actionList")
            ?.children("action")
            ?.mapNotNull(::parseAction)
            .orEmpty()
        val stateVariables = root.child("serviceStateTable")
            ?.children("stateVariable")
            ?.mapNotNull(::parseStateVariable)
            .orEmpty()
        return ServiceDescription(
            actions = actions,
            stateVariables = stateVariables,
        )
    }

    private fun parseDeviceElement(
        element: XmlElement,
        location: String,
        baseUrl: String,
    ): Device {
        val udn = element.childText("UDN").orEmpty()
        val deviceType = element.childText("deviceType").orEmpty()
        val friendlyName = element.childText("friendlyName").orEmpty()
        if (udn.isBlank()) {
            throw XmlParseException("Missing <UDN> element in <device>")
        }
        val icons = element.child("iconList")
            ?.children("icon")
            ?.mapNotNull { parseIcon(it, baseUrl) }
            .orEmpty()
        val services = element.child("serviceList")
            ?.children("service")
            ?.mapNotNull { parseService(it, baseUrl) }
            .orEmpty()
        val embeddedDevices = element.child("deviceList")
            ?.children("device")
            ?.map {
                parseDeviceElement(
                    element = it,
                    location = location,
                    baseUrl = baseUrl,
                )
            }
            .orEmpty()
        return Device(
            udn = udn,
            deviceType = deviceType,
            friendlyName = friendlyName,
            manufacturer = element.childText("manufacturer").orEmpty(),
            manufacturerUrl = element.childText("manufacturerURL")?.takeIf { it.isNotBlank() },
            modelDescription = element.childText("modelDescription")?.takeIf { it.isNotBlank() },
            modelName = element.childText("modelName").orEmpty(),
            modelNumber = element.childText("modelNumber")?.takeIf { it.isNotBlank() },
            modelUrl = element.childText("modelURL")?.takeIf { it.isNotBlank() },
            serialNumber = element.childText("serialNumber")?.takeIf { it.isNotBlank() },
            upc = element.childText("UPC")?.takeIf { it.isNotBlank() },
            presentationUrl = element.childText("presentationURL")
                ?.takeIf { it.isNotBlank() }
                ?.let { resolveUrl(baseUrl, it) },
            location = location,
            baseUrl = baseUrl,
            icons = icons,
            services = services,
            embeddedDevices = embeddedDevices,
        )
    }

    private fun parseIcon(
        element: XmlElement,
        baseUrl: String,
    ): Icon? {
        val url = element.childText("url")?.takeIf { it.isNotBlank() } ?: return null
        return Icon(
            mimeType = element.childText("mimetype").orEmpty(),
            width = element.childText("width")?.toIntOrNull() ?: 0,
            height = element.childText("height")?.toIntOrNull() ?: 0,
            depth = element.childText("depth")?.toIntOrNull() ?: 0,
            url = resolveUrl(baseUrl, url),
        )
    }

    private fun parseService(
        element: XmlElement,
        baseUrl: String,
    ): Service? {
        val serviceType = element.childText("serviceType")?.takeIf { it.isNotBlank() } ?: return null
        val serviceId = element.childText("serviceId")?.takeIf { it.isNotBlank() } ?: return null
        val scpdUrl = element.childText("SCPDURL")
            ?.takeIf { it.isNotBlank() }
            ?.let { resolveUrl(baseUrl, it) }
            .orEmpty()
        val controlUrl = element.childText("controlURL")
            ?.takeIf { it.isNotBlank() }
            ?.let { resolveUrl(baseUrl, it) }
            .orEmpty()
        val eventSubUrl = element.childText("eventSubURL")
            ?.takeIf { it.isNotBlank() }
            ?.let { resolveUrl(baseUrl, it) }
            .orEmpty()
        return Service(
            serviceType = serviceType,
            serviceId = serviceId,
            scpdUrl = scpdUrl,
            controlUrl = controlUrl,
            eventSubUrl = eventSubUrl,
        )
    }

    private fun parseAction(
        element: XmlElement,
    ): Action? {
        val name = element.childText("name")?.takeIf { it.isNotBlank() } ?: return null
        val arguments = element.child("argumentList")
            ?.children("argument")
            ?.mapNotNull(::parseArgument)
            .orEmpty()
        return Action(
            name = name,
            arguments = arguments,
        )
    }

    private fun parseArgument(
        element: XmlElement,
    ): Argument? {
        val name = element.childText("name")?.takeIf { it.isNotBlank() } ?: return null
        val directionText = element.childText("direction")?.lowercase() ?: return null
        val direction = when (directionText) {
            "in" -> ArgumentDirection.IN
            "out" -> ArgumentDirection.OUT
            else -> return null
        }
        val related = element.childText("relatedStateVariable").orEmpty()
        val isRetval = element.child("retval") != null
        return Argument(
            name = name,
            direction = direction,
            relatedStateVariableName = related,
            isReturnValue = isRetval,
        )
    }

    private fun parseStateVariable(
        element: XmlElement,
    ): StateVariable? {
        val name = element.childText("name")?.takeIf { it.isNotBlank() } ?: return null
        val dataType = element.childText("dataType").orEmpty()
        val sendEvents = !element.attribute("sendEvents").equals("no", ignoreCase = true)
        val defaultValue = element.childText("defaultValue")
        val allowedValues = element.child("allowedValueList")
            ?.children("allowedValue")
            ?.map { it.text.trim() }
            .orEmpty()
        val rangeElement = element.child("allowedValueRange")
        val allowedValueRange = if (rangeElement != null) {
            val min = rangeElement.childText("minimum")
            val max = rangeElement.childText("maximum")
            if (min != null && max != null) {
                AllowedValueRange(
                    minimum = min,
                    maximum = max,
                    step = rangeElement.childText("step")?.takeIf { it.isNotBlank() },
                )
            } else {
                null
            }
        } else {
            null
        }
        return StateVariable(
            name = name,
            dataType = dataType,
            sendEvents = sendEvents,
            defaultValue = defaultValue,
            allowedValues = allowedValues,
            allowedValueRange = allowedValueRange,
        )
    }

    /**
     * RFC 3986 に基づき相対 URL をベース URL に対して解決する。
     *
     * 実機の中には `<URLBase>http://192.168.1.1:8080</URLBase>`（末尾 `/` なし）と
     * 先頭 `/` なしの相対パス（例: `scpd/cds.xml`）を組み合わせる機器がある。
     * Java の `URI.resolve` はパスが空のベース URI に対して `http://host:portscpd/cds.xml` のように
     * 誤結合するため、ベース URI のパスが空の場合は `/` を補ってから解決する。
     */
    internal fun resolveUrl(
        baseUrl: String,
        reference: String,
    ): String {
        val trimmed = reference.trim()
        if (trimmed.isEmpty() || baseUrl.isBlank()) {
            return trimmed
        }
        return try {
            val rawBase = URI(baseUrl.trim())
            val normalizedBase = if (rawBase.scheme != null && rawBase.rawAuthority != null &&
                rawBase.rawPath.isNullOrEmpty()
            ) {
                URI("${baseUrl.trim()}/")
            } else {
                rawBase
            }
            normalizedBase.resolve(trimmed).toString()
        } catch (_: Exception) {
            trimmed
        }
    }

    private fun isValidAbsoluteUrl(
        candidate: String,
    ): Boolean =
        try {
            val uri = URI(candidate)
            uri.isAbsolute && !uri.host.isNullOrBlank()
        } catch (_: URISyntaxException) {
            false
        }
}
