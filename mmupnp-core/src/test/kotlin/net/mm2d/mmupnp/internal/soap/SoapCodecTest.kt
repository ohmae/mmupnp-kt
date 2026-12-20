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

import com.google.common.truth.Truth.assertThat
import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.Argument
import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.SoapFaultException
import net.mm2d.mmupnp.UpnpError
import net.mm2d.mmupnp.internal.http.HttpProtocolException
import net.mm2d.mmupnp.internal.xml.XmlParseException
import org.junit.Assert.assertThrows
import org.junit.Test

@Suppress("NonAsciiCharacters")
class SoapCodecTest {
    @Test
    fun `SoapCodec リクエストXMLがSCPDのIN引数順とXMLエスケープで生成される`() {
        val action = Action(
            name = "Browse",
            arguments = listOf(
                Argument("ObjectID", ArgumentDirection.IN, "A_ARG_TYPE_ObjectID"),
                Argument("BrowseFlag", ArgumentDirection.IN, "A_ARG_TYPE_BrowseFlag"),
                Argument("Result", ArgumentDirection.OUT, "A_ARG_TYPE_Result"),
            ),
        )
        val xml = SoapCodec.buildActionRequest(
            serviceType = "urn:schemas-upnp-org:service:ContentDirectory:1",
            actionName = "Browse",
            arguments = linkedMapOf(
                "BrowseFlag" to "BrowseDirectChildren",
                "ObjectID" to "0&<1>",
                "Extra" to "vendor",
            ),
            actionDefinition = action,
        )

        val objectIdPos = xml.indexOf("<ObjectID>0&amp;&lt;1&gt;</ObjectID>")
        val flagPos = xml.indexOf("<BrowseFlag>BrowseDirectChildren</BrowseFlag>")
        val extraPos = xml.indexOf("<Extra>vendor</Extra>")
        assertThat(objectIdPos).isGreaterThan(0)
        assertThat(flagPos).isGreaterThan(objectIdPos)
        assertThat(extraPos).isGreaterThan(flagPos)

        val parsed = SoapCodec.parseActionRequest(
            xml = xml,
            soapActionHeader = SoapCodec.buildSoapActionHeader(
                serviceType = "urn:schemas-upnp-org:service:ContentDirectory:1",
                actionName = "Browse",
            ),
        )
        assertThat(parsed.serviceType).isEqualTo("urn:schemas-upnp-org:service:ContentDirectory:1")
        assertThat(parsed.actionName).isEqualTo("Browse")
        assertThat(parsed.arguments).containsExactly(
            "ObjectID",
            "0&<1>",
            "BrowseFlag",
            "BrowseDirectChildren",
            "Extra",
            "vendor",
        ).inOrder()
    }

    @Test
    fun `SoapCodec レスポンスXMLはretval引数を先頭にしてOUT引数順で生成される`() {
        val action = Action(
            name = "Compute",
            arguments = listOf(
                Argument("FirstOut", ArgumentDirection.OUT, "V1"),
                Argument("ReturnVal", ArgumentDirection.OUT, "V2", isReturnValue = true),
                Argument("SecondOut", ArgumentDirection.OUT, "V3"),
            ),
        )
        val xml = SoapCodec.buildActionResponse(
            serviceType = "urn:schemas-upnp-org:service:Sample:1",
            actionName = "Compute",
            arguments = mapOf(
                "FirstOut" to "A",
                "ReturnVal" to "RET",
                "SecondOut" to "B",
            ),
            actionDefinition = action,
        )

        val retPos = xml.indexOf("<ReturnVal>RET</ReturnVal>")
        val firstPos = xml.indexOf("<FirstOut>A</FirstOut>")
        val secondPos = xml.indexOf("<SecondOut>B</SecondOut>")
        assertThat(retPos).isGreaterThan(0)
        assertThat(firstPos).isGreaterThan(retPos)
        assertThat(secondPos).isGreaterThan(firstPos)

        val parsed = SoapCodec.parseActionResponse(statusCode = 200, xml = xml)
        assertThat(parsed).isInstanceOf(ActionResult.Success::class.java)
        val success = parsed as ActionResult.Success
        assertThat(success.arguments).containsExactly(
            "ReturnVal",
            "RET",
            "FirstOut",
            "A",
            "SecondOut",
            "B",
        ).inOrder()
        assertThat(success.getOrThrow()["ReturnVal"]).isEqualTo("RET")
    }

    @Test
    fun `SoapCodec SOAP Faultの生成と寛容なパースが正しく動作する`() {
        val fault = ActionResult.Fault(
            error = UpnpError(701, "Transition not available"),
        )
        val xml = SoapCodec.buildFaultResponse(fault)
        val parsed = SoapCodec.parseActionResponse(statusCode = 500, xml = xml)
        assertThat(parsed).isEqualTo(fault)

        val exception = assertThrows(SoapFaultException::class.java) {
            parsed.getOrThrow()
        }
        assertThat(exception.error.code).isEqualTo(701)
        assertThat(exception.error.description).isEqualTo("Transition not available")
    }

    @Test
    fun `SoapCodec 異なるプレフィックスやHTTP200内Faultも寛容に解釈し不正Envelope名前空間は拒否する`() {
        val nonStandardPrefixFault = """
            <?xml version="1.0" encoding="utf-8"?>
            <SOAP-ENV:Envelope xmlns:SOAP-ENV="http://schemas.xmlsoap.org/soap/envelope/">
              <SOAP-ENV:Body>
                <SOAP-ENV:Fault>
                  <faultcode>SOAP-ENV:Client</faultcode>
                  <faultstring>UPnPError</faultstring>
                  <detail>
                    <UPnPError xmlns="urn:schemas-upnp-org:control-1-0">
                      <errorCode>402</errorCode>
                      <errorDescription>Invalid Args</errorDescription>
                    </UPnPError>
                  </detail>
                </SOAP-ENV:Fault>
              </SOAP-ENV:Body>
            </SOAP-ENV:Envelope>
        """.trimIndent()
        val parsed = SoapCodec.parseActionResponse(statusCode = 200, xml = nonStandardPrefixFault)
        assertThat(parsed).isInstanceOf(ActionResult.Fault::class.java)
        assertThat((parsed as ActionResult.Fault).error).isEqualTo(UpnpError.INVALID_ARGS)

        val badEnvelopeXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://example.invalid/wrong-soap">
              <s:Body>
                <u:Ping xmlns:u="urn:schemas-upnp-org:service:Sample:1"/>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        assertThrows(XmlParseException::class.java) {
            SoapCodec.parseActionRequest(
                xml = badEnvelopeXml,
                soapActionHeader = "\"urn:schemas-upnp-org:service:Sample:1#Ping\"",
            )
        }
    }

    @Test
    fun `SoapCodec SOAPACTIONヘッダの引用符省略とContent-Type判定を扱える`() {
        assertThat(
            SoapCodec.parseSoapActionHeader("urn:schemas-upnp-org:service:Sample:1#Ping"),
        ).isEqualTo("urn:schemas-upnp-org:service:Sample:1" to "Ping")
        assertThat(SoapCodec.parseSoapActionHeader("invalid-no-hash")).isNull()
        assertThat(SoapCodec.isXmlContentType("text/xml; charset=\"utf-8\"")).isTrue()
        assertThat(SoapCodec.isXmlContentType("TEXT/XML")).isTrue()
        assertThat(SoapCodec.isXmlContentType("application/json")).isFalse()
    }

    @Test
    fun `SoapCodec SOAPACTIONヘッダ生成で改行や制御文字や不正記号の混入を拒否する`() {
        assertThrows(HttpProtocolException::class.java) {
            SoapCodec.buildSoapActionHeader(
                serviceType = "urn:schemas-upnp-org:service:Sample:1\r\nX-Injected: evil",
                actionName = "Ping",
            )
        }
        assertThrows(HttpProtocolException::class.java) {
            SoapCodec.buildSoapActionHeader(
                serviceType = "urn:schemas-upnp-org:service:Sample:1",
                actionName = "Ping\nInjected",
            )
        }
        assertThrows(HttpProtocolException::class.java) {
            SoapCodec.buildSoapActionHeader(
                serviceType = "urn:schemas-upnp-org:service:Sample:1\"#Broken",
                actionName = "Ping",
            )
        }
    }

    @Test
    fun `SoapCodec 空Bodyや別アクション応答は拒否しOUT引数なし正当応答は受理する`() {
        val emptyBodyXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body/>
            </s:Envelope>
        """.trimIndent()
        assertThrows(XmlParseException::class.java) {
            SoapCodec.parseActionResponse(
                statusCode = 200,
                xml = emptyBodyXml,
                expectedActionName = "Ping",
            )
        }

        val wrongActionXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:OtherResponse xmlns:u="urn:schemas-upnp-org:service:Sample:1"/>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        assertThrows(XmlParseException::class.java) {
            SoapCodec.parseActionResponse(
                statusCode = 200,
                xml = wrongActionXml,
                expectedActionName = "Ping",
            )
        }

        val validNoOutXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:StopResponse xmlns:u="urn:schemas-upnp-org:service:Sample:1"/>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        val parsed = SoapCodec.parseActionResponse(
            statusCode = 200,
            xml = validNoOutXml,
            expectedActionName = "Stop",
        )
        assertThat(parsed).isEqualTo(ActionResult.Success(emptyMap()))
    }

    @Test
    fun `SoapCodec IN引数の欠落・重複・順序不正を検出し未知拡張要素は無視する`() {
        val action = Action(
            name = "PairAction",
            arguments = listOf(
                Argument("First", ArgumentDirection.IN, "V1"),
                Argument("Second", ArgumentDirection.IN, "V2"),
                Argument("Out", ArgumentDirection.OUT, "V3"),
            ),
        )
        // 正常（未知の拡張要素は無視される）
        val valid = SoapCodec.validateInputArguments(
            rawArguments = listOf(
                "VendorExt" to "ignored",
                "First" to "1",
                "Second" to "2",
            ),
            actionDefinition = action,
        )
        assertThat(valid).containsExactly("First", "1", "Second", "2").inOrder()

        // 必須 IN 引数の欠落
        assertThat(
            SoapCodec.validateInputArguments(
                rawArguments = listOf("First" to "1"),
                actionDefinition = action,
            ),
        ).isNull()

        // 同一 IN 引数の重複
        assertThat(
            SoapCodec.validateInputArguments(
                rawArguments = listOf("First" to "1", "First" to "dup", "Second" to "2"),
                actionDefinition = action,
            ),
        ).isNull()

        // IN 引数の順序不正
        assertThat(
            SoapCodec.validateInputArguments(
                rawArguments = listOf("Second" to "2", "First" to "1"),
                actionDefinition = action,
            ),
        ).isNull()
    }
}
