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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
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
import kotlinx.coroutines.withTimeoutOrNull
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.SoapFaultException
import net.mm2d.mmupnp.UpnpError
import net.mm2d.mmupnp.UrlValidationPolicy
import net.mm2d.mmupnp.internal.gena.GenaCallbackValidator
import net.mm2d.mmupnp.internal.gena.GenaCodec
import net.mm2d.mmupnp.internal.http.HttpClient
import net.mm2d.mmupnp.internal.http.HttpHeaders
import net.mm2d.mmupnp.internal.http.HttpRequest
import net.mm2d.mmupnp.internal.http.HttpResponse
import net.mm2d.mmupnp.internal.http.HttpServer
import net.mm2d.mmupnp.internal.net.HostResolver
import net.mm2d.mmupnp.internal.net.NetworkInterfaceInfo
import net.mm2d.mmupnp.internal.net.NetworkInterfaces
import net.mm2d.mmupnp.internal.net.TargetUrlValidationException
import net.mm2d.mmupnp.internal.net.TargetUrlValidator
import net.mm2d.mmupnp.internal.net.ignoreIoException
import net.mm2d.mmupnp.internal.soap.SoapCodec
import net.mm2d.mmupnp.internal.ssdp.SsdpInterfaceTransport
import net.mm2d.mmupnp.internal.ssdp.SsdpMessage
import net.mm2d.mmupnp.internal.toImmutableList
import net.mm2d.mmupnp.internal.toImmutableMap
import net.mm2d.mmupnp.internal.xml.DescriptionGenerator
import net.mm2d.mmupnp.internal.xml.ResolvedHostedService
import net.mm2d.mmupnp.internal.xml.XmlParseException
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * [DeviceHost] の標準実装。
 */
internal class DefaultDeviceHost(
    private val device: DeviceDefinition,
    private val config: DeviceHostConfig,
    private val multicastPort: Int,
    hostResolver: HostResolver = HostResolver.SYSTEM,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val subscriptionCheckInterval: Duration = SUBSCRIPTION_CHECK_INTERVAL,
    private val onBeforeInitialAdvertise: (suspend () -> Unit)? = null,
    private val onHttpServerBound: ((Int) -> Unit)? = null,
    private val onBeforeSubscribeResponse: (suspend () -> Unit)? = null,
) : DeviceHost {
    internal data class AdvertisedTarget(
        val nt: String,
        val usn: String,
    ) {
        fun match(
            st: String,
        ): AdvertisedTarget? {
            if (st == SsdpMessage.SSDP_ALL || st == nt) {
                return this
            }
            if (!nt.startsWith("urn:") || !isCompatibleType(st, nt)) {
                return null
            }
            if (st.substringAfterLast(':').any { it !in '0'..'9' }) {
                return null
            }
            return AdvertisedTarget(st, "${usn.substringBefore("::")}::$st")
        }
    }

    private data class BoundInterface(
        val bootId: Int,
        val httpServer: HttpServer,
        val transport: SsdpInterfaceTransport,
        val endpoint: HostedEndpoint,
        val interfaceInfo: NetworkInterfaceInfo,
    ) {
        fun stop() {
            transport.stop()
            httpServer.stop()
        }
    }

    private data class PendingNotification(
        val seq: Long,
        val properties: Map<String, String>,
    )

    private class ActiveSubscription(
        val sid: String,
        val serviceId: String,
        val callbackUrls: List<String>,
        val sourceInterface: NetworkInterfaceInfo,
        var expiresAt: TimeMark,
        var nextSeq: Long,
        val deliveryChannel: Channel<PendingNotification>,
        val deliveryJob: Job,
    ) {
        fun stopDelivery() {
            deliveryChannel.close()
            deliveryJob.cancel()
        }
    }

    private val lifecycleMutex: Mutex = Mutex()
    private val resourceLock: Any = Any()
    private val stateLock: Any = Any()
    private val closed: AtomicBoolean = AtomicBoolean(false)

    // lifecycleMutex 内で起動ごとに採番する。
    private var lastBootId: Int = ((System.currentTimeMillis() / 1000L) and Int.MAX_VALUE.toLong()).toInt()
    private val resolvedServices = DescriptionGenerator.resolveServices(device)
    private val configId: Int = DescriptionGenerator.calculateConfigId(device, resolvedServices)
    private val servicesById: Map<String, ResolvedHostedService> =
        resolvedServices.values.associateBy { it.definition.serviceId }
    private val servicesByControlPath: Map<String, ResolvedHostedService> =
        resolvedServices.values.associateBy { it.controlPath }
    private val servicesByEventSubPath: Map<String, ResolvedHostedService> =
        resolvedServices.values
            .filter { it.eventSubPath.isNotEmpty() }
            .associateBy { it.eventSubPath }
    private val eventedVariablesByServiceId: Map<String, Set<String>> =
        resolvedServices.values.associate { resolved ->
            resolved.definition.serviceId to resolved.definition.stateVariables
                .filter { it.sendEvents }
                .map { it.name }
                .toSet()
        }
    private val dddXmlBytes: ByteArray = DescriptionGenerator
        .generateDeviceDescription(
            device = device,
            resolvedServices = resolvedServices,
            configId = configId,
        )
        .toByteArray(StandardCharsets.UTF_8)
    private val scpdByPath: Map<String, ByteArray> = resolvedServices.values.associate { service ->
        service.scpdPath to DescriptionGenerator.generateServiceDescription(service.definition, configId).toByteArray()
    }
    private val advertisedTargets: List<AdvertisedTarget> = buildAdvertisedTargets(device)

    private val callbackValidator: GenaCallbackValidator = GenaCallbackValidator(hostResolver = hostResolver)
    private val eventHttpClient: HttpClient = HttpClient(
        urlValidator = TargetUrlValidator(
            policy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
            allowLoopback = config.allowLoopback,
            hostResolver = hostResolver,
        ),
        connectTimeout = minOf(config.eventDeliveryTimeout, 5.seconds),
        readTimeout = config.eventDeliveryTimeout,
        totalTimeout = config.eventDeliveryTimeout,
        maxRedirects = 0,
        maxHeaderBytes = config.maxHeaderBytes,
        maxBodyBytes = config.maxBodyBytes,
        userAgent = "",
    )

    private val actionHandlers: MutableMap<String, ActionHandler> = mutableMapOf()
    private val stateValuesByServiceId: Map<String, LinkedHashMap<String, String>> =
        resolvedServices.values.associate { resolved ->
            val map = linkedMapOf<String, String>()
            for (variable in resolved.definition.stateVariables) {
                map[variable.name] = variable.defaultValue.orEmpty()
            }
            resolved.definition.serviceId to map
        }
    private val subscriptionsBySid: LinkedHashMap<String, ActiveSubscription> = linkedMapOf()

    private val _isRunning: MutableStateFlow<Boolean> = MutableStateFlow(false)
    private val _endpoints: MutableStateFlow<List<HostedEndpoint>> = MutableStateFlow(emptyList())
    private val _subscriptionCount: MutableStateFlow<Int> = MutableStateFlow(0)

    // 購読登録時は stateLock 内からも起動セッションを確認する。
    @Volatile
    private var scopeJob: CompletableJob? = null
    private val boundInterfaces: MutableList<BoundInterface> = mutableListOf()

    override val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    override val endpoints: StateFlow<List<HostedEndpoint>> = _endpoints.asStateFlow()
    override val subscriptionCount: StateFlow<Int> = _subscriptionCount.asStateFlow()

    override fun setActionHandler(
        serviceId: String,
        handler: ActionHandler?,
    ) {
        requireServiceExists(serviceId)
        synchronized(stateLock) {
            if (handler == null) {
                actionHandlers.remove(serviceId)
            } else {
                actionHandlers[serviceId] = handler
            }
        }
    }

    override fun updateStateVariables(
        serviceId: String,
        values: Map<String, String>,
    ) {
        requireServiceExists(serviceId)
        if (values.isEmpty()) {
            return
        }
        val eventedNames = eventedVariablesByServiceId.getValue(serviceId)
        synchronized(stateLock) {
            val stateMap = stateValuesByServiceId.getValue(serviceId)
            val changedEvented = linkedMapOf<String, String>()
            for ([name, value] in values) {
                if (name in stateMap) {
                    stateMap[name] = value
                }
                if (name in eventedNames) {
                    changedEvented[name] = value
                }
            }
            if (changedEvented.isEmpty()) {
                return
            }
            evictExpiredSubscriptionsLocked()
            val payload = changedEvented.toImmutableMap()
            for (sub in subscriptionsBySid.values) {
                if (sub.serviceId == serviceId) {
                    val seq = sub.nextSeq
                    sub.nextSeq = GenaCodec.nextEventKey(seq)
                    sub.deliveryChannel.trySend(
                        PendingNotification(
                            seq = seq,
                            properties = payload,
                        ),
                    )
                }
            }
        }
    }

    override fun stateVariables(
        serviceId: String,
    ): Map<String, String> {
        requireServiceExists(serviceId)
        return synchronized(stateLock) {
            stateValuesByServiceId.getValue(serviceId).toImmutableMap()
        }
    }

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
            val bootId = if (lastBootId == Int.MAX_VALUE) 1 else lastBootId + 1
            lastBootId = bootId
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
                            allowedMethods = HOST_ALLOWED_METHODS,
                            handler = { request ->
                                handleHttpRequest(
                                    request = request,
                                    sourceInterface = nif,
                                    hostScope = hostScope,
                                )
                            },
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
                                        bootId = bootId,
                                        message = message,
                                        transport = transport,
                                        endpoint = endpoint,
                                        hostScope = hostScope,
                                    )
                                },
                            )
                            startedBindings.add(
                                BoundInterface(
                                    bootId = bootId,
                                    httpServer = server,
                                    transport = transport,
                                    endpoint = endpoint,
                                    interfaceInfo = nif,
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
                    clearAllSubscriptions()
                    startedBindings.forEach { it.stop() }
                    childJob.cancelAndJoin()
                }
                throw e
            }

            childJob.invokeOnCompletion {
                releaseResources(expectedJob = childJob)
            }

            hostScope.launch {
                while (isActive) {
                    val interval = calculateAdvertisementRefreshInterval(config.advertisementMaxAge)
                    delay(interval)
                    val snapshot = synchronized(resourceLock) { boundInterfaces.toList() }
                    advertiseBindings(snapshot)
                }
            }

            hostScope.launch {
                while (isActive) {
                    delay(subscriptionCheckInterval)
                    synchronized(stateLock) {
                        evictExpiredSubscriptionsLocked()
                    }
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
        clearAllSubscriptions()
        currentBindings.forEach { it.stop() }
        return currentJob
    }

    private fun clearAllSubscriptions() {
        val toClose = synchronized(stateLock) {
            val copy = subscriptionsBySid.values.toList()
            subscriptionsBySid.clear()
            _subscriptionCount.value = 0
            copy
        }
        for (sub in toClose) {
            sub.stopDelivery()
        }
    }

    private fun evictExpiredSubscriptionsLocked() {
        var removedAny = false
        val iterator = subscriptionsBySid.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.expiresAt.hasPassedNow()) {
                entry.value.stopDelivery()
                iterator.remove()
                removedAny = true
            }
        }
        if (removedAny) {
            _subscriptionCount.value = subscriptionsBySid.size
        }
    }

    private suspend fun advertiseBindings(
        bindings: List<BoundInterface>,
    ) {
        for (binding in bindings) {
            for (target in advertisedTargets) {
                val payload = SsdpMessage.buildNotifyAlive(
                    location = binding.endpoint.descriptionUrl,
                    nt = target.nt,
                    usn = target.usn,
                    maxAge = config.advertisementMaxAge,
                    server = config.serverHeader,
                    bootId = binding.bootId,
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
        for (binding in bindings) {
            for (target in advertisedTargets) {
                val payload = SsdpMessage.buildNotifyByebye(
                    nt = target.nt,
                    usn = target.usn,
                    bootId = binding.bootId,
                    configId = configId,
                    multicastPort = multicastPort,
                )
                ignoreIoException { binding.transport.sendMulticast(payload) }
            }
        }
    }

    private fun handleSsdpMessage(
        bootId: Int,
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
        val matches = advertisedTargets.mapNotNull { it.match(st) }
        if (matches.isEmpty()) {
            return
        }
        val mx = message.mx ?: 1.seconds
        val maxDelayMillis = (mx.inWholeMilliseconds - 100L).coerceAtLeast(0L)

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

    private suspend fun handleHttpRequest(
        request: HttpRequest,
        sourceInterface: NetworkInterfaceInfo,
        hostScope: CoroutineScope,
    ): HttpResponse {
        val path = request.target.substringBefore('?')
        return when (request.method) {
            "GET", "HEAD" -> handleDescriptionRequest(request, path)

            "POST" -> {
                val service = servicesByControlPath[path]
                    ?: return HttpServer.simpleErrorResponse(404, "Not Found")
                handleSoapRequest(
                    request = request,
                    service = service,
                )
            }

            "SUBSCRIBE" -> {
                val service = servicesByEventSubPath[path]
                    ?: return HttpServer.simpleErrorResponse(404, "Not Found")
                handleSubscribeRequest(
                    request = request,
                    service = service,
                    sourceInterface = sourceInterface,
                    hostScope = hostScope,
                )
            }

            "UNSUBSCRIBE" -> {
                val service = servicesByEventSubPath[path]
                    ?: return HttpServer.simpleErrorResponse(404, "Not Found")
                handleUnsubscribeRequest(
                    request = request,
                    service = service,
                )
            }

            else -> HttpServer.simpleErrorResponse(405, "Method Not Allowed")
        }
    }

    private fun handleDescriptionRequest(
        request: HttpRequest,
        path: String,
    ): HttpResponse {
        val body = when (path) {
            DeviceHost.DESCRIPTION_PATH -> dddXmlBytes
            else -> scpdByPath[path]
        }
        if (body == null) {
            return if (path in servicesByControlPath || path in servicesByEventSubPath) {
                HttpServer.simpleErrorResponse(405, "Method Not Allowed")
            } else {
                HttpServer.simpleErrorResponse(404, "Not Found")
            }
        }
        return HttpResponse(
            version = request.version,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of("CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8),
            body = body,
        )
    }

    private suspend fun handleSoapRequest(
        request: HttpRequest,
        service: ResolvedHostedService,
    ): HttpResponse {
        // UDA 1.1 §3.2.1: text/xml 以外は 415 Unsupported Media Type を返す
        if (!SoapCodec.isXmlContentType(request.headers["Content-Type"])) {
            return HttpServer.simpleErrorResponse(415, "Unsupported Media Type")
        }
        if (SoapCodec.parseSoapActionHeader(request.headers["SOAPACTION"]) == null) {
            return HttpServer.simpleErrorResponse(400, "Bad Request")
        }
        val parsed = try {
            SoapCodec.parseActionRequest(
                xml = request.bodyAsXmlString(),
                soapActionHeader = request.headers["SOAPACTION"],
            )
        } catch (_: XmlParseException) {
            return soapFaultResponse(
                request = request,
                fault = ActionResult.Fault(UpnpError.INVALID_ARGS),
            )
        }

        if (!isCompatibleType(parsed.serviceType, service.definition.serviceType)) {
            return soapFaultResponse(
                request = request,
                fault = ActionResult.Fault(UpnpError.INVALID_ACTION),
            )
        }
        val actionDef = service.definition.actions.firstOrNull { it.name == parsed.actionName }
            ?: return soapFaultResponse(
                request = request,
                fault = ActionResult.Fault(UpnpError.INVALID_ACTION),
            )
        val validatedArguments = SoapCodec.validateInputArguments(
            rawArguments = parsed.rawArguments,
            actionDefinition = actionDef,
        ) ?: return soapFaultResponse(
            request = request,
            fault = ActionResult.Fault(UpnpError.INVALID_ARGS),
        )
        val handler = synchronized(stateLock) {
            actionHandlers[service.definition.serviceId]
        } ?: return soapFaultResponse(
            request = request,
            fault = ActionResult.Fault(UpnpError.ACTION_FAILED),
        )

        val result = try {
            handler.handle(
                ActionRequest(
                    serviceId = service.definition.serviceId,
                    serviceType = parsed.serviceType,
                    actionName = parsed.actionName,
                    arguments = validatedArguments,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: SoapFaultException) {
            ActionResult.Fault(
                error = e.error,
                faultCode = e.faultCode,
                faultString = e.faultString,
            )
        } catch (_: Exception) {
            ActionResult.Fault(UpnpError.ACTION_FAILED)
        }

        return when (result) {
            is ActionResult.Success -> {
                val xml = SoapCodec.buildActionResponse(
                    serviceType = parsed.serviceType,
                    actionName = parsed.actionName,
                    arguments = result.arguments,
                    actionDefinition = actionDef,
                )
                HttpResponse(
                    version = request.version,
                    statusCode = 200,
                    reasonPhrase = "OK",
                    headers = HttpHeaders.of("CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8),
                    body = xml.toByteArray(StandardCharsets.UTF_8),
                )
            }

            is ActionResult.Fault -> soapFaultResponse(
                request = request,
                fault = result,
            )
        }
    }

    private fun soapFaultResponse(
        request: HttpRequest,
        fault: ActionResult.Fault,
    ): HttpResponse {
        val xml = SoapCodec.buildFaultResponse(fault)
        return HttpResponse(
            version = request.version,
            statusCode = 500,
            reasonPhrase = "Internal Server Error",
            headers = HttpHeaders.of("CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8),
            body = xml.toByteArray(StandardCharsets.UTF_8),
        )
    }

    private suspend fun handleSubscribeRequest(
        request: HttpRequest,
        service: ResolvedHostedService,
        sourceInterface: NetworkInterfaceInfo,
        hostScope: CoroutineScope,
    ): HttpResponse {
        val sidHeader = request.headers["SID"]?.trim()
        val ntHeader = request.headers["NT"]?.trim()
        val callbackHeader = request.headers["CALLBACK"]?.trim()

        // UDA 1.1 Table 4-4 / 4-5: SID と NT / CALLBACK の併用は 400
        if (!sidHeader.isNullOrEmpty() && (!ntHeader.isNullOrEmpty() || !callbackHeader.isNullOrEmpty())) {
            return HttpServer.simpleErrorResponse(400, "Incompatible header fields")
        }

        val actualTimeout = resolveSubscriptionTimeout(request.headers["TIMEOUT"])

        if (!sidHeader.isNullOrEmpty()) {
            return renewSubscription(request, service.definition.serviceId, sidHeader, actualTimeout)
        }
        return createSubscription(
            request = request,
            serviceId = service.definition.serviceId,
            ntHeader = ntHeader,
            callbackHeader = callbackHeader,
            actualTimeout = actualTimeout,
            sourceInterface = sourceInterface,
            hostScope = hostScope,
        )
    }

    private fun renewSubscription(
        request: HttpRequest,
        serviceId: String,
        sid: String,
        actualTimeout: Duration,
    ): HttpResponse {
        val renewed = synchronized(stateLock) {
            evictExpiredSubscriptionsLocked()
            val existing = subscriptionsBySid[sid]
            if (existing == null || existing.serviceId != serviceId) {
                false
            } else {
                existing.expiresAt = timeSource.markNow() + actualTimeout
                true
            }
        }
        if (!renewed) {
            return HttpServer.simpleErrorResponse(412, "Precondition Failed")
        }
        return subscribeResponse(request, sid, actualTimeout)
    }

    private suspend fun createSubscription(
        request: HttpRequest,
        serviceId: String,
        ntHeader: String?,
        callbackHeader: String?,
        actualTimeout: Duration,
        sourceInterface: NetworkInterfaceInfo,
        hostScope: CoroutineScope,
    ): HttpResponse {
        if (!ntHeader.equals(GenaCodec.NT_UPNP_EVENT, ignoreCase = true)) {
            return HttpServer.simpleErrorResponse(412, "Precondition Failed")
        }
        val callbackUrls = GenaCodec.parseCallbackUrls(callbackHeader)
            ?: return HttpServer.simpleErrorResponse(412, "Precondition Failed")

        // UDA 2.0 改訂版 §4.1.1: 全 CALLBACK URL が同一ネットワークセグメントに属することを検証する
        try {
            callbackValidator.validateAll(
                urls = callbackUrls,
                sourceInterface = sourceInterface,
            )
        } catch (_: TargetUrlValidationException) {
            return HttpServer.simpleErrorResponse(412, "Precondition Failed")
        }

        val sid = "uuid:${UUID.randomUUID()}"
        val initialGate = CompletableDeferred<Boolean>()

        synchronized(stateLock) {
            // CALLBACK の名前解決中に停止・再起動した場合は旧セッションの購読を登録しない。
            if (scopeJob !== hostScope.coroutineContext[Job]) {
                return HttpServer.simpleErrorResponse(503, "Service Unavailable")
            }
            evictExpiredSubscriptionsLocked()
            val countForService = subscriptionsBySid.values.count { it.serviceId == serviceId }
            if (countForService >= config.maxSubscriptionsPerService) {
                return HttpServer.simpleErrorResponse(503, "Service Unavailable")
            }
            val eventedNames = eventedVariablesByServiceId.getValue(serviceId)
            val stateMap = stateValuesByServiceId.getValue(serviceId)
            val initialProperties = linkedMapOf<String, String>()
            for (name in eventedNames) {
                initialProperties[name] = stateMap[name].orEmpty()
            }
            // SEQ: 0 の初期イベントは差分通知チャネルと分離し、通知集中時でも消失しないようにする
            val initialNotification = PendingNotification(
                seq = 0L,
                properties = initialProperties.toImmutableMap(),
            )
            val channel = Channel<PendingNotification>(
                capacity = SUBSCRIPTION_QUEUE_CAPACITY,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )
            val deliveryJob = hostScope.launch {
                deliverNotifications(sid, callbackUrls, sourceInterface, initialGate, initialNotification, channel)
            }
            subscriptionsBySid[sid] = ActiveSubscription(
                sid = sid,
                serviceId = serviceId,
                callbackUrls = callbackUrls,
                sourceInterface = sourceInterface,
                expiresAt = timeSource.markNow() + actualTimeout,
                nextSeq = 1L,
                deliveryChannel = channel,
                deliveryJob = deliveryJob,
            )
            _subscriptionCount.value = subscriptionsBySid.size
        }

        onBeforeSubscribeResponse?.invoke()

        return subscribeResponse(request, sid, actualTimeout) { sent ->
            // UDA 1.1 §4.1.2: SUBSCRIBE 応答送信・TCP FIN 完了後に SEQ: 0 初期イベント配信を開始する
            initialGate.complete(sent)
        }
    }

    private fun subscribeResponse(
        request: HttpRequest,
        sid: String,
        actualTimeout: Duration,
        onAfterClose: ((Boolean) -> Unit)? = null,
    ): HttpResponse =
        HttpResponse(
            version = request.version,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.of(
                "SID" to sid,
                "TIMEOUT" to GenaCodec.formatTimeoutHeader(actualTimeout),
            ),
            onAfterClose = onAfterClose,
        )

    private suspend fun deliverNotifications(
        sid: String,
        callbackUrls: List<String>,
        sourceInterface: NetworkInterfaceInfo,
        initialGate: CompletableDeferred<Boolean>,
        initialNotification: PendingNotification,
        channel: Channel<PendingNotification>,
    ) {
        val responseSent = withTimeoutOrNull(config.httpTotalTimeout) {
            initialGate.await()
        } ?: false
        if (!responseSent) {
            // 配信ジョブ自身がここで終了するため、ジョブのキャンセルは不要
            synchronized(stateLock) {
                removeSubscriptionLocked(sid)
            }?.deliveryChannel?.close()
            return
        }
        deliverNotification(sid, initialNotification, callbackUrls, sourceInterface)
        for (notification in channel) {
            deliverNotification(sid, notification, callbackUrls, sourceInterface)
        }
    }

    private fun handleUnsubscribeRequest(
        request: HttpRequest,
        service: ResolvedHostedService,
    ): HttpResponse {
        val sidHeader = request.headers["SID"]?.trim()
        val ntHeader = request.headers["NT"]?.trim()
        val callbackHeader = request.headers["CALLBACK"]?.trim()

        // UDA 1.1 Table 4-6: SID と NT / CALLBACK の併用は 400
        if (!sidHeader.isNullOrEmpty() && (!ntHeader.isNullOrEmpty() || !callbackHeader.isNullOrEmpty())) {
            return HttpServer.simpleErrorResponse(400, "Incompatible header fields")
        }
        if (sidHeader.isNullOrEmpty()) {
            return HttpServer.simpleErrorResponse(412, "Precondition Failed")
        }

        val removed = synchronized(stateLock) {
            evictExpiredSubscriptionsLocked()
            val existing = subscriptionsBySid[sidHeader]
            if (existing == null || existing.serviceId != service.definition.serviceId) {
                null
            } else {
                removeSubscriptionLocked(sidHeader)
            }
        } ?: return HttpServer.simpleErrorResponse(412, "Precondition Failed")

        removed.stopDelivery()
        return HttpResponse(
            version = request.version,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.EMPTY,
        )
    }

    private fun removeSubscriptionLocked(
        sid: String,
    ): ActiveSubscription? {
        val removed = subscriptionsBySid.remove(sid) ?: return null
        _subscriptionCount.value = subscriptionsBySid.size
        return removed
    }

    private fun isSubscriptionActive(
        sid: String,
    ): Boolean =
        synchronized(stateLock) {
            val subscription = subscriptionsBySid[sid] ?: return@synchronized false
            if (subscription.expiresAt.hasPassedNow()) {
                removeSubscriptionLocked(sid)
                subscription.stopDelivery()
                false
            } else {
                true
            }
        }

    private suspend fun deliverNotification(
        sid: String,
        notification: PendingNotification,
        callbackUrls: List<String>,
        sourceInterface: NetworkInterfaceInfo,
    ) {
        if (!isSubscriptionActive(sid)) {
            return
        }
        val bodyBytes = GenaCodec
            .buildPropertySetXml(notification.properties)
            .toByteArray(StandardCharsets.UTF_8)
        val headers = HttpHeaders.of(
            "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
            "NT" to GenaCodec.NT_UPNP_EVENT,
            "NTS" to GenaCodec.NTS_PROPCHANGE,
            "SID" to sid,
            "SEQ" to notification.seq.toString(),
        )
        for (url in callbackUrls) {
            val endpoint = try {
                // 配信時にも毎回検証し、検証済み IP へ直接接続して DNS リバインディングを防ぐ
                withContext(Dispatchers.IO) {
                    callbackValidator.validateSingle(
                        url = url,
                        sourceInterface = sourceInterface,
                    )
                }
            } catch (_: TargetUrlValidationException) {
                continue
            }
            // URL の検証中や別の配信先の応答待ちにも購読期限を迎え得る。
            if (!isSubscriptionActive(sid)) {
                return
            }
            val delivered = try {
                val response = eventHttpClient.requestValidated(
                    method = "NOTIFY",
                    endpoint = endpoint,
                    headers = headers,
                    body = bodyBytes,
                )
                response.statusCode in 200..299
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (delivered) {
                return
            }
        }
    }

    internal fun resolveSubscriptionTimeout(
        header: String?,
    ): Duration {
        val maxAllowedSeconds = config.maxSubscriptionTimeout.inWholeSeconds.coerceAtLeast(1L)
        val defaultSeconds = config.defaultSubscriptionTimeout.inWholeSeconds.coerceIn(1L, maxAllowedSeconds)
        val requestedSeconds = GenaCodec.parseTimeoutHeader(header)?.inWholeSeconds ?: defaultSeconds
        // 内部の有効期限と TIMEOUT: Second-N ヘッダの値を整数秒で完全に一致させる
        return requestedSeconds.coerceIn(1L, maxAllowedSeconds).seconds
    }

    private fun requireServiceExists(
        serviceId: String,
    ) {
        if (serviceId !in servicesById) {
            throw IllegalArgumentException("Unknown serviceId: $serviceId")
        }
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

    internal companion object {
        private fun isCompatibleType(
            requested: String,
            defined: String,
        ): Boolean {
            if (requested == defined) {
                return true
            }
            val reqColon = requested.lastIndexOf(':')
            val defColon = defined.lastIndexOf(':')
            if (reqColon <= 0 || defColon <= 0) {
                return false
            }
            if (requested.substring(0, reqColon) != defined.substring(0, defColon)) {
                return false
            }
            val reqVersion = requested.substring(reqColon + 1).toIntOrNull() ?: return false
            val defVersion = defined.substring(defColon + 1).toIntOrNull() ?: return false
            return reqVersion in 1..defVersion
        }

        private val HOST_ALLOWED_METHODS: Set<String> = setOf("GET", "HEAD", "POST", "SUBSCRIBE", "UNSUBSCRIBE")
        private val SUBSCRIPTION_CHECK_INTERVAL: Duration = 5.seconds
        private const val SUBSCRIPTION_QUEUE_CAPACITY: Int = 64

        /**
         * UDA 1.1 §1.2.2 に従い、送信する `CACHE-CONTROL: max-age`（整数秒）の
         * 40% 以上 50% 未満の範囲でランダムな自動再広告間隔を算出する。
         */
        internal fun calculateAdvertisementRefreshInterval(
            advertisementMaxAge: Duration,
            random: Random = Random.Default,
        ): Duration {
            val seconds = advertisementMaxAge.inWholeSeconds.coerceAtLeast(1L)
            val minMillis = seconds * 400L
            val maxExclusiveMillis = seconds * 500L
            return random.nextLong(minMillis, maxExclusiveMillis).milliseconds
        }
    }
}
