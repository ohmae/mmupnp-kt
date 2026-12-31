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
import net.mm2d.mmupnp.internal.http.HttpHeaders
import net.mm2d.mmupnp.internal.http.HttpResponse
import net.mm2d.mmupnp.internal.http.HttpVersion
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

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
    fun `埋め込みデバイスのDDDまたはSCPDだけが変わると構成番号が変わる`() {
        val service = ServiceDefinition(
            serviceType = "urn:schemas-upnp-org:service:Sample:1",
            serviceId = "urn:upnp-org:serviceId:Sample",
            actions = emptyList(),
            stateVariables = emptyList(),
        )
        val child = DeviceDefinition(
            udn = "uuid:00000000-0000-0000-0000-000000000002",
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "Child",
            manufacturer = "mm2d.net",
            modelName = "TestModel",
            services = listOf(service),
        )
        val root = child.copy(
            udn = "uuid:00000000-0000-0000-0000-000000000001",
            services = listOf(service.copy(serviceId = "urn:upnp-org:serviceId:Root")),
        )

        fun configId(
            embedded: DeviceDefinition,
        ): Int {
            val device = root.copy(embeddedDevices = listOf(embedded))
            val services = DescriptionGenerator.resolveServices(device)
            val id = DescriptionGenerator.calculateConfigId(device, services)
            val attribute = "configId=\"$id\""
            assertThat(DescriptionGenerator.generateDeviceDescription(device, services, id)).contains(attribute)
            for (definition in services.keys) {
                assertThat(DescriptionGenerator.generateServiceDescription(definition, id)).contains(attribute)
            }
            return id
        }

        val original = configId(child)
        assertThat(configId(child.copy(friendlyName = "Changed"))).isNotEqualTo(original)
        val variable = StateVariable(name = "Status", dataType = "string", sendEvents = false)
        val changed = service.copy(stateVariables = listOf(variable))
        assertThat(configId(child.copy(services = listOf(changed)))).isNotEqualTo(original)
        assertThat(configId(child)).isEqualTo(original)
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

        val silent = serviceDef.copy(
            serviceId = "urn:upnp-org:serviceId:Silent",
            stateVariables = serviceDef.stateVariables.map { it.copy(sendEvents = false) },
        )
        val mixed = deviceDef.copy(services = listOf(serviceDef, silent))
        val mixedXml = DescriptionGenerator.generateDeviceDescription(
            mixed,
            DescriptionGenerator.resolveServices(mixed),
            1,
        )
        assertThat(mixedXml).contains("<eventSubURL>/event/0</eventSubURL>")
        assertThat(mixedXml).contains("<eventSubURL></eventSubURL>")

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
            DescriptionGenerator.generateServiceDescription(serviceDef, 1),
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

    @Test
    fun `DescriptionParser パスなしURLBaseに対する先頭スラッシュなし相対URLを正しく解決し不正URLBaseはフォールバックする`() {
        // 実機には <URLBase>http://192.0.2.10:8080</URLBase>（末尾 / なし）と scpd/cds.xml を返す機器がある
        assertThat(
            DescriptionParser.resolveUrl("http://192.0.2.10:8080", "scpd/cds.xml"),
        ).isEqualTo("http://192.0.2.10:8080/scpd/cds.xml")
        assertThat(
            DescriptionParser.resolveUrl("http://192.0.2.10:8080/desc.xml", "scpd/cds.xml"),
        ).isEqualTo("http://192.0.2.10:8080/scpd/cds.xml")

        val xmlWithBrokenUrlBase = """
            <?xml version="1.0" encoding="utf-8"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <URLBase>not-a-valid-url</URLBase>
              <device>
                <deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>
                <friendlyName>Fallback Base</friendlyName>
                <UDN>uuid:00000000-0000-0000-0000-000000000099</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:Sample:1</serviceType>
                    <serviceId>urn:upnp-org:serviceId:Sample</serviceId>
                    <SCPDURL>scpd.xml</SCPDURL>
                    <controlURL>/ctrl</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()
        val parsed = DescriptionParser.parseDeviceDescription(
            xml = xmlWithBrokenUrlBase,
            location = "http://192.0.2.10:8080/root/description.xml",
        )
        assertThat(parsed.baseUrl).isEqualTo("http://192.0.2.10:8080/root/description.xml")
        assertThat(parsed.services.first().scpdUrl).isEqualTo("http://192.0.2.10:8080/root/scpd.xml")
        assertThat(parsed.services.first().controlUrl).isEqualTo("http://192.0.2.10:8080/ctrl")
    }

    @Test
    fun `XmlWriter XML10で禁止された制御文字と単独サロゲートを除去しタブ改行と正常サロゲートペアは保持する`() {
        val writer = XmlWriter()
        writer.declaration()
        writer.textElement(
            name = "friendlyName",
            value = "Rec\u0000ord\u0007er\t1\nLine2\u001F\uD800A\uDC00B\uD83D\uDE00\uD840\uDC0B",
            attributes = mapOf("label" to "X\uD800Y\uDC00\uD83D\uDE00"),
            indent = 0,
        )
        val utf8Bytes = writer.toString().toByteArray(StandardCharsets.UTF_8)
        val parsed = XmlParser.parse(String(utf8Bytes, StandardCharsets.UTF_8))
        assertThat(parsed.text).isEqualTo("Recorder\t1\nLine2AB\uD83D\uDE00\uD840\uDC0B")
        assertThat(parsed.attribute("label")).isEqualTo("XY\uD83D\uDE00")
    }

    @Test
    fun `HttpResponse Content-Typeのcharset・BOM・先頭XML宣言・既定UTF8の優先順位で復号し誤検出しない`() {
        val shiftJis = Charset.forName("Shift_JIS")
        val sjisXml = "<?xml version=\"1.0\" encoding=\"Shift_JIS\"?><root><name>録画サーバー</name></root>"
        val sjisResponse = HttpResponse(
            version = HttpVersion.HTTP_1_1,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of("Content-Type" to "text/xml"),
            body = sjisXml.toByteArray(shiftJis),
        )
        assertThat(XmlParser.parse(sjisResponse.bodyAsXmlString()).childText("name")).isEqualTo("録画サーバー")

        // HTTP Content-Type に明示された charset は BOM や XML 宣言より優先される
        val httpOverrideResponse = HttpResponse(
            version = HttpVersion.HTTP_1_1,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of("Content-Type" to "text/xml; charset=\"utf-8\""),
            body = "<?xml version=\"1.0\" encoding=\"Shift_JIS\"?><root><name>優先テスト</name></root>"
                .toByteArray(StandardCharsets.UTF_8),
        )
        assertThat(XmlParser.parse(httpOverrideResponse.bodyAsXmlString()).childText("name")).isEqualTo("優先テスト")

        // UTF-8 BOM 付き XML（宣言が Shift_JIS でも BOM が優先され XmlParser で正常解析できる）
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val utf8BomResponse = HttpResponse(
            version = HttpVersion.HTTP_1_1,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of("Content-Type" to "text/xml"),
            body = utf8Bom + "<?xml version=\"1.0\" encoding=\"Shift_JIS\"?><root><name>BOM優先</name></root>"
                .toByteArray(StandardCharsets.UTF_8),
        )
        assertThat(XmlParser.parse(utf8BomResponse.bodyAsXmlString()).childText("name")).isEqualTo("BOM優先")

        // UTF-16BE BOM 付き XML
        val utf16Xml = "<?xml version=\"1.0\" encoding=\"UTF-16\"?><root><name>テレビBE</name></root>"
        val utf16BeResponse = HttpResponse(
            version = HttpVersion.HTTP_1_1,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of("Content-Type" to "text/xml"),
            body = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + utf16Xml.toByteArray(StandardCharsets.UTF_16BE),
        )
        assertThat(XmlParser.parse(utf16BeResponse.bodyAsXmlString()).childText("name")).isEqualTo("テレビBE")

        // UTF-16LE BOM 付き XML
        val utf16LeResponse = HttpResponse(
            version = HttpVersion.HTTP_1_1,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of("Content-Type" to "text/xml"),
            body = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + utf16Xml.toByteArray(StandardCharsets.UTF_16LE),
        )
        assertThat(XmlParser.parse(utf16LeResponse.bodyAsXmlString()).childText("name")).isEqualTo("テレビBE")

        // 不明な encoding 指定は UTF-8 にフォールバックして XmlParser で解析できる
        val unknownEncodingResponse = HttpResponse(
            version = HttpVersion.HTTP_1_1,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of("Content-Type" to "text/xml"),
            body = "<?xml version=\"1.0\" encoding=\"X-UNKNOWN-999\"?><root><name>既定UTF8</name></root>"
                .toByteArray(StandardCharsets.UTF_8),
        )
        assertThat(XmlParser.parse(unknownEncodingResponse.bodyAsXmlString()).childText("name")).isEqualTo("既定UTF8")

        // xml-stylesheet・コメント・CDATA・本文中の文字列から encoding を誤検出しないこと
        val nonDeclarationSamples = listOf(
            "<?xml-stylesheet type=\"text/xsl\" encoding=\"Shift_JIS\"?><root><name>スタイルシート</name></root>",
            "<!-- <?xml version=\"1.0\" encoding=\"Shift_JIS\"?> --><root><name>コメント</name></root>",
            "<root><name>本文</name><raw><![CDATA[<?xml version=\"1.0\" encoding=\"Shift_JIS\"?>]]></raw></root>",
            "<root><name>テキスト</name><hint>encoding=\"Shift_JIS\"</hint></root>",
        )
        for (sample in nonDeclarationSamples) {
            val response = HttpResponse(
                version = HttpVersion.HTTP_1_1,
                statusCode = 200,
                reasonPhrase = "OK",
                headers = HttpHeaders.of("Content-Type" to "text/xml"),
                body = sample.toByteArray(StandardCharsets.UTF_8),
            )
            val parsed = XmlParser.parse(response.bodyAsXmlString())
            assertThat(parsed.childText("name")).isIn(listOf("スタイルシート", "コメント", "本文", "テキスト"))
        }
    }

    @Test
    fun `HttpResponse Content-Typeの独立したcharsetパラメータのみを認識しx-charsetや引用符内を誤検出しない`() {
        val shiftJis = Charset.forName("Shift_JIS")

        // x-charset=Shift_JIS の後に正しい charset=UTF-8 がある場合は UTF-8 を採用する
        val xCharsetWithUtf8 = HttpResponse(
            version = HttpVersion.HTTP_1_1,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of("Content-Type" to "text/xml; x-charset=Shift_JIS; charset=UTF-8"),
            body = "<root><name>正しいUTF8</name></root>".toByteArray(StandardCharsets.UTF_8),
        )
        assertThat(XmlParser.parse(xCharsetWithUtf8.bodyAsXmlString()).childText("name")).isEqualTo("正しいUTF8")

        // 独立した charset がなく x-charset や他パラメータの引用符内に charset= がある場合はフォールバックする
        val quotedFakeCharset = HttpResponse(
            version = HttpVersion.HTTP_1_1,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of("Content-Type" to "text/xml; note=\"charset=Shift_JIS\"; x-charset=Shift_JIS"),
            body = "<root><name>フォールバックUTF8</name></root>".toByteArray(StandardCharsets.UTF_8),
        )
        assertThat(XmlParser.parse(quotedFakeCharset.bodyAsXmlString()).childText("name"))
            .isEqualTo("フォールバックUTF8")

        // 大文字小文字・前後空白・引用符付きの独立した charset パラメータは正しく認識する
        val spacedQuotedCharset = HttpResponse(
            version = HttpVersion.HTTP_1_1,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of("Content-Type" to "text/xml; note=\"charset=UTF-8\"; CHARSET = \"Shift_JIS\""),
            body = "<root><name>独立シフトJIS</name></root>".toByteArray(shiftJis),
        )
        assertThat(XmlParser.parse(spacedQuotedCharset.bodyAsXmlString()).childText("name"))
            .isEqualTo("独立シフトJIS")
    }
}
