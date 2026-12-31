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

import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.host.DeviceDefinition
import net.mm2d.mmupnp.host.DeviceHost
import net.mm2d.mmupnp.host.ServiceDefinition
import net.mm2d.mmupnp.internal.http.HttpServer
import java.net.URI
import java.security.MessageDigest

/**
 * サービス定義と確定した配信パスの組。
 */
internal data class ResolvedHostedService(
    val definition: ServiceDefinition,
    val scpdPath: String,
    val controlPath: String,
    val eventSubPath: String,
)

/**
 * UDA 1.1 仕様に準拠した DDD（デバイス記述）および SCPD（サービス記述）XML の生成器。
 */
internal object DescriptionGenerator {
    private const val DEVICE_NAMESPACE: String = "urn:schemas-upnp-org:device-1-0"
    private const val SERVICE_NAMESPACE: String = "urn:schemas-upnp-org:service-1-0"

    /**
     * [DeviceDefinition] 内の全サービス（埋め込みデバイス含む）に一意なパスを割り当てて解決する。
     */
    fun resolveServices(
        device: DeviceDefinition,
    ): Map<ServiceDefinition, ResolvedHostedService> {
        val result = linkedMapOf<ServiceDefinition, ResolvedHostedService>()
        val usedServiceIds = mutableSetOf<String>()
        val usedScpdPaths = mutableSetOf<String>()
        val usedControlPaths = mutableSetOf<String>()
        val usedEventSubPaths = mutableSetOf<String>()
        var index = 0
        fun visit(
            current: DeviceDefinition,
        ) {
            for (service in current.services) {
                validateServiceId(service.serviceId)
                require(usedServiceIds.add(service.serviceId)) {
                    "Duplicate serviceId in DeviceDefinition: ${service.serviceId}"
                }
                val id = index++
                val scpdPath = normalizeAndValidatePath(service.scpdPath, "/scpd/$id.xml", "scpdPath")
                val controlPath = normalizeAndValidatePath(service.controlPath, "/control/$id", "controlPath")
                val eventSubPath = normalizeAndValidatePath(service.eventSubPath, "/event/$id", "eventSubPath")
                require(scpdPath != DeviceHost.DESCRIPTION_PATH) {
                    "scpdPath conflicts with description path: $scpdPath"
                }
                require(usedScpdPaths.add(scpdPath)) {
                    "Duplicate scpdPath in DeviceDefinition: $scpdPath"
                }
                require(usedControlPaths.add(controlPath)) {
                    "Duplicate controlPath in DeviceDefinition: $controlPath"
                }
                require(usedEventSubPaths.add(eventSubPath)) {
                    "Duplicate eventSubPath in DeviceDefinition: $eventSubPath"
                }
                result[service] = ResolvedHostedService(
                    definition = service,
                    scpdPath = scpdPath,
                    controlPath = controlPath,
                    eventSubPath = if (service.stateVariables.any { it.sendEvents }) eventSubPath else "",
                )
            }
            for (embedded in current.embeddedDevices) {
                visit(embedded)
            }
        }
        visit(device)
        return result
    }

    // configId 自身を固定して全記述をハッシュし、UDA 1.1 の自由割当範囲の24ビットを使う。
    fun calculateConfigId(
        device: DeviceDefinition,
        resolvedServices: Map<ServiceDefinition, ResolvedHostedService>,
    ): Int {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(generateDeviceDescription(device, resolvedServices, 0).toByteArray())
        for (service in resolvedServices.values) {
            digest.update(generateServiceDescription(service.definition, 0).toByteArray())
        }
        val hash = digest.digest()
        return ((hash[0].toInt() and 0xff) shl 16) or
            ((hash[1].toInt() and 0xff) shl 8) or
            (hash[2].toInt() and 0xff)
    }

    /**
     * UDA 1.1 準拠のデバイス記述 XML（DDD）を生成する。
     */
    fun generateDeviceDescription(
        device: DeviceDefinition,
        resolvedServices: Map<ServiceDefinition, ResolvedHostedService>,
        configId: Int,
    ): String {
        val writer = XmlWriter()
        writer.declaration()
        writer.element(
            name = "root",
            attributes = mapOf(
                "xmlns" to DEVICE_NAMESPACE,
                "configId" to configId.toString(),
            ),
            indent = 0,
        ) {
            element(name = "specVersion", indent = 1) {
                textElement(name = "major", value = "1", indent = 2)
                textElement(name = "minor", value = "1", indent = 2)
            }
            writeDeviceElement(
                writer = this,
                device = device,
                resolvedServices = resolvedServices,
                indent = 1,
            )
        }
        return writer.toString()
    }

    /**
     * UDA 1.1 準拠のサービス記述 XML（SCPD）を生成する。
     */
    fun generateServiceDescription(
        service: ServiceDefinition,
        configId: Int,
    ): String {
        val writer = XmlWriter()
        writer.declaration()
        writer.element(
            name = "scpd",
            attributes = mapOf("xmlns" to SERVICE_NAMESPACE, "configId" to configId.toString()),
            indent = 0,
        ) {
            element(name = "specVersion", indent = 1) {
                textElement(name = "major", value = "1", indent = 2)
                textElement(name = "minor", value = "1", indent = 2)
            }
            if (service.actions.isNotEmpty()) {
                element(name = "actionList", indent = 1) {
                    for (action in service.actions) {
                        element(name = "action", indent = 2) {
                            textElement(name = "name", value = action.name, indent = 3)
                            if (action.arguments.isNotEmpty()) {
                                element(name = "argumentList", indent = 3) {
                                    for (arg in action.arguments) {
                                        element(name = "argument", indent = 4) {
                                            textElement(name = "name", value = arg.name, indent = 5)
                                            val dir = when (arg.direction) {
                                                ArgumentDirection.IN -> "in"
                                                ArgumentDirection.OUT -> "out"
                                            }
                                            textElement(name = "direction", value = dir, indent = 5)
                                            if (arg.isReturnValue) {
                                                emptyElement(name = "retval", indent = 5)
                                            }
                                            textElement(
                                                name = "relatedStateVariable",
                                                value = arg.relatedStateVariableName,
                                                indent = 5,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            element(name = "serviceStateTable", indent = 1) {
                for (variable in service.stateVariables) {
                    element(
                        name = "stateVariable",
                        attributes = mapOf("sendEvents" to if (variable.sendEvents) "yes" else "no"),
                        indent = 2,
                    ) {
                        textElement(name = "name", value = variable.name, indent = 3)
                        textElement(name = "dataType", value = variable.dataType, indent = 3)
                        variable.defaultValue?.let {
                            textElement(name = "defaultValue", value = it, indent = 3)
                        }
                        if (variable.allowedValues.isNotEmpty()) {
                            element(name = "allowedValueList", indent = 3) {
                                for (allowed in variable.allowedValues) {
                                    textElement(name = "allowedValue", value = allowed, indent = 4)
                                }
                            }
                        }
                        variable.allowedValueRange?.let { range ->
                            element(name = "allowedValueRange", indent = 3) {
                                textElement(name = "minimum", value = range.minimum, indent = 4)
                                textElement(name = "maximum", value = range.maximum, indent = 4)
                                range.step?.let { step ->
                                    textElement(name = "step", value = step, indent = 4)
                                }
                            }
                        }
                    }
                }
            }
        }
        return writer.toString()
    }

    private fun writeDeviceElement(
        writer: XmlWriter,
        device: DeviceDefinition,
        resolvedServices: Map<ServiceDefinition, ResolvedHostedService>,
        indent: Int,
    ) {
        writer.element(name = "device", indent = indent) {
            val child = indent + 1
            textElement(name = "deviceType", value = device.deviceType, indent = child)
            textElement(name = "friendlyName", value = device.friendlyName, indent = child)
            textElement(name = "manufacturer", value = device.manufacturer, indent = child)
            device.manufacturerUrl?.let {
                textElement(name = "manufacturerURL", value = it, indent = child)
            }
            device.modelDescription?.let {
                textElement(name = "modelDescription", value = it, indent = child)
            }
            textElement(name = "modelName", value = device.modelName, indent = child)
            device.modelNumber?.let {
                textElement(name = "modelNumber", value = it, indent = child)
            }
            device.modelUrl?.let {
                textElement(name = "modelURL", value = it, indent = child)
            }
            device.serialNumber?.let {
                textElement(name = "serialNumber", value = it, indent = child)
            }
            textElement(name = "UDN", value = device.udn, indent = child)
            device.upc?.let {
                textElement(name = "UPC", value = it, indent = child)
            }
            if (device.icons.isNotEmpty()) {
                element(name = "iconList", indent = child) {
                    for (icon in device.icons) {
                        element(name = "icon", indent = child + 1) {
                            textElement(name = "mimetype", value = icon.mimeType, indent = child + 2)
                            textElement(name = "width", value = icon.width.toString(), indent = child + 2)
                            textElement(name = "height", value = icon.height.toString(), indent = child + 2)
                            textElement(name = "depth", value = icon.depth.toString(), indent = child + 2)
                            textElement(name = "url", value = icon.url, indent = child + 2)
                        }
                    }
                }
            }
            if (device.services.isNotEmpty()) {
                element(name = "serviceList", indent = child) {
                    for (service in device.services) {
                        val resolved = resolvedServices.getValue(service)
                        element(name = "service", indent = child + 1) {
                            textElement(name = "serviceType", value = service.serviceType, indent = child + 2)
                            textElement(name = "serviceId", value = service.serviceId, indent = child + 2)
                            textElement(name = "SCPDURL", value = resolved.scpdPath, indent = child + 2)
                            textElement(name = "controlURL", value = resolved.controlPath, indent = child + 2)
                            textElement(name = "eventSubURL", value = resolved.eventSubPath, indent = child + 2)
                        }
                    }
                }
            }
            if (device.embeddedDevices.isNotEmpty()) {
                element(name = "deviceList", indent = child) {
                    for (embedded in device.embeddedDevices) {
                        writeDeviceElement(
                            writer = this,
                            device = embedded,
                            resolvedServices = resolvedServices,
                            indent = child + 1,
                        )
                    }
                }
            }
            device.presentationUrl?.let {
                textElement(name = "presentationURL", value = it, indent = child)
            }
        }
    }

    private fun normalizeAndValidatePath(
        configured: String,
        fallback: String,
        label: String,
    ): String {
        val trimmed = configured.trim()
        if (trimmed.isEmpty()) {
            return fallback
        }
        val normalized = if (trimmed.startsWith('/')) trimmed else "/$trimmed"
        validateHostedPath(
            path = normalized,
            label = label,
        )
        return normalized
    }

    private fun validateServiceId(
        serviceId: String,
    ) {
        require(serviceId.isNotBlank()) {
            "ServiceDefinition.serviceId must not be blank"
        }
        require(serviceId == serviceId.trim()) {
            "ServiceDefinition.serviceId must not have leading or trailing whitespace: '$serviceId'"
        }
        require(XmlWriter.hasOnlyAllowedXmlChars(serviceId)) {
            "ServiceDefinition.serviceId contains disallowed XML character or unpaired surrogate"
        }
    }

    private fun validateHostedPath(
        path: String,
        label: String,
    ) {
        require(!path.startsWith("//")) {
            "$label must not start with '//': $path"
        }
        require('?' !in path && '#' !in path) {
            "$label must not contain query or fragment: $path"
        }
        for (ch in path) {
            val code = ch.code
            require(code in 0x21..<0x7F) {
                "$label contains invalid character: $path"
            }
        }
        require(HttpServer.isSafePath(path)) {
            "$label is not a safe HTTP path: $path"
        }
        val parsed = try {
            URI(path)
        } catch (e: Exception) {
            throw IllegalArgumentException("$label is not a valid URI path: $path", e)
        }
        require(
            parsed.scheme == null &&
                parsed.rawAuthority == null &&
                parsed.rawQuery == null &&
                parsed.rawFragment == null &&
                parsed.rawPath == path,
        ) {
            "$label must be a plain origin-form path: $path"
        }
    }
}
