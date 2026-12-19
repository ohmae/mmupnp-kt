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

package net.mm2d.mmupnp.host

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.mm2d.mmupnp.internal.http.HttpHeaders
import net.mm2d.mmupnp.internal.http.HttpRequest
import net.mm2d.mmupnp.internal.http.HttpResponse
import net.mm2d.mmupnp.internal.http.HttpServer
import net.mm2d.mmupnp.internal.net.NetworkInterfaces
import net.mm2d.mmupnp.internal.net.ignoreIoException
import net.mm2d.mmupnp.internal.ssdp.SsdpInterfaceTransport
import net.mm2d.mmupnp.internal.ssdp.SsdpMessage
import net.mm2d.mmupnp.internal.toImmutableList
import net.mm2d.mmupnp.internal.xml.DescriptionGenerator
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * [DeviceHost] の標準実装。
 */
internal class DefaultDeviceHost(
    private val device: DeviceDefinition,
    private val config: DeviceHostConfig,
    private val multicastPort: Int,
    private val onBeforeInitialAdvertise: (suspend () -> Unit)? = null,
    private val onHttpServerBound: ((Int) -> Unit)? = null,
) : DeviceHost {
    private data class AdvertisedTarget(
        val nt: String,
        val usn: String,
    )

    private data class BoundInterface(
        val httpServer: HttpServer,
        val transport: SsdpInterfaceTransport,
        val endpoint: HostedEndpoint,
    ) {
        fun stop() {
            transport.stop()
            httpServer.stop()
        }
    }

    private val lifecycleMutex: Mutex = Mutex()
    private val resourceLock: Any = Any()
    private val closed: AtomicBoolean = AtomicBoolean(false)

    private val bootIdCounter: AtomicInteger = AtomicInteger(
        (System.currentTimeMillis() / 1000L).toInt().coerceAtLeast(1),
    )
    private val configId: Int = 1
    private val resolvedServices = DescriptionGenerator.resolveServices(device)
    private val dddXmlBytes: ByteArray = DescriptionGenerator
        .generateDeviceDescription(
            device = device,
            resolvedServices = resolvedServices,
            configId = configId,
        )
        .toByteArray(StandardCharsets.UTF_8)
    private val scpdByPath: Map<String, ByteArray> = resolvedServices.values.associate { service ->
        service.scpdPath to service.scpdXml.toByteArray(StandardCharsets.UTF_8)
    }
    private val advertisedTargets: List<AdvertisedTarget> = buildAdvertisedTargets(device)

    private val _isRunning: MutableStateFlow<Boolean> = MutableStateFlow(false)
    private val _endpoints: MutableStateFlow<List<HostedEndpoint>> = MutableStateFlow(emptyList())

    private var scopeJob: CompletableJob? = null
    private val boundInterfaces: MutableList<BoundInterface> = mutableListOf()

    override val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    override val endpoints: StateFlow<List<HostedEndpoint>> = _endpoints.asStateFlow()

    override suspend fun start() {
        lifecycleMutex.withLock {
            if (closed.get()) {
                throw IllegalStateException("DeviceHost is already closed")
            }
            if (_isRunning.value) {
                return
            }
            val parentJob = config.coroutineContext[Job]
            if (parentJob != null && !parentJob.isActive) {
                throw CancellationException("Parent coroutine job is not active")
            }
            val childJob = SupervisorJob(parentJob)
            val baseContext = config.coroutineContext.minusKey(Job)
            val hostScope = CoroutineScope(Dispatchers.Default + baseContext + childJob)

            val startedBindings = mutableListOf<BoundInterface>()
            var lastError: Throwable? = null
            try {
                withContext(Dispatchers.IO) {
                    val selectedInterfaces = NetworkInterfaces.selectIpv4Interfaces(
                        configured = config.interfaces,
                        allowLoopback = config.allowLoopback,
                    )
                    if (selectedInterfaces.isEmpty()) {
                        throw IOException("No available IPv4 network interfaces for DeviceHost")
                    }
                    for (nif in selectedInterfaces) {
                        coroutineContext.ensureActive()
                        if (!childJob.isActive) {
                            throw CancellationException("Parent coroutine job was cancelled during start")
                        }
                        val server = HttpServer(
                            port = config.port,
                            bindAddress = nif.address,
                            serverHeader = config.serverHeader,
                            readTimeout = config.httpReadTimeout,
                            totalTimeout = config.httpTotalTimeout,
                            maxHeaderBytes = config.maxHeaderBytes,
                            maxBodyBytes = config.maxBodyBytes,
                            maxConcurrentConnections = config.maxConcurrentConnections,
                            handler = ::handleHttpRequest,
                        )
                        val transport = SsdpInterfaceTransport(
                            interfaceInfo = nif,
                            multicastPort = multicastPort,
                        )
                        try {
                            val boundPort = server.start(hostScope)
                            onHttpServerBound?.invoke(boundPort)
                            val ip = nif.address.hostAddress
                            val descriptionUrl = "http://$ip:$boundPort${DeviceHost.DESCRIPTION_PATH}"
                            val endpoint = HostedEndpoint(
                                interfaceName = nif.networkInterface.name,
                                address = ip,
                                port = boundPort,
                                descriptionUrl = descriptionUrl,
                            )
                            transport.start(
                                scope = hostScope,
                                onMulticastMessage = { message ->
                                    handleSsdpMessage(
                                        message = message,
                                        transport = transport,
                                        endpoint = endpoint,
                                        hostScope = hostScope,
                                    )
                                },
                            )
                            startedBindings.add(
                                BoundInterface(
                                    httpServer = server,
                                    transport = transport,
                                    endpoint = endpoint,
                                ),
                            )
                        } catch (e: Exception) {
                            lastError = e
                            transport.stop()
                            server.stop()
                        }
                    }
                    if (startedBindings.isEmpty()) {
                        throw IOException(
                            "Failed to bind HTTP/SSDP sockets on any IPv4 interface",
                            lastError,
                        )
                    }
                }
                onBeforeInitialAdvertise?.invoke()
                // 起動完了前に初回 ssdp:alive の送信を試みる（キャンセル時は catch で全解放する）
                advertiseBindings(startedBindings)
                currentCoroutineContext().ensureActive()

                val endpointSnapshot = startedBindings.map { it.endpoint }.toImmutableList()
                synchronized(resourceLock) {
                    if (closed.get()) {
                        throw IllegalStateException("DeviceHost is already closed")
                    }
                    if (!childJob.isActive) {
                        throw CancellationException("Parent coroutine job was cancelled during start")
                    }
                    scopeJob = childJob
                    boundInterfaces.addAll(startedBindings)
                    _endpoints.value = endpointSnapshot
                    _isRunning.value = true
                }
            } catch (e: Throwable) {
                withContext(NonCancellable) {
                    startedBindings.forEach { it.stop() }
                    childJob.cancelAndJoin()
                }
                throw e
            }

            childJob.invokeOnCompletion {
                releaseResources(expectedJob = childJob)
            }

            hostScope.launch {
                val interval = (config.advertisementMaxAge / 2).coerceAtLeast(1.seconds)
                while (isActive) {
                    delay(interval)
                    val snapshot = synchronized(resourceLock) { boundInterfaces.toList() }
                    advertiseBindings(snapshot)
                }
            }
        }
    }

    override suspend fun advertise() {
        val snapshot = synchronized(resourceLock) {
            if (!_isRunning.value || closed.get()) {
                throw IllegalStateException("DeviceHost is not running")
            }
            boundInterfaces.toList()
        }
        advertiseBindings(snapshot)
    }

    override suspend fun stop() {
        withContext(NonCancellable) {
            lifecycleMutex.withLock {
                val bindingsToNotify = synchronized(resourceLock) {
                    if (!_isRunning.value) {
                        emptyList()
                    } else {
                        boundInterfaces.toList()
                    }
                }
                if (bindingsToNotify.isNotEmpty()) {
                    sendByebye(bindingsToNotify)
                }
                val jobToJoin = releaseResources(expectedJob = null)
                jobToJoin?.cancelAndJoin()
            }
        }
    }

    override fun close() {
        closed.set(true)
        val jobToCancel = releaseResources(expectedJob = null)
        jobToCancel?.cancel()
    }

    private fun releaseResources(
        expectedJob: CompletableJob?,
    ): CompletableJob? {
        val currentJob: CompletableJob?
        val currentBindings: List<BoundInterface>
        synchronized(resourceLock) {
            if (expectedJob != null && scopeJob !== expectedJob) {
                return null
            }
            currentJob = scopeJob
            scopeJob = null
            currentBindings = boundInterfaces.toList()
            boundInterfaces.clear()
            _endpoints.value = emptyList()
            _isRunning.value = false
        }
        currentBindings.forEach { it.stop() }
        return currentJob
    }

    private suspend fun advertiseBindings(
        bindings: List<BoundInterface>,
    ) {
        val bootId = bootIdCounter.get()
        for (binding in bindings) {
            for (target in advertisedTargets) {
                val payload = SsdpMessage.buildNotifyAlive(
                    location = binding.endpoint.descriptionUrl,
                    nt = target.nt,
                    usn = target.usn,
                    maxAge = config.advertisementMaxAge,
                    server = config.serverHeader,
                    bootId = bootId,
                    configId = configId,
                    multicastPort = multicastPort,
                )
                ignoreIoException { binding.transport.sendMulticast(payload) }
            }
        }
    }

    private suspend fun sendByebye(
        bindings: List<BoundInterface>,
    ) {
        val bootId = bootIdCounter.get()
        for (binding in bindings) {
            for (target in advertisedTargets) {
                val payload = SsdpMessage.buildNotifyByebye(
                    nt = target.nt,
                    usn = target.usn,
                    bootId = bootId,
                    configId = configId,
                    multicastPort = multicastPort,
                )
                ignoreIoException { binding.transport.sendMulticast(payload) }
            }
        }
    }

    private fun handleSsdpMessage(
        message: SsdpMessage,
        transport: SsdpInterfaceTransport,
        endpoint: HostedEndpoint,
        hostScope: CoroutineScope,
    ) {
        if (message !is SsdpMessage.Request || message.method != "M-SEARCH") {
            return
        }
        val man = message.headers["MAN"]?.trim()
        if (!man.equals("\"ssdp:discover\"", ignoreCase = true)) {
            return
        }
        val st = message.st ?: return
        val remoteAddress = message.remoteAddress ?: return
        val remotePort = message.remotePort
        if (remotePort <= 0) {
            return
        }
        val matches = advertisedTargets.filter { target ->
            st == SsdpMessage.SSDP_ALL || target.nt == st
        }
        if (matches.isEmpty()) {
            return
        }
        val mx = message.mx ?: 1.seconds
        val maxDelayMillis = (mx.inWholeMilliseconds - 100L).coerceAtLeast(0L)
        val bootId = bootIdCounter.get()

        hostScope.launch {
            if (maxDelayMillis > 0L) {
                delay(Random.nextLong(0L, maxDelayMillis + 1L).milliseconds)
            }
            for (target in matches) {
                val payload = SsdpMessage.buildSearchResponse(
                    location = endpoint.descriptionUrl,
                    st = target.nt,
                    usn = target.usn,
                    maxAge = config.advertisementMaxAge,
                    server = config.serverHeader,
                    bootId = bootId,
                    configId = configId,
                )
                ignoreIoException {
                    transport.sendUnicast(
                        payload = payload,
                        address = remoteAddress,
                        port = remotePort,
                    )
                }
            }
        }
    }

    private fun handleHttpRequest(
        request: HttpRequest,
    ): HttpResponse {
        val path = request.target.substringBefore('?')
        val body = when (path) {
            DeviceHost.DESCRIPTION_PATH -> dddXmlBytes
            else -> scpdByPath[path]
        }
        if (body == null) {
            return HttpServer.simpleErrorResponse(
                statusCode = 404,
                reasonPhrase = "Not Found",
            )
        }
        return HttpResponse(
            version = request.version,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of("CONTENT-TYPE" to "text/xml; charset=\"utf-8\""),
            body = body,
        )
    }

    private fun buildAdvertisedTargets(
        root: DeviceDefinition,
    ): List<AdvertisedTarget> {
        val targets = mutableListOf<AdvertisedTarget>()
        targets.add(
            AdvertisedTarget(
                nt = SsdpMessage.ROOT_DEVICE,
                usn = "${root.udn}::${SsdpMessage.ROOT_DEVICE}",
            ),
        )
        fun visit(
            current: DeviceDefinition,
        ) {
            targets.add(
                AdvertisedTarget(
                    nt = current.udn,
                    usn = current.udn,
                ),
            )
            targets.add(
                AdvertisedTarget(
                    nt = current.deviceType,
                    usn = "${current.udn}::${current.deviceType}",
                ),
            )
            for (service in current.services) {
                targets.add(
                    AdvertisedTarget(
                        nt = service.serviceType,
                        usn = "${current.udn}::${service.serviceType}",
                    ),
                )
            }
            for (embedded in current.embeddedDevices) {
                visit(embedded)
            }
        }
        visit(root)
        return targets
    }
}
