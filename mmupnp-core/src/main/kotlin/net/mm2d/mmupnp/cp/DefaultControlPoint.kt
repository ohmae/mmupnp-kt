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

package net.mm2d.mmupnp.cp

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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.Device
import net.mm2d.mmupnp.Service
import net.mm2d.mmupnp.internal.http.HttpClient
import net.mm2d.mmupnp.internal.http.HttpHeaders
import net.mm2d.mmupnp.internal.http.HttpResponse
import net.mm2d.mmupnp.internal.net.HostResolver
import net.mm2d.mmupnp.internal.net.NetworkInterfaceInfo
import net.mm2d.mmupnp.internal.net.NetworkInterfaces
import net.mm2d.mmupnp.internal.net.TargetUrlValidator
import net.mm2d.mmupnp.internal.soap.SoapCodec
import net.mm2d.mmupnp.internal.ssdp.SsdpInterfaceTransport
import net.mm2d.mmupnp.internal.ssdp.SsdpMessage
import net.mm2d.mmupnp.internal.toImmutableList
import net.mm2d.mmupnp.internal.xml.DescriptionParser
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * [ControlPoint] の標準実装。
 */
internal class DefaultControlPoint(
    private val config: ControlPointConfig,
    private val multicastPort: Int,
    hostResolver: HostResolver,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val expirationCheckInterval: Duration = EXPIRATION_CHECK_INTERVAL,
    private val onStartupHook: (suspend () -> Unit)? = null,
    private val onBeforeRegisterDevice: (suspend () -> Unit)? = null,
    private val onFetchStarted: ((String) -> Unit)? = null,
    private val onFetchFinished: ((String) -> Unit)? = null,
    private val onAfterByebyeHandled: ((String) -> Unit)? = null,
    private val onAfterCallbackServerStarted: (suspend (Int) -> Unit)? = null,
    private val onBeforeAutoRenewLock: (suspend () -> Unit)? = null,
    private val onAutoRenewSkippedStaleGeneration: (() -> Unit)? = null,
    private val onNotifyWaitingForRenew: (() -> Unit)? = null,
    private val onAfterExpirationSweep: (() -> Unit)? = null,
    private val sendSearchPacket: suspend (SsdpInterfaceTransport, ByteArray) -> Unit =
        { transport, payload -> transport.sendMulticast(payload) },
) : ControlPoint {
    private data class Route(
        val udn: String,
        val interfaceInfo: NetworkInterfaceInfo,
    )

    private data class Advertisement(
        val location: String,
        val interfaceInfo: NetworkInterfaceInfo,
    )

    private data class TrackedDevice(
        val device: Device,
        val advertisement: Advertisement,
        var bootId: Int?,
        val configId: Int?,
        var expiresAt: TimeMark,
        val registeredSequence: Long,
    )

    private class InFlightFetch(
        val sequence: Long,
        val advertisement: Advertisement,
        val udn: String?,
        var bootId: Int?,
        val configId: Int?,
        var expiresAt: TimeMark,
    )

    private val lifecycleMutex: Mutex = Mutex()
    private val resourceLock: Any = Any()
    private val stateLock: Any = Any()
    private val closed: AtomicBoolean = AtomicBoolean(false)

    private var activeSessionJob: CompletableJob? = null
    private var eventSequence: Long = 0L
    private val trackedDevices: LinkedHashMap<String, MutableMap<NetworkInterfaceInfo, TrackedDevice>> = linkedMapOf()
    private val activeFetches: MutableList<InFlightFetch> = mutableListOf()
    private val inFlightByAdvertisement: MutableMap<Advertisement, InFlightFetch> = mutableMapOf()
    private val minValidSequenceByRoute: MutableMap<Route, Long> = mutableMapOf()

    private val urlValidator: TargetUrlValidator = TargetUrlValidator(
        policy = config.urlValidationPolicy,
        allowLoopback = config.allowLoopback,
        hostResolver = hostResolver,
    )
    private val httpClient: HttpClient = HttpClient(
        urlValidator = urlValidator,
        connectTimeout = config.httpConnectTimeout,
        readTimeout = config.httpReadTimeout,
        totalTimeout = config.httpTotalTimeout,
        maxRedirects = config.maxRedirects,
        maxHeaderBytes = config.maxHeaderBytes,
        maxBodyBytes = config.maxBodyBytes,
        userAgent = config.userAgent,
    )
    private val genaEventManager: GenaEventManager = GenaEventManager(
        config = config,
        httpClient = httpClient,
        urlValidator = urlValidator,
        timeSource = timeSource,
        expirationCheckInterval = expirationCheckInterval,
        onAfterCallbackServerStarted = onAfterCallbackServerStarted,
        onBeforeAutoRenewLock = onBeforeAutoRenewLock,
        onAutoRenewSkippedStaleGeneration = onAutoRenewSkippedStaleGeneration,
        onNotifyWaitingForRenew = onNotifyWaitingForRenew,
        onAfterExpirationSweep = onAfterExpirationSweep,
    )

    private val _isRunning: MutableStateFlow<Boolean> = MutableStateFlow(false)
    private val _devices: MutableStateFlow<List<Device>> = MutableStateFlow(emptyList())
    private val _events: MutableSharedFlow<DiscoveryEvent> = MutableSharedFlow(extraBufferCapacity = 64)

    private var scopeJob: CompletableJob? = null
    private val transports: MutableList<SsdpInterfaceTransport> = mutableListOf()

    override val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    override val devices: StateFlow<List<Device>> = _devices.asStateFlow()
    override val events: SharedFlow<DiscoveryEvent> = _events.asSharedFlow()

    override suspend fun start() {
        lifecycleMutex.withLock {
            if (closed.get()) {
                throw IllegalStateException("ControlPoint is already closed")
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
            val cpScope = CoroutineScope(Dispatchers.Default + baseContext + childJob)

            val startedTransports = mutableListOf<SsdpInterfaceTransport>()
            val startedInterfaces = mutableListOf<NetworkInterfaceInfo>()
            var lastError: Throwable? = null
            try {
                withContext(Dispatchers.IO) {
                    val selectedInterfaces = NetworkInterfaces.selectIpv4Interfaces(
                        configured = config.interfaces,
                        allowLoopback = config.allowLoopback,
                    )
                    if (selectedInterfaces.isEmpty()) {
                        throw IOException("No available IPv4 network interfaces for ControlPoint")
                    }
                    for (nif in selectedInterfaces) {
                        coroutineContext.ensureActive()
                        if (!childJob.isActive) {
                            throw CancellationException("Parent coroutine job was cancelled during start")
                        }
                        val transport = SsdpInterfaceTransport(
                            interfaceInfo = nif,
                            multicastPort = multicastPort,
                        )
                        try {
                            transport.start(
                                scope = cpScope,
                                onMulticastMessage = { message ->
                                    handleSsdpMessage(
                                        sessionJob = childJob,
                                        message = message,
                                        interfaceInfo = nif,
                                        cpScope = cpScope,
                                    )
                                },
                                onUnicastMessage = { message ->
                                    handleSsdpMessage(
                                        sessionJob = childJob,
                                        message = message,
                                        interfaceInfo = nif,
                                        cpScope = cpScope,
                                    )
                                },
                            )
                            startedTransports.add(transport)
                            startedInterfaces.add(nif)
                        } catch (e: Exception) {
                            lastError = e
                            transport.stop()
                        }
                    }
                    if (startedTransports.isEmpty()) {
                        throw IOException(
                            "Failed to bind SSDP sockets on any IPv4 interface",
                            lastError,
                        )
                    }
                }
                onStartupHook?.invoke()
                currentCoroutineContext().ensureActive()
                synchronized(resourceLock) {
                    if (closed.get()) {
                        throw IllegalStateException("ControlPoint is already closed")
                    }
                    if (!childJob.isActive) {
                        throw CancellationException("Parent coroutine job was cancelled during start")
                    }
                    synchronized(stateLock) {
                        eventSequence = 0L
                        trackedDevices.clear()
                        activeFetches.clear()
                        inFlightByAdvertisement.clear()
                        minValidSequenceByRoute.clear()
                        activeSessionJob = childJob
                        _devices.value = emptyList()
                    }
                    scopeJob = childJob
                    transports.addAll(startedTransports)
                    genaEventManager.attachSession(
                        sessionJob = childJob,
                        scope = cpScope,
                        interfaces = startedInterfaces,
                    )
                    _isRunning.value = true
                }
            } catch (e: Throwable) {
                withContext(NonCancellable) {
                    startedTransports.forEach { it.stop() }
                    childJob.cancelAndJoin()
                }
                throw e
            }

            childJob.invokeOnCompletion {
                releaseResources(expectedJob = childJob)
            }

            cpScope.launch {
                while (isActive) {
                    delay(expirationCheckInterval)
                    evictExpiredDevices(sessionJob = childJob)
                }
            }
        }
    }

    override suspend fun sendSearch(
        target: SearchTarget,
        mx: Duration,
    ): SearchDispatchResult {
        val snapshot = synchronized(resourceLock) {
            if (!_isRunning.value || closed.get()) {
                throw IllegalStateException("ControlPoint is not running")
            }
            transports.toList()
        }
        val payload = SsdpMessage.buildSearchRequest(
            st = target.value,
            mx = mx,
            userAgent = config.userAgent,
            multicastPort = multicastPort,
        )
        var succeeded = 0
        for (transport in snapshot) {
            try {
                sendSearchPacket(transport, payload)
                succeeded++
            } catch (_: IOException) {
                // 一部の送信試行に失敗しても残りのトランスポートへ継続送信する
            }
        }
        return SearchDispatchResult(
            attemptedCount = snapshot.size,
            succeededCount = succeeded,
        )
    }

    override suspend fun fetchDevice(
        location: String,
        fetchServiceDescriptions: Boolean,
    ): Device {
        if (closed.get()) {
            throw IllegalStateException("ControlPoint is already closed")
        }
        val trimmedLocation = location.trim()
        if (trimmedLocation.isEmpty()) {
            throw IllegalArgumentException("Device location is blank")
        }
        val candidates = genaEventManager.activeInterfacesSnapshot()
        return fetchDeviceInternal(
            location = trimmedLocation,
            fetchServiceDescriptions = fetchServiceDescriptions,
            getResponse = { url ->
                httpClient.getForInterfaces(
                    url = url,
                    candidates = candidates,
                )
            },
        )
    }

    override suspend fun invokeAction(
        service: Service,
        actionName: String,
        arguments: Map<String, String>,
    ): ActionResult {
        if (closed.get()) {
            throw IllegalStateException("ControlPoint is already closed")
        }
        val controlUrl = service.controlUrl.trim()
        if (controlUrl.isEmpty()) {
            throw IllegalArgumentException("Service controlUrl is blank")
        }
        val trimmedAction = actionName.trim()
        if (trimmedAction.isEmpty()) {
            throw IllegalArgumentException("Action name is blank")
        }
        val actionDef = service.findAction(trimmedAction)
        val requestXml = SoapCodec.buildActionRequest(
            serviceType = service.serviceType,
            actionName = trimmedAction,
            arguments = arguments,
            actionDefinition = actionDef,
        )
        val [validatedEndpoint, _] = withContext(Dispatchers.IO) {
            urlValidator.validateForInterfaces(
                url = controlUrl,
                candidates = genaEventManager.activeInterfacesSnapshot(),
            )
        }
        val response = httpClient.requestValidated(
            method = "POST",
            endpoint = validatedEndpoint,
            headers = HttpHeaders.of(
                "CONTENT-TYPE" to SoapCodec.CONTENT_TYPE_XML_UTF8,
                "SOAPACTION" to SoapCodec.buildSoapActionHeader(
                    serviceType = service.serviceType,
                    actionName = trimmedAction,
                ),
            ),
            body = requestXml.toByteArray(StandardCharsets.UTF_8),
            includeUserAgent = true,
        )
        if (response.statusCode in 200..299 || response.statusCode == 500) {
            return SoapCodec.parseActionResponse(
                statusCode = response.statusCode,
                xml = response.bodyAsXmlString(),
                expectedActionName = trimmedAction,
            )
        }
        throw IOException(
            "SOAP action failed: HTTP ${response.statusCode} ${response.reasonPhrase}",
        )
    }

    override suspend fun subscribe(
        service: Service,
        requestedTimeout: Duration,
        autoRenew: Boolean,
    ): EventSubscription {
        if (closed.get()) {
            throw IllegalStateException("ControlPoint is already closed")
        }
        return genaEventManager.subscribe(
            service = service,
            requestedTimeout = requestedTimeout,
            autoRenew = autoRenew,
        )
    }

    override suspend fun stop() {
        withContext(NonCancellable) {
            lifecycleMutex.withLock {
                genaEventManager.shutdownAndUnsubscribeAllBestEffort()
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
        val currentTransports: List<SsdpInterfaceTransport>
        synchronized(resourceLock) {
            if (expectedJob != null && scopeJob !== expectedJob) {
                return null
            }
            currentJob = scopeJob
            scopeJob = null
            currentTransports = transports.toList()
            transports.clear()
            synchronized(stateLock) {
                activeSessionJob = null
                eventSequence = 0L
                trackedDevices.clear()
                activeFetches.clear()
                inFlightByAdvertisement.clear()
                minValidSequenceByRoute.clear()
                _devices.value = emptyList()
            }
            _isRunning.value = false
        }
        genaEventManager.releaseSession(expectedJob = expectedJob)
        currentTransports.forEach { it.stop() }
        return currentJob
    }

    private fun handleSsdpMessage(
        sessionJob: CompletableJob,
        message: SsdpMessage,
        interfaceInfo: NetworkInterfaceInfo,
        cpScope: CoroutineScope,
    ) {
        when (message) {
            is SsdpMessage.Response -> {
                if (message.statusCode == 200) {
                    handleDiscoveryNotice(
                        sessionJob = sessionJob,
                        message = message,
                        interfaceInfo = interfaceInfo,
                        cpScope = cpScope,
                    )
                }
            }

            is SsdpMessage.Request -> {
                if (message.method != "NOTIFY") {
                    return
                }
                when (message.nts?.lowercase()) {
                    SsdpMessage.NTS_ALIVE,
                    SsdpMessage.NTS_UPDATE,
                    -> handleDiscoveryNotice(
                        sessionJob = sessionJob,
                        message = message,
                        interfaceInfo = interfaceInfo,
                        cpScope = cpScope,
                    )

                    SsdpMessage.NTS_BYEBYE -> handleByebye(
                        interfaceInfo = interfaceInfo,
                        sessionJob = sessionJob,
                        message = message,
                    )
                }
            }
        }
    }

    private fun handleDiscoveryNotice(
        sessionJob: CompletableJob,
        message: SsdpMessage,
        interfaceInfo: NetworkInterfaceInfo,
        cpScope: CoroutineScope,
    ) {
        val location = message.location ?: return
        val advertisement = Advertisement(location, interfaceInfo)
        val noticeUdn = message.udn
        val update = message is SsdpMessage.Request && message.nts.equals(SsdpMessage.NTS_UPDATE, ignoreCase = true)
        val bootId = message.bootId
        val effectiveBootId = if (update) message.nextBootId() ?: return else bootId
        val maxAge = message.cacheControlMaxAge
        val expiresAt = timeSource.markNow() + (maxAge ?: DEFAULT_MAX_AGE)
        val configId = message.configId

        fun matches(
            recordedBootId: Int?,
            recordedConfigId: Int?,
        ): Boolean =
            recordedConfigId == configId && (recordedBootId == bootId || recordedBootId == effectiveBootId)

        val fetch: InFlightFetch = synchronized(stateLock) {
            if (activeSessionJob !== sessionJob) {
                return
            }
            val existing = trackedDevices.values.firstNotNullOfOrNull { routes ->
                routes[interfaceInfo]?.takeIf { it.advertisement == advertisement }
            }
            val route = noticeUdn?.let { trackedDevices[it]?.get(interfaceInfo) } ?: existing
            // 予告済みの変更では、登録済みの BOOTID はすでに次の値になっている。
            if (route?.bootId != null && bootId != null &&
                route.bootId != bootId && route.bootId != effectiveBootId
            ) {
                genaEventManager.invalidateSubscriptions(route.device, interfaceInfo)
            }
            val current = inFlightByAdvertisement[advertisement]
            // ssdp:update は次の BOOTID を即時に反映し、max-age がなければ広告期限を維持する。
            if (current != null && matches(current.bootId, current.configId)) {
                current.bootId = effectiveBootId
                if (!update || maxAge != null) current.expiresAt = expiresAt
                return
            }
            if (existing != null && matches(existing.bootId, existing.configId)) {
                existing.bootId = effectiveBootId
                if (!update || maxAge != null) existing.expiresAt = expiresAt
                inFlightByAdvertisement.remove(advertisement)
                return
            }
            val created = InFlightFetch(
                sequence = ++eventSequence,
                advertisement = advertisement,
                udn = noticeUdn,
                bootId = effectiveBootId,
                configId = configId,
                expiresAt = expiresAt,
            )
            activeFetches.add(created)
            inFlightByAdvertisement[advertisement] = created
            created
        }

        cpScope.launch {
            onFetchStarted?.invoke(location)
            try {
                val device = fetchCompleteDevice(
                    location = location,
                    interfaceInfo = interfaceInfo,
                )
                onBeforeRegisterDevice?.invoke()
                registerDevice(sessionJob, fetch, device)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 不正な LOCATION・到達不能・破損 XML は安全に無視する
            } finally {
                synchronized(stateLock) {
                    if (activeSessionJob === sessionJob) {
                        activeFetches.remove(fetch)
                        if (inFlightByAdvertisement[advertisement] === fetch) {
                            inFlightByAdvertisement.remove(advertisement)
                        }
                        pruneMinValidSequenceLocked()
                    }
                }
                onFetchFinished?.invoke(location)
            }
        }
    }

    private suspend fun fetchCompleteDevice(
        location: String,
        interfaceInfo: NetworkInterfaceInfo,
    ): Device =
        fetchDeviceInternal(
            location = location,
            fetchServiceDescriptions = true,
            getResponse = { url ->
                httpClient.get(
                    url = url,
                    sourceInterface = interfaceInfo,
                )
            },
        )

    private suspend fun fetchDeviceInternal(
        location: String,
        fetchServiceDescriptions: Boolean,
        getResponse: suspend (String) -> HttpResponse,
    ): Device {
        val dddResponse = getResponse(location)
        if (dddResponse.statusCode !in 200..299) {
            throw IOException(
                "Unexpected HTTP status for DDD: ${dddResponse.statusCode} ${dddResponse.reasonPhrase}",
            )
        }
        val parsed = withContext(Dispatchers.Default) {
            DescriptionParser.parseDeviceDescription(
                xml = dddResponse.bodyAsXmlString(),
                location = location,
                effectiveUrl = dddResponse.finalUrl.ifBlank { location },
            )
        }
        if (!fetchServiceDescriptions) {
            return parsed
        }
        return populateServicesRecursively(
            device = parsed,
            getResponse = getResponse,
        )
    }

    private suspend fun populateServicesRecursively(
        device: Device,
        getResponse: suspend (String) -> HttpResponse,
    ): Device {
        val populatedServices = device.services.map { service ->
            if (service.scpdUrl.isBlank()) {
                service
            } else {
                val scpdDescription = try {
                    val response = getResponse(service.scpdUrl)
                    if (response.statusCode in 200..299) {
                        withContext(Dispatchers.Default) {
                            DescriptionParser.parseServiceDescription(response.bodyAsXmlString())
                        }
                    } else {
                        null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (scpdDescription != null) {
                    service.copy(description = scpdDescription)
                } else {
                    service
                }
            }
        }
        val populatedEmbedded = device.embeddedDevices.map { embedded ->
            populateServicesRecursively(
                device = embedded,
                getResponse = getResponse,
            )
        }
        return device.copy(
            services = populatedServices,
            embeddedDevices = populatedEmbedded,
        )
    }

    private fun registerDevice(
        sessionJob: CompletableJob,
        fetch: InFlightFetch,
        device: Device,
    ) {
        synchronized(stateLock) {
            if (activeSessionJob !== sessionJob || inFlightByAdvertisement[fetch.advertisement] !== fetch) {
                return
            }
            inFlightByAdvertisement.remove(fetch.advertisement)
            val fetchSequence = fetch.sequence
            val noticeUdn = fetch.udn
            val interfaceInfo = fetch.advertisement.interfaceInfo
            val route = Route(device.udn, interfaceInfo)
            val minValidForDevice = minValidSequenceByRoute[route]
            if (minValidForDevice != null && fetchSequence < minValidForDevice) {
                return
            }
            if (noticeUdn != null && noticeUdn != device.udn) {
                val minValidForNotice = minValidSequenceByRoute[Route(noticeUdn, interfaceInfo)]
                if (minValidForNotice != null && fetchSequence < minValidForNotice) {
                    return
                }
            }
            val routes = trackedDevices.getOrPut(device.udn) { mutableMapOf() }
            val previous = routes[interfaceInfo]
            if (previous != null && fetchSequence < previous.registeredSequence) {
                return
            }
            val published = routes.selectRoute()
            routes[interfaceInfo] = TrackedDevice(
                device = device,
                advertisement = fetch.advertisement,
                bootId = fetch.bootId,
                configId = fetch.configId,
                expiresAt = fetch.expiresAt,
                registeredSequence = fetchSequence,
            )
            // 新記述の登録後に期限切れ削除されても、それより古い進行中取得が再登録しないよう下限を記録する
            recordMinValidSequenceLocked(
                route = route,
                minValidSequence = fetchSequence,
            )
            if (published != null && published.registeredSequence > fetchSequence) {
                return
            }
            val event = if (published == null) {
                DiscoveryEvent.Found(device)
            } else {
                DiscoveryEvent.Updated(device)
            }
            publishDeviceChangesLocked(listOf(event))
        }
    }

    private fun handleByebye(
        interfaceInfo: NetworkInterfaceInfo,
        sessionJob: CompletableJob,
        message: SsdpMessage,
    ) {
        val udn = message.udn ?: return
        synchronized(stateLock) {
            if (activeSessionJob !== sessionJob) {
                return
            }
            trackedDevices[udn]?.get(interfaceInfo)?.let {
                genaEventManager.invalidateSubscriptions(it.device, interfaceInfo)
            }
            val byebyeSeq = ++eventSequence
            // 進行中の旧取得が存在する場合に限り、その判定に必要な期間だけ下限シーケンスを保持する
            recordMinValidSequenceLocked(
                route = Route(udn, interfaceInfo),
                minValidSequence = byebyeSeq,
            )
            // 該当 UDN または USN 欠落（udn == null）の旧取得が同一 LOCATION の新規発見を塞がないよう解除する
            val inFlightIterator = inFlightByAdvertisement.entries.iterator()
            while (inFlightIterator.hasNext()) {
                val entry = inFlightIterator.next()
                val existing = entry.value
                if (existing.advertisement.interfaceInfo == interfaceInfo &&
                    (existing.udn == udn || existing.udn == null)
                ) {
                    inFlightIterator.remove()
                }
            }
            removeRoutesLocked(udn, interfaceInfo)?.let {
                publishDeviceChangesLocked(listOf(it))
            }
        }
        onAfterByebyeHandled?.invoke(udn)
    }

    private fun recordMinValidSequenceLocked(
        route: Route,
        minValidSequence: Long,
    ) {
        val hasOlderFetch = activeFetches.any {
            it.advertisement.interfaceInfo == route.interfaceInfo && it.sequence < minValidSequence
        }
        if (hasOlderFetch) {
            val current = minValidSequenceByRoute[route]
            if (current == null || minValidSequence > current) {
                minValidSequenceByRoute[route] = minValidSequence
            }
        }
    }

    private fun pruneMinValidSequenceLocked() {
        val minActiveSequence = activeFetches.minOfOrNull { it.sequence }
        if (minActiveSequence == null) {
            minValidSequenceByRoute.clear()
            return
        }
        val iterator = minValidSequenceByRoute.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value <= minActiveSequence) {
                iterator.remove()
            }
        }
    }

    internal fun receiveForTest(
        message: SsdpMessage,
        interfaceInfo: NetworkInterfaceInfo,
        scope: CoroutineScope,
    ) {
        val session = synchronized(stateLock) { checkNotNull(activeSessionJob) }
        handleSsdpMessage(session, message, interfaceInfo, scope)
    }

    internal fun pendingMinValidSequenceCountForTest(): Int =
        synchronized(stateLock) { minValidSequenceByRoute.size }

    internal fun activeSubscriptionCountForTest(): Int =
        genaEventManager.activeSubscriptionCountForTest()

    private fun evictExpiredDevices(
        sessionJob: CompletableJob,
    ) {
        synchronized(stateLock) {
            if (activeSessionJob !== sessionJob) {
                return
            }
            val events = trackedDevices.keys.toList().mapNotNull { removeRoutesLocked(it) }
            publishDeviceChangesLocked(events)
        }
    }

    private fun removeRoutesLocked(
        udn: String,
        withdrawnInterface: NetworkInterfaceInfo? = null,
    ): DiscoveryEvent? {
        val routes = trackedDevices[udn] ?: return null
        val published = routes.selectRoute() ?: return null
        // 定期チェック前に撤回を受けても、期限切れの経路に切り替えない。
        val removed = routes.entries.removeAll { (network, tracked) ->
            network == withdrawnInterface || tracked.expiresAt.hasPassedNow()
        }
        if (!removed) return null
        val remaining = routes.selectRoute()
        if (remaining === published) return null
        if (remaining == null) {
            trackedDevices.remove(udn)
            return DiscoveryEvent.Lost(published.device)
        }
        return DiscoveryEvent.Updated(remaining.device)
    }

    // HTTP の完了順にかかわらず、最後に取得を開始した有効な経路を公開する。
    private fun Map<NetworkInterfaceInfo, TrackedDevice>.selectRoute(): TrackedDevice? =
        values.maxByOrNull { it.registeredSequence }

    private fun publishDeviceChangesLocked(
        events: List<DiscoveryEvent>,
    ) {
        if (events.isEmpty()) return
        _devices.value = trackedDevices.values.map { it.selectRoute()!!.device }.toImmutableList()
        for (event in events) {
            _events.tryEmit(event)
        }
    }

    private companion object {
        val DEFAULT_MAX_AGE: Duration = 1800.seconds
        val EXPIRATION_CHECK_INTERVAL: Duration = 1.seconds
    }
}
