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

package net.mm2d.mmupnp.sample.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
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
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.Device
import net.mm2d.mmupnp.Service
import net.mm2d.mmupnp.cp.ControlPoint
import net.mm2d.mmupnp.cp.ControlPointConfig
import net.mm2d.mmupnp.cp.EventMessage
import net.mm2d.mmupnp.cp.SearchTarget

/**
 * UPnP ブラウザ参考実装アプリケーションのエントリーポイント。
 */
fun main() =
    application {
        Window(
            onCloseRequest = ::exitApplication,
            title = "mmupnp Browser",
        ) {
            BrowserApp()
        }
    }

@Composable
private fun BrowserApp() {
    var allowLoopback by remember { mutableStateOf(false) }
    var statusError by remember { mutableStateOf<String?>(null) }
    val controlPoint = remember(allowLoopback) {
        ControlPoint(
            config = ControlPointConfig(
                allowLoopback = allowLoopback,
            ),
        )
    }
    DisposableEffect(controlPoint) {
        onDispose {
            controlPoint.close()
        }
    }

    val isRunning by controlPoint.isRunning.collectAsState()
    val devices by controlPoint.devices.collectAsState()
    var selectedUdn by remember { mutableStateOf<String?>(null) }
    val selectedDevice = devices.firstOrNull { it.udn == selectedUdn }
    val scope = rememberCoroutineScope()

    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            scope.launch {
                                statusError = null
                                if (isRunning) {
                                    controlPoint.stop()
                                } else {
                                    try {
                                        controlPoint.start()
                                        val result = controlPoint.sendSearch(SearchTarget.All)
                                        if (!result.hasSucceeded) {
                                            statusError = "M-SEARCH の送信にすべて失敗しました"
                                        }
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
                                    val result = controlPoint.sendSearch(SearchTarget.All)
                                    if (!result.hasSucceeded) {
                                        statusError = "M-SEARCH の送信にすべて失敗しました"
                                    }
                                } catch (e: Exception) {
                                    statusError = e.message ?: e::class.simpleName
                                }
                            }
                        },
                        enabled = isRunning,
                    ) {
                        Text(text = "Send M-SEARCH")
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
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "Devices: ${devices.size}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                statusError?.let { errorMessage ->
                    Text(
                        text = "Error: $errorMessage",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                HorizontalDivider()
                Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    DeviceListPane(
                        devices = devices,
                        selectedUdn = selectedUdn,
                        onSelect = { selectedUdn = it.udn },
                        modifier = Modifier.width(300.dp).fillMaxHeight(),
                    )
                    VerticalDivider()
                    DeviceDetailPane(
                        controlPoint = controlPoint,
                        isRunning = isRunning,
                        device = selectedDevice,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceListPane(
    devices: List<Device>,
    selectedUdn: String?,
    onSelect: (Device) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (devices.isEmpty()) {
        Box(
            modifier = modifier.padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "No devices discovered",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }
    LazyColumn(modifier = modifier) {
        items(items = devices, key = { it.udn }) { device ->
            val selected = device.udn == selectedUdn
            Surface(
                color = if (selected) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surface
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(device) },
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = device.friendlyName.ifBlank { device.udn },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = device.deviceType,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = device.location,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun DeviceDetailPane(
    controlPoint: ControlPoint,
    isRunning: Boolean,
    device: Device?,
    modifier: Modifier = Modifier,
) {
    if (device == null) {
        Box(
            modifier = modifier.padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "Select a device to inspect DDD, SCPD, SOAP actions, and GENA events")
        }
        return
    }
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = device.friendlyName,
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(text = "UDN: ${device.udn}")
        Text(text = "DeviceType: ${device.deviceType}")
        Text(text = "Manufacturer: ${device.manufacturer}")
        Text(text = "ModelName: ${device.modelName}")
        Text(text = "Location: ${device.location}")
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Services (${device.services.size})",
            style = MaterialTheme.typography.titleMedium,
        )
        for (service in device.services) {
            ServiceCard(
                controlPoint = controlPoint,
                isRunning = isRunning,
                service = service,
            )
        }
    }
}

@Composable
private fun ServiceCard(
    controlPoint: ControlPoint,
    isRunning: Boolean,
    service: Service,
) {
    var subscribed by remember(service.eventSubUrl) { mutableStateOf(false) }
    var subscriptionError by remember(service.eventSubUrl) { mutableStateOf<String?>(null) }
    val eventLogs = remember(service.eventSubUrl) { mutableStateListOf<EventMessage>() }

    LaunchedEffect(controlPoint, service.eventSubUrl, subscribed, isRunning) {
        if (!subscribed || !isRunning) {
            return@LaunchedEffect
        }
        subscriptionError = null
        try {
            controlPoint.observeEvents(service).collect { message ->
                eventLogs.add(0, message)
                if (eventLogs.size > 10) {
                    eventLogs.removeAt(eventLogs.lastIndex)
                }
            }
        } catch (e: Exception) {
            subscriptionError = e.message ?: e::class.simpleName
            subscribed = false
        }
    }

    Surface(
        tonalElevation = 2.dp,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = service.serviceId,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = "Type: ${service.serviceType}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "SCPD: ${service.scpdUrl}",
                style = MaterialTheme.typography.labelSmall,
            )
            Text(
                text = "Control: ${service.controlUrl}",
                style = MaterialTheme.typography.labelSmall,
            )
            if (service.eventSubUrl.isNotBlank()) {
                Text(
                    text = "EventSub: ${service.eventSubUrl}",
                    style = MaterialTheme.typography.labelSmall,
                )
            }

            if (service.eventSubUrl.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { subscribed = !subscribed },
                        enabled = isRunning,
                    ) {
                        Text(text = if (subscribed) "Unsubscribe GENA" else "Subscribe GENA")
                    }
                    if (subscribed) {
                        Text(
                            text = "Observing events (${eventLogs.size} received)",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                subscriptionError?.let { error ->
                    Text(
                        text = "GENA Error: $error",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                for (event in eventLogs) {
                    val gapSuffix = if (event.hasGap) " [GAP]" else ""
                    Text(
                        text = "SEQ=${event.sequenceNumber}$gapSuffix: ${event.properties}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }

            val description = service.description
            if (description == null) {
                Text(
                    text = "SCPD Status: not loaded (unavailable or failed)",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                Text(
                    text = "StateVariables (${description.stateVariables.size}): " +
                        description.stateVariables
                            .joinToString { "${it.name}:${it.dataType}" }
                            .ifEmpty { "-" },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (description.actions.isNotEmpty() && service.controlUrl.isNotBlank()) {
                    HorizontalDivider()
                    Text(
                        text = "SOAP Actions (${description.actions.size})",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    for (action in description.actions) {
                        ActionInvocationRow(
                            controlPoint = controlPoint,
                            service = service,
                            action = action,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionInvocationRow(
    controlPoint: ControlPoint,
    service: Service,
    action: Action,
) {
    val inArgs = remember(action) {
        action.arguments.filter { it.direction == ArgumentDirection.IN }
    }
    val argValues = remember(service.controlUrl, action.name) {
        mutableStateMapOf<String, String>()
    }
    var resultText by remember(service.controlUrl, action.name) { mutableStateOf<String?>(null) }
    var isError by remember(service.controlUrl, action.name) { mutableStateOf(false) }
    var invoking by remember(service.controlUrl, action.name) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Surface(
        tonalElevation = 4.dp,
        shape = MaterialTheme.shapes.extraSmall,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = action.name,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        scope.launch {
                            invoking = true
                            isError = false
                            try {
                                val args = inArgs.associate { it.name to argValues[it.name].orEmpty() }
                                when (val result = controlPoint.invokeAction(service, action, args)) {
                                    is ActionResult.Success -> {
                                        resultText = "Success: ${result.arguments}"
                                    }

                                    is ActionResult.Fault -> {
                                        isError = true
                                        resultText = "Fault ${result.error.code}: ${result.error.description}"
                                    }
                                }
                            } catch (e: Exception) {
                                isError = true
                                resultText = "Error: ${e.message ?: e::class.simpleName}"
                            } finally {
                                invoking = false
                            }
                        }
                    },
                    enabled = !invoking,
                ) {
                    Text(text = if (invoking) "Invoking..." else "Invoke")
                }
            }
            for (arg in inArgs) {
                OutlinedTextField(
                    value = argValues[arg.name].orEmpty(),
                    onValueChange = { argValues[arg.name] = it },
                    label = { Text(text = arg.name) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            resultText?.let { text ->
                Text(
                    text = text,
                    color = if (isError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
