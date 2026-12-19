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

package net.mm2d.mmupnp.sample.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import kotlinx.coroutines.launch
import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.Argument
import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.StateVariable
import net.mm2d.mmupnp.Udn
import net.mm2d.mmupnp.host.DeviceDefinition
import net.mm2d.mmupnp.host.DeviceHost
import net.mm2d.mmupnp.host.DeviceHostConfig
import net.mm2d.mmupnp.host.ServiceDefinition

/**
 * UPnP デバイス参考実装アプリケーションのエントリーポイント。
 */
fun main() =
    application {
        Window(
            onCloseRequest = ::exitApplication,
            title = "mmupnp Device",
        ) {
            DeviceApp()
        }
    }

@Composable
private fun DeviceApp() {
    val udn = remember { Udn.random() }
    var friendlyName by remember { mutableStateOf("mmupnp Sample Device") }
    var allowLoopback by remember { mutableStateOf(false) }
    var statusError by remember { mutableStateOf<String?>(null) }

    val definition = remember(udn, friendlyName) {
        buildSampleDefinition(
            udn = udn,
            friendlyName = friendlyName,
        )
    }
    val host = remember(definition, allowLoopback) {
        DeviceHost(
            device = definition,
            config = DeviceHostConfig(
                allowLoopback = allowLoopback,
            ),
        )
    }
    DisposableEffect(host) {
        onDispose {
            host.close()
        }
    }

    val isRunning by host.isRunning.collectAsState()
    val endpoints by host.endpoints.collectAsState()
    val scope = rememberCoroutineScope()

    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "mmupnp Sample Device Host",
                    style = MaterialTheme.typography.headlineSmall,
                )
                OutlinedTextField(
                    value = friendlyName,
                    onValueChange = { friendlyName = it },
                    label = { Text(text = "Friendly Name") },
                    enabled = !isRunning,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            scope.launch {
                                statusError = null
                                if (isRunning) {
                                    host.stop()
                                } else {
                                    try {
                                        host.start()
                                    } catch (e: Exception) {
                                        statusError = e.message ?: e::class.simpleName
                                    }
                                }
                            }
                        },
                    ) {
                        Text(text = if (isRunning) "Stop" else "Start")
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                statusError = null
                                try {
                                    host.advertise()
                                } catch (e: Exception) {
                                    statusError = e.message ?: e::class.simpleName
                                }
                            }
                        },
                        enabled = isRunning,
                    ) {
                        Text(text = "Advertise (ssdp:alive)")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = allowLoopback,
                            onCheckedChange = { checked ->
                                if (!isRunning) {
                                    allowLoopback = checked
                                }
                            },
                            enabled = !isRunning,
                        )
                        Text(text = "Allow Loopback")
                    }
                }
                statusError?.let { errorMessage ->
                    Text(
                        text = "Error: $errorMessage",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                HorizontalDivider()
                Text(
                    text = "Status: ${if (isRunning) "Running" else "Stopped"}",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(text = "UDN: ${definition.udn}")
                Text(text = "DeviceType: ${definition.deviceType}")
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Endpoints (${endpoints.size})",
                    style = MaterialTheme.typography.titleMedium,
                )
                if (endpoints.isEmpty()) {
                    Text(text = "Not hosting")
                } else {
                    for (endpoint in endpoints) {
                        Text(
                            text = "${endpoint.interfaceName}: ${endpoint.descriptionUrl}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

private fun buildSampleDefinition(
    udn: String,
    friendlyName: String,
): DeviceDefinition =
    DeviceDefinition(
        udn = udn,
        deviceType = "urn:schemas-upnp-org:device:Basic:1",
        friendlyName = friendlyName,
        manufacturer = "mm2d.net",
        modelName = "Sample Device",
        services = listOf(
            ServiceDefinition(
                serviceType = "urn:schemas-upnp-org:service:Sample:1",
                serviceId = "urn:upnp-org:serviceId:Sample",
                actions = listOf(
                    Action(
                        name = "Ping",
                        arguments = listOf(
                            Argument(
                                name = "Message",
                                direction = ArgumentDirection.IN,
                                relatedStateVariableName = "LastMessage",
                            ),
                            Argument(
                                name = "Reply",
                                direction = ArgumentDirection.OUT,
                                relatedStateVariableName = "LastMessage",
                                isReturnValue = true,
                            ),
                        ),
                    ),
                ),
                stateVariables = listOf(
                    StateVariable(
                        name = "LastMessage",
                        dataType = "string",
                        sendEvents = true,
                        defaultValue = "",
                    ),
                ),
            ),
        ),
    )
