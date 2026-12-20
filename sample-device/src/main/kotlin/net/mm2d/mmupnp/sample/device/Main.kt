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
import net.mm2d.mmupnp.Udn
import net.mm2d.mmupnp.host.DeviceHostConfig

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
    var messageInput by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    val controller = remember(udn, friendlyName, allowLoopback) {
        SampleDeviceController(
            udn = udn,
            friendlyName = friendlyName,
            config = DeviceHostConfig(
                allowLoopback = allowLoopback,
            ),
        )
    }
    DisposableEffect(controller) {
        onDispose {
            controller.close()
        }
    }

    val isRunning by controller.isRunning.collectAsState()
    val endpoints by controller.endpoints.collectAsState()
    val subscriptionCount by controller.subscriptionCount.collectAsState()
    val lastMessage by controller.lastMessage.collectAsState()
    val pingCount by controller.pingCount.collectAsState()
    val actionLogs by controller.actionLogs.collectAsState()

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
                                    controller.stop()
                                } else {
                                    try {
                                        controller.start()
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
                                    controller.advertise()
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
                    text = "Status: ${if (isRunning) "Running" else "Stopped"} | " +
                        "Subscribers: $subscriptionCount",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(text = "UDN: ${controller.definition.udn}")
                Text(text = "DeviceType: ${controller.definition.deviceType}")
                Text(text = "LastMessage: $lastMessage | PingCount: $pingCount")

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = messageInput,
                        onValueChange = { messageInput = it },
                        label = { Text(text = "Update LastMessage (GENA NOTIFY)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            val next = messageInput.trim()
                            if (next.isNotEmpty()) {
                                controller.updateMessage(next)
                                messageInput = ""
                            }
                        },
                    ) {
                        Text(text = "Update & Notify")
                    }
                }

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
                HorizontalDivider()
                Text(
                    text = "Recent SOAP Actions (${actionLogs.size})",
                    style = MaterialTheme.typography.titleMedium,
                )
                if (actionLogs.isEmpty()) {
                    Text(
                        text = "No actions received yet",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    for (log in actionLogs) {
                        Text(
                            text = log,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}
