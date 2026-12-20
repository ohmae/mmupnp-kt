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

import com.google.common.truth.Truth.assertThat
import net.mm2d.mmupnp.cp.ControlPointConfig
import net.mm2d.mmupnp.cp.EventMessage
import net.mm2d.mmupnp.host.ActionRequest
import net.mm2d.mmupnp.host.DeviceDefinition
import net.mm2d.mmupnp.host.DeviceHostConfig
import net.mm2d.mmupnp.host.ServiceDefinition
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.net.NetworkInterface

@Suppress("NonAsciiCharacters", "UNCHECKED_CAST")
class ImmutableModelTest {
    @Test
    fun `記述モデル 渡された可変コレクションを後から変更してもcopy経由でも値が変わらない`() {
        val allowed = mutableListOf("A")
        val stateVar = StateVariable(
            name = "Mode",
            dataType = "string",
            allowedValues = allowed,
        )
        allowed.add("B")
        assertThat(stateVar.allowedValues).containsExactly("A")
        assertThrows(UnsupportedOperationException::class.java) {
            (stateVar.allowedValues as MutableList<String>).add("C")
        }

        val args = mutableListOf(
            Argument(
                name = "In",
                direction = ArgumentDirection.IN,
                relatedStateVariableName = "Mode",
            ),
        )
        val action = Action(name = "SetMode", arguments = args)
        args.clear()
        assertThat(action.arguments).hasSize(1)
        assertThrows(UnsupportedOperationException::class.java) {
            (action.arguments as MutableList<Argument>).clear()
        }

        val actions = mutableListOf(action)
        val vars = mutableListOf(stateVar)
        val description = ServiceDescription(
            actions = actions,
            stateVariables = vars,
        )
        actions.clear()
        vars.clear()
        assertThat(description.actions).hasSize(1)
        assertThat(description.stateVariables).hasSize(1)

        val service = Service(
            serviceType = "urn:schemas-upnp-org:service:Sample:1",
            serviceId = "urn:upnp-org:serviceId:Sample",
            scpdUrl = "http://192.168.1.10/scpd.xml",
            controlUrl = "http://192.168.1.10/control",
            description = description,
        )
        val services = mutableListOf(service)
        val icons = mutableListOf(Icon("image/png", 48, 48, 24, "http://192.168.1.10/icon.png"))
        val embedded = mutableListOf(
            Device(
                udn = "uuid:00000000-0000-0000-0000-000000000301",
                deviceType = "urn:schemas-upnp-org:device:Basic:1",
                friendlyName = "Child",
            ),
        )
        val device = Device(
            udn = "uuid:00000000-0000-0000-0000-000000000300",
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "Root",
            icons = icons,
            services = services,
            embeddedDevices = embedded,
        )
        services.clear()
        icons.clear()
        embedded.clear()
        assertThat(device.services).hasSize(1)
        assertThat(device.icons).hasSize(1)
        assertThat(device.embeddedDevices).hasSize(1)
        assertThrows(UnsupportedOperationException::class.java) {
            (device.services as MutableList<Service>).clear()
        }

        val copiedServices = mutableListOf(service)
        val copied = device.copy(services = copiedServices)
        copiedServices.clear()
        assertThat(copied.services).hasSize(1)
    }

    @Test
    fun `ホスト定義と設定クラス 渡された可変コレクションを後から変更しても影響を受けない`() {
        val actions = mutableListOf(Action(name = "Ping"))
        val serviceDef = ServiceDefinition(
            serviceType = "urn:schemas-upnp-org:service:Sample:1",
            serviceId = "urn:upnp-org:serviceId:Sample",
            actions = actions,
        )
        actions.clear()
        assertThat(serviceDef.actions).hasSize(1)

        val services = mutableListOf(serviceDef)
        val deviceDef = DeviceDefinition(
            udn = "uuid:00000000-0000-0000-0000-000000000310",
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "Host",
            manufacturer = "mm2d.net",
            modelName = "Model",
            services = services,
        )
        services.clear()
        assertThat(deviceDef.services).hasSize(1)
        assertThrows(UnsupportedOperationException::class.java) {
            (deviceDef.services as MutableList<ServiceDefinition>).clear()
        }

        val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
        val nics = mutableListOf(loopback)
        val cpConfig = ControlPointConfig(interfaces = nics)
        val hostConfig = DeviceHostConfig(interfaces = nics)
        nics.clear()
        assertThat(cpConfig.interfaces).hasSize(1)
        assertThat(hostConfig.interfaces).hasSize(1)
        assertThrows(UnsupportedOperationException::class.java) {
            (cpConfig.interfaces as MutableList<NetworkInterface>).clear()
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (hostConfig.interfaces as MutableList<NetworkInterface>).clear()
        }
    }

    @Test
    fun `SOAPとGENAの不変モデル 渡された可変マップを後から変更しても値が変わらない`() {
        val resultMap = mutableMapOf("Reply" to "Pong")
        val success = ActionResult.Success(arguments = resultMap)
        resultMap["Reply"] = "Mutated"
        assertThat(success["Reply"]).isEqualTo("Pong")
        assertThrows(UnsupportedOperationException::class.java) {
            (success.arguments as MutableMap<String, String>).clear()
        }

        val eventMap = mutableMapOf("Status" to "Playing")
        val event = EventMessage(
            subscriptionId = "uuid:00000000-0000-0000-0000-000000000320",
            sequenceNumber = 0L,
            properties = eventMap,
        )
        eventMap["Status"] = "Stopped"
        assertThat(event["Status"]).isEqualTo("Playing")
        assertThrows(UnsupportedOperationException::class.java) {
            (event.properties as MutableMap<String, String>).clear()
        }

        val reqMap = mutableMapOf("Message" to "Hello")
        val req = ActionRequest(
            serviceId = "urn:upnp-org:serviceId:Sample",
            serviceType = "urn:schemas-upnp-org:service:Sample:1",
            actionName = "Ping",
            arguments = reqMap,
        )
        reqMap.clear()
        assertThat(req["Message"]).isEqualTo("Hello")
        assertThrows(UnsupportedOperationException::class.java) {
            (req.arguments as MutableMap<String, String>).clear()
        }
    }
}
