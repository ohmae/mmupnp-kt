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

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.Argument
import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.StateVariable
import net.mm2d.mmupnp.UpnpError
import net.mm2d.mmupnp.host.DeviceDefinition
import net.mm2d.mmupnp.host.DeviceHost
import net.mm2d.mmupnp.host.DeviceHostConfig
import net.mm2d.mmupnp.host.HostedEndpoint
import net.mm2d.mmupnp.host.ServiceDefinition

internal const val SAMPLE_SERVICE_ID: String = "urn:upnp-org:serviceId:Sample"
internal const val SAMPLE_SERVICE_TYPE: String = "urn:schemas-upnp-org:service:Sample:1"

/**
 * サンプル UPnP デバイスの状態管理・SOAP アクション処理・GENA 状態通知をまとめるコントローラ。
 */
internal class SampleDeviceController(
    udn: String,
    friendlyName: String,
    config: DeviceHostConfig,
    initialMessage: String = "Ready",
    initialPingCount: Int = 0,
) : AutoCloseable {
    private val lock: Any = Any()

    val definition: DeviceDefinition = buildSampleDefinition(
        udn = udn,
        friendlyName = friendlyName,
    )

    private val host: DeviceHost = DeviceHost(
        device = definition,
        config = config,
    )

    private val _lastMessage: MutableStateFlow<String> = MutableStateFlow(initialMessage)
    private val _pingCount: MutableStateFlow<Int> = MutableStateFlow(initialPingCount)
    private val _actionLogs: MutableStateFlow<List<String>> = MutableStateFlow(emptyList())

    val isRunning: StateFlow<Boolean> = host.isRunning
    val endpoints: StateFlow<List<HostedEndpoint>> = host.endpoints
    val subscriptionCount: StateFlow<Int> = host.subscriptionCount
    val lastMessage: StateFlow<String> = _lastMessage.asStateFlow()
    val pingCount: StateFlow<Int> = _pingCount.asStateFlow()
    val actionLogs: StateFlow<List<String>> = _actionLogs.asStateFlow()

    init {
        host.updateStateVariables(
            serviceId = SAMPLE_SERVICE_ID,
            values = mapOf(
                "LastMessage" to initialMessage,
                "PingCount" to initialPingCount.toString(),
            ),
        )
        host.setActionHandler(SAMPLE_SERVICE_ID) { request ->
            when (request.actionName) {
                "Ping" -> handlePing(request["Message"].orEmpty())
                "GetStatus" -> handleGetStatus()
                else -> ActionResult.Fault(UpnpError.INVALID_ACTION)
            }
        }
    }

    suspend fun start() {
        host.start()
    }

    suspend fun stop() {
        host.stop()
    }

    suspend fun advertise() {
        host.advertise()
    }

    /**
     * `LastMessage` を更新し、全 GENA 購読者へ通知する。
     */
    fun updateMessage(
        message: String,
    ) {
        synchronized(lock) {
            _lastMessage.value = message
            host.updateStateVariables(
                serviceId = SAMPLE_SERVICE_ID,
                values = mapOf("LastMessage" to message),
            )
        }
    }

    override fun close() {
        host.close()
    }

    private fun handlePing(
        message: String,
    ): ActionResult {
        if (message.isBlank()) {
            appendLog("Ping -> Fault 402 (empty Message)")
            return ActionResult.Fault(UpnpError.INVALID_ARGS)
        }
        val reply = "Pong: $message"
        synchronized(lock) {
            val nextCount = _pingCount.value + 1
            _pingCount.value = nextCount
            _lastMessage.value = message
            host.updateStateVariables(
                serviceId = SAMPLE_SERVICE_ID,
                values = mapOf(
                    "LastMessage" to message,
                    "PingCount" to nextCount.toString(),
                ),
            )
            appendLogLocked("Ping(Message=\"$message\") -> Reply=\"$reply\"")
        }
        return ActionResult.Success(mapOf("Reply" to reply))
    }

    private fun handleGetStatus(): ActionResult {
        val currentMessage: String
        val currentCount: String
        synchronized(lock) {
            currentMessage = _lastMessage.value
            currentCount = _pingCount.value.toString()
            appendLogLocked("GetStatus -> Message=\"$currentMessage\", PingCount=$currentCount")
        }
        return ActionResult.Success(
            mapOf(
                "Message" to currentMessage,
                "PingCount" to currentCount,
            ),
        )
    }

    private fun appendLog(
        entry: String,
    ) {
        synchronized(lock) {
            appendLogLocked(entry)
        }
    }

    private fun appendLogLocked(
        entry: String,
    ) {
        val updated = buildList {
            add(entry)
            addAll(_actionLogs.value.take(MAX_LOG_ENTRIES - 1))
        }
        _actionLogs.value = updated
    }

    companion object {
        private const val MAX_LOG_ENTRIES: Int = 10

        internal fun buildSampleDefinition(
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
                        serviceType = SAMPLE_SERVICE_TYPE,
                        serviceId = SAMPLE_SERVICE_ID,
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
                            Action(
                                name = "GetStatus",
                                arguments = listOf(
                                    Argument(
                                        name = "Message",
                                        direction = ArgumentDirection.OUT,
                                        relatedStateVariableName = "LastMessage",
                                    ),
                                    Argument(
                                        name = "PingCount",
                                        direction = ArgumentDirection.OUT,
                                        relatedStateVariableName = "PingCount",
                                    ),
                                ),
                            ),
                        ),
                        stateVariables = listOf(
                            StateVariable(
                                name = "LastMessage",
                                dataType = "string",
                                sendEvents = true,
                                defaultValue = "Ready",
                            ),
                            StateVariable(
                                name = "PingCount",
                                dataType = "ui4",
                                sendEvents = true,
                                defaultValue = "0",
                            ),
                        ),
                    ),
                ),
            )
    }
}
