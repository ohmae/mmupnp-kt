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

import com.google.common.truth.Truth.assertThat
import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.AllowedValueRange
import net.mm2d.mmupnp.Argument
import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.StateVariable
import net.mm2d.mmupnp.host.DeviceDefinition
import net.mm2d.mmupnp.host.ServiceDefinition
import org.junit.Assert.assertThrows
import org.junit.Test

@Suppress("NonAsciiCharacters")
class XmlParserAndDescriptionTest {
    @Test
    fun `XmlParser 未宣言の名前空間プレフィックスや未エスケープのアンパサンドを含む実機XMLを寛容にパースする`() {
        val xml = "\uFEFF<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<root xmlns=\"urn:schemas-upnp-org:device-1-0\">\n" +
            "  <device>\n" +
            "    <deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>\n" +
            "    <friendlyName>Living Room & Audio</friendlyName>\n" +
            "    <manufacturer>Example Corp</manufacturer>\n" +
            "    <modelName>Player 1</modelName>\n" +
            "    <UDN>uuid:00000000-0000-0000-0000-000000000001</UDN>\n" +
            "    <dlna:X_DLNADOC>DMS-1.50</dlna:X_DLNADOC>\n" +
            "  </device>\n" +
            "</root>"

        val device = DescriptionParser.parseDeviceDescription(
            xml = xml,
            location = "http://192.168.1.10:8080/description.xml",
        )

        assertThat(device.udn).isEqualTo("uuid:00000000-0000-0000-0000-000000000001")
        assertThat(device.friendlyName).isEqualTo("Living Room & Audio")
    }

    @Test
    fun `XmlParser DOCTYPEやENTITY宣言と過度なネスト深度を拒否する`() {
        val xxeXml = """
            <?xml version="1.0"?>
            <!DOCTYPE root [
              <!ENTITY xxe SYSTEM "file:///etc/passwd">
            ]>
            <root>&xxe;</root>
        """.trimIndent()

        assertThrows(XmlParseException::class.java) {
            XmlParser.parse(xxeXml)
        }

        val deepXml = "<a>".repeat(70) + "</a>".repeat(70)
        assertThrows(XmlParseException::class.java) {
            XmlParser.parse(deepXml, maxDepth = 64)
        }
    }

    @Test
    fun `DescriptionGeneratorとDescriptionParser DDDとSCPDを往復変換できる`() {
        val serviceDef = ServiceDefinition(
            serviceType = "urn:schemas-upnp-org:service:Sample:1",
            serviceId = "urn:upnp-org:serviceId:Sample",
            actions = listOf(
                Action(
                    name = "Echo",
                    arguments = listOf(
                        Argument(
                            name = "Input",
                            direction = ArgumentDirection.IN,
                            relatedStateVariableName = "LastText",
                        ),
                        Argument(
                            name = "Output",
                            direction = ArgumentDirection.OUT,
                            relatedStateVariableName = "LastText",
                            isReturnValue = true,
                        ),
                    ),
                ),
            ),
            stateVariables = listOf(
                StateVariable(
                    name = "LastText",
                    dataType = "string",
                    sendEvents = true,
                    defaultValue = "hello",
                    allowedValues = listOf("hello", "world"),
                ),
                StateVariable(
                    name = "Volume",
                    dataType = "ui2",
                    sendEvents = false,
                    allowedValueRange = AllowedValueRange(
                        minimum = "0",
                        maximum = "100",
                        step = "1",
                    ),
                ),
            ),
        )
        val deviceDef = DeviceDefinition(
            udn = "uuid:00000000-0000-0000-0000-000000000002",
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "Test & Device",
            manufacturer = "mm2d.net",
            modelName = "TestModel",
            services = listOf(serviceDef),
        )

        val resolved = DescriptionGenerator.resolveServices(deviceDef)
        val dddXml = DescriptionGenerator.generateDeviceDescription(
            device = deviceDef,
            resolvedServices = resolved,
            configId = 1,
        )
        val parsedDevice = DescriptionParser.parseDeviceDescription(
            xml = dddXml,
            location = "http://192.168.1.20:49152/description.xml",
        )
        val parsedScpd = DescriptionParser.parseServiceDescription(
            resolved.getValue(serviceDef).scpdXml,
        )

        assertThat(parsedDevice.udn).isEqualTo(deviceDef.udn)
        assertThat(parsedDevice.friendlyName).isEqualTo("Test & Device")
        assertThat(parsedDevice.services).hasSize(1)
        assertThat(parsedDevice.services.first().scpdUrl)
            .isEqualTo("http://192.168.1.20:49152/scpd/0.xml")
        assertThat(parsedScpd.actions).hasSize(1)
        assertThat(parsedScpd.actions.first().name).isEqualTo("Echo")
        assertThat(parsedScpd.actions.first().findArgument("Output")?.isReturnValue).isTrue()
        assertThat(parsedScpd.stateVariables).hasSize(2)
        assertThat(parsedScpd.stateVariables[1].allowedValueRange?.maximum).isEqualTo("100")
    }
}
