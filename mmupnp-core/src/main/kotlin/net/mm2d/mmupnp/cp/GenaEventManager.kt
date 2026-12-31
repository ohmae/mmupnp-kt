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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.mm2d.mmupnp.Device
import net.mm2d.mmupnp.Service
import net.mm2d.mmupnp.internal.gena.GenaCodec
import net.mm2d.mmupnp.internal.http.HttpClient
import net.mm2d.mmupnp.internal.http.HttpHeaders
import net.mm2d.mmupnp.internal.http.HttpRequest
import net.mm2d.mmupnp.internal.http.HttpResponse
import net.mm2d.mmupnp.internal.http.HttpServer
import net.mm2d.mmupnp.internal.net.NetworkInterfaceInfo
import net.mm2d.mmupnp.internal.net.TargetUrlValidator
import net.mm2d.mmupnp.internal.xml.XmlParseException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * [DefaultControlPoint] の GENA イベント購読・自動更新・コールバック受信を管理する内部コンポーネント。
 */
internal class GenaEventManager(
    private val config: ControlPointConfig,
    private val httpClient: HttpClient,
    private val urlValidator: TargetUrlValidator,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val expirationCheckInterval: Duration = DEFAULT_EXPIRATION_CHECK_INTERVAL,
    private val onAfterCallbackServerStarted: (suspend (Int) -> Unit)? = null,
    private val onBeforeAutoRenewLock: (suspend () -> Unit)? = null,
    private val onAutoRenewSkippedStaleGeneration: (() -> Unit)? = null,
    private val onNotifyWaitingForRenew: (() -> Unit)? = null,
    private val onAfterExpirationSweep: (() -> Unit)? = null,
) {
    private data class BoundCallbackServer(
        val server: HttpServer,
        val port: Int,
        val interfaceInfo: NetworkInterfaceInfo,
    )

    private sealed interface QueuePollResult {
        data class Item(
            val message: EventMessage,
        ) : QueuePollResult

        data class Closed(
            val cause: Throwable?,
        ) : QueuePollResult

        data object Wait : QueuePollResult
    }

    private data class AutoRenewSnapshot(
        val renewedAt: TimeMark,
        val timeout: Duration,
        val requestedTimeout: Duration,
        val generation: Long,
    )

    private class PendingEntry(
        val token: String,
        val eventSubUrl: String,
        val sourceInterface: NetworkInterfaceInfo,
        val sessionJob: CompletableJob,
        initialTimeMark: TimeMark,
        initialRequestedTimeout: Duration,
        val sidDeferred: CompletableDeferred<String?> = CompletableDeferred(),
    ) {
        @Volatile
        var sid: String? = null

        @Volatile
        var currentTimeout: Duration = initialRequestedTimeout

        var lastRenewedAt: TimeMark = initialTimeMark
        var expiresAt: TimeMark = initialTimeMark + initialRequestedTimeout
        var lastRequestedTimeout: Duration = initialRequestedTimeout
        var renewGeneration: Long = 0L
        var renewInProgress: Boolean = false
        var renewCompletion: CompletableDeferred<Unit>? = null
        var lastSeq: Long? = null
        var renewJob: Job? = null
        val renewMutex: Mutex = Mutex()
        val scheduleSignal: Channel<Unit> = Channel(Channel.CONFLATED)
        val ended: AtomicBoolean = AtomicBoolean(false)

        // 初期イベント（SEQ: 0）を差分イベントキューと分離して保護し、溢れによる欠落も検知する
        var initialEvent: EventMessage? = null
        var initialDelivered: Boolean = false
        val pendingEvents: ArrayDeque<EventMessage> = ArrayDeque()
        var droppedByOverflow: Boolean = false
        var queueClosed: Boolean = false
        var queueCloseCause: Throwable? = null
        val eventSignal: Channel<Unit> = Channel(Channel.CONFLATED)
    }

    private val lock: Any = Any()
    private val callbackServerMutex: Mutex = Mutex()

    private var activeSessionJob: CompletableJob? = null
    private var activeScope: CoroutineScope? = null
    private var activeInterfaces: List<NetworkInterfaceInfo> = emptyList()
    private val callbackServers: MutableMap<String, BoundCallbackServer> = mutableMapOf()
    private val entriesByToken: MutableMap<String, PendingEntry> = mutableMapOf()
    private val entriesBySid: MutableMap<String, PendingEntry> = mutableMapOf()

    /**
     * 新しい ControlPoint 起動セッションを関連付け、購読の有効期限監視を開始する。
     */
    fun attachSession(
        sessionJob: CompletableJob,
        scope: CoroutineScope,
        interfaces: List<NetworkInterfaceInfo>,
    ) {
        synchronized(lock) {
            activeSessionJob = sessionJob
            activeScope = scope
            activeInterfaces = interfaces.toList()
        }
        scope.launch {
            while (isActive) {
                delay(expirationCheckInterval)
                evictExpiredSubscriptions(sessionJob = sessionJob)
            }
        }
    }

    /**
     * 現在稼働中のインターフェース一覧のスナップショットを返す。
     */
    fun activeInterfacesSnapshot(): List<NetworkInterfaceInfo> =
        synchronized(lock) { activeInterfaces }

    /**
     * 現在管理中の有効な購読数を返す（テスト検証用）。
     */
    internal fun activeSubscriptionCountForTest(): Int =
        synchronized(lock) { entriesBySid.size }

    /**
     * 指定したサービスの GENA イベント購読を確立して [EventSubscription] を返す。
     */
    suspend fun subscribe(
        service: Service,
        requestedTimeout: Duration,
        autoRenew: Boolean,
    ): EventSubscription {
        val eventSubUrl = service.eventSubUrl.trim()
        if (eventSubUrl.isEmpty()) {
            throw IllegalArgumentException("Service eventSubUrl is blank")
        }
        val effectiveTimeout = requestedTimeout.coerceAtLeast(1.seconds)

        val [sessionJob, cpScope, interfaces] = synchronized(lock) {
            val job = activeSessionJob
            val scope = activeScope
            if (job == null || scope == null || !job.isActive) {
                throw IllegalStateException("ControlPoint is not running")
            }
            Triple(job, scope, activeInterfaces)
        }

        val [validatedEndpoint, matchedInterface] = withContext(Dispatchers.IO) {
            urlValidator.validateForInterfaces(
                url = eventSubUrl,
                candidates = interfaces,
            )
        }
        val sourceInterface = matchedInterface
            ?: throw IOException("No active IPv4 interface available for event subscription")

        val callbackServer = ensureCallbackServer(
            sessionJob = sessionJob,
            cpScope = cpScope,
            interfaceInfo = sourceInterface,
        )

        val token = UUID.randomUUID().toString()
        val callbackPath = "$EVENT_CALLBACK_PREFIX$token"
        val callbackUrl = "http://${sourceInterface.address.hostAddress}:${callbackServer.port}$callbackPath"
        val entry = PendingEntry(
            token = token,
            eventSubUrl = eventSubUrl,
            sourceInterface = sourceInterface,
            sessionJob = sessionJob,
            initialTimeMark = timeSource.markNow(),
            initialRequestedTimeout = effectiveTimeout,
        )

        synchronized(lock) {
            if (activeSessionJob !== sessionJob || !sessionJob.isActive) {
                throw IllegalStateException("ControlPoint is not running")
            }
            entriesByToken[token] = entry
        }

        var committed = false
        var grantedSid: String? = null
        try {
            val response = httpClient.requestValidated(
                method = "SUBSCRIBE",
                endpoint = validatedEndpoint,
                headers = HttpHeaders.of(
                    "CALLBACK" to GenaCodec.formatCallbackHeader(callbackUrl),
                    "NT" to GenaCodec.NT_UPNP_EVENT,
                    "TIMEOUT" to GenaCodec.formatTimeoutHeader(effectiveTimeout),
                ),
                includeUserAgent = true,
            )
            if (response.statusCode !in 200..299) {
                throw IOException(
                    "GENA SUBSCRIBE failed: HTTP ${response.statusCode} ${response.reasonPhrase}",
                )
            }
            val sid = response.headers["SID"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IOException("GENA SUBSCRIBE response is missing SID header")
            grantedSid = sid
            val actualTimeout = GenaCodec.parseTimeoutHeader(response.headers["TIMEOUT"])
                ?: effectiveTimeout
            val grantedAt = timeSource.markNow()

            synchronized(lock) {
                if (entry.ended.get() || activeSessionJob !== sessionJob || !sessionJob.isActive) {
                    throw IllegalStateException("Subscription invalidated during SUBSCRIBE")
                }
                entry.sid = sid
                entry.currentTimeout = actualTimeout
                entry.lastRenewedAt = grantedAt
                entry.expiresAt = grantedAt + actualTimeout
                entry.lastRequestedTimeout = effectiveTimeout
                entriesBySid[sid] = entry
                committed = true
            }
            entry.sidDeferred.complete(sid)

            val subscription = ManagedSubscription(
                entry = entry,
                subscriptionId = sid,
            )
            if (autoRenew) {
                entry.renewJob = cpScope.launch {
                    runAutoRenewLoop(entry = entry)
                }
            }
            return subscription
        } catch (e: Throwable) {
            if (!committed) {
                entry.sidDeferred.complete(null)
                synchronized(lock) {
                    entriesByToken.remove(token)
                    grantedSid?.let { entriesBySid.remove(it) }
                    closeEntryQueueLocked(entry = entry, cause = null)
                }
                entry.scheduleSignal.close()
                // SUBSCRIBE は成功していたが直後に停止・キャンセルされた場合はベストエフォートで解除する
                if (grantedSid != null) {
                    withContext(NonCancellable) {
                        sendUnsubscribeBestEffort(
                            eventSubUrl = eventSubUrl,
                            sid = grantedSid,
                            sourceInterface = sourceInterface,
                        )
                    }
                }
            }
            throw e
        }
    }

    /**
     * 新規購読の受付を直ちに停止し、既存の有効購読すべてに対してベストエフォートで
     * `UNSUBSCRIBE` を送信したうえでローカル状態を閉じる。
     */
    suspend fun shutdownAndUnsubscribeAllBestEffort() {
        val snapshot = synchronized(lock) {
            activeSessionJob = null
            activeScope = null
            val all = (entriesByToken.values + entriesBySid.values).distinct()
            entriesBySid.clear()
            entriesByToken.clear()
            for (entry in all) {
                entry.renewCompletion?.complete(Unit)
                closeEntryQueueLocked(entry = entry, cause = null)
            }
            all
        }
        for (entry in snapshot) {
            if (!entry.ended.compareAndSet(false, true)) {
                continue
            }
            entry.sidDeferred.complete(null)
            entry.scheduleSignal.close()
            entry.renewJob?.cancel()
            val sid = entry.sid ?: continue
            sendUnsubscribeBestEffort(
                eventSubUrl = entry.eventSubUrl,
                sid = sid,
                sourceInterface = entry.sourceInterface,
            )
        }
    }

    /**
     * セッションに紐づくコールバックサーバーと全購読チャネルを同期的に解放する。
     */
    fun releaseSession(
        expectedJob: CompletableJob?,
    ) {
        val serversToStop: List<BoundCallbackServer>
        val entriesToClose: List<PendingEntry>
        synchronized(lock) {
            if (expectedJob != null && activeSessionJob !== expectedJob) {
                return
            }
            activeSessionJob = null
            activeScope = null
            activeInterfaces = emptyList()
            serversToStop = callbackServers.values.toList()
            callbackServers.clear()
            entriesToClose = (entriesByToken.values + entriesBySid.values).distinct()
            entriesByToken.clear()
            entriesBySid.clear()
            for (entry in entriesToClose) {
                entry.renewCompletion?.complete(Unit)
                closeEntryQueueLocked(entry = entry, cause = null)
            }
        }
        for (entry in entriesToClose) {
            entry.ended.set(true)
            entry.sidDeferred.complete(null)
            entry.scheduleSignal.close()
            entry.renewJob?.cancel()
        }
        for (bound in serversToStop) {
            bound.server.stop()
        }
    }

    private fun evictExpiredSubscriptions(
        sessionJob: CompletableJob,
    ) {
        val expired = synchronized(lock) {
            if (activeSessionJob !== sessionJob) {
                return
            }
            // 期限前に開始した更新が進行中の購読は、結果確定前に旧期限で破棄しない
            val list = entriesBySid.values.filter { !it.renewInProgress && it.expiresAt.hasPassedNow() }
            for (entry in list) {
                removeAndCloseEntryLocked(entry = entry, cause = null)
            }
            list
        }
        for (entry in expired) {
            finishTerminatedEntry(entry)
        }
        onAfterExpirationSweep?.invoke()
    }

    private suspend fun ensureCallbackServer(
        sessionJob: CompletableJob,
        cpScope: CoroutineScope,
        interfaceInfo: NetworkInterfaceInfo,
    ): BoundCallbackServer =
        callbackServerMutex.withLock {
            val key = interfaceInfo.address.hostAddress
            synchronized(lock) {
                if (activeSessionJob !== sessionJob || !sessionJob.isActive) {
                    throw IllegalStateException("ControlPoint is not running")
                }
                callbackServers[key]?.let { return it }
            }
            val server = HttpServer(
                port = config.eventCallbackPort,
                bindAddress = interfaceInfo.address,
                serverHeader = config.userAgent,
                readTimeout = config.httpReadTimeout,
                totalTimeout = config.httpTotalTimeout,
                maxHeaderBytes = config.maxHeaderBytes,
                maxBodyBytes = config.maxBodyBytes,
                maxConcurrentConnections = config.maxConcurrentEventConnections,
                allowedMethods = NOTIFY_ALLOWED_METHODS,
                handler = { request ->
                    handleNotifyRequest(
                        sessionJob = sessionJob,
                        request = request,
                    )
                },
            )
            var registered = false
            try {
                val boundPort = withContext(Dispatchers.IO) {
                    val port = server.start(cpScope)
                    onAfterCallbackServerStarted?.invoke(port)
                    port
                }
                val bound = BoundCallbackServer(
                    server = server,
                    port = boundPort,
                    interfaceInfo = interfaceInfo,
                )
                synchronized(lock) {
                    if (activeSessionJob !== sessionJob || !sessionJob.isActive) {
                        throw IllegalStateException("ControlPoint stopped during callback server startup")
                    }
                    callbackServers[key] = bound
                    registered = true
                }
                bound
            } finally {
                // 起動直後のキャンセルや例外で登録まで完了できなかったサーバーを確実に停止する
                if (!registered) {
                    server.stop()
                }
            }
        }

    private suspend fun handleNotifyRequest(
        sessionJob: CompletableJob,
        request: HttpRequest,
    ): HttpResponse {
        val nt = request.headers["NT"]?.trim()
        val nts = request.headers["NTS"]?.trim()
        // UDA 1.1 Table 4-7: NT または NTS 欠落は 400 Bad Request
        if (nt == null || nts == null) {
            return HttpServer.simpleErrorResponse(400, "Bad Request")
        }
        val sid = request.headers["SID"]?.trim()
        // 実機の中には NT / NTS の大文字小文字が揺れる機器があるため大文字小文字無視で照合する
        if (!nt.equals(GenaCodec.NT_UPNP_EVENT, ignoreCase = true) ||
            !nts.equals(GenaCodec.NTS_PROPCHANGE, ignoreCase = true) ||
            sid.isNullOrEmpty()
        ) {
            return HttpServer.simpleErrorResponse(412, "Precondition Failed")
        }
        val seq = GenaCodec.parseSeqHeader(request.headers["SEQ"])
            ?: return HttpServer.simpleErrorResponse(400, "Bad Request")
        val properties = try {
            GenaCodec.parsePropertySetXml(request.bodyAsXmlString())
        } catch (_: XmlParseException) {
            return HttpServer.simpleErrorResponse(400, "Bad Request")
        }

        val entry = resolveSubscriptionEntry(
            sessionJob = sessionJob,
            sid = sid,
            requestTarget = request.target,
        ) ?: return HttpServer.simpleErrorResponse(412, "Precondition Failed")

        while (true) {
            var expiredEntry: PendingEntry? = null
            var waitRenew: CompletableDeferred<Unit>? = null
            val accepted = synchronized(lock) {
                if (activeSessionJob !== sessionJob || entry.ended.get() || entry.sid != sid) {
                    false
                } else if (entry.expiresAt.hasPassedNow()) {
                    if (entry.renewInProgress) {
                        // 更新進行中に旧期限を超えた場合は破棄せず、更新結果の確定を待って再判定する
                        waitRenew = entry.renewCompletion
                    } else {
                        // UDA 1.1 Table 4-7: 有効期限切れの SID に対する NOTIFY は 412 で拒否し購読を解放する
                        removeAndCloseEntryLocked(entry = entry, cause = null)
                        expiredEntry = entry
                    }
                    false
                } else {
                    val hasGap = when (val prev = entry.lastSeq) {
                        null -> seq != 0L
                        else -> seq != GenaCodec.nextEventKey(prev)
                    }
                    entry.lastSeq = seq
                    enqueueEventLocked(
                        entry = entry,
                        message = EventMessage(
                            subscriptionId = sid,
                            sequenceNumber = seq,
                            properties = properties,
                            hasGap = hasGap,
                        ),
                    )
                    true
                }
            }
            expiredEntry?.let { finishTerminatedEntry(it) }
            if (accepted) {
                break
            }
            val pendingRenew = waitRenew
                ?: return HttpServer.simpleErrorResponse(412, "Precondition Failed")
            onNotifyWaitingForRenew?.invoke()
            val finished = withTimeoutOrNull(config.httpTotalTimeout) {
                pendingRenew.await()
                true
            } ?: false
            if (!finished) {
                return HttpServer.simpleErrorResponse(412, "Precondition Failed")
            }
        }

        return HttpResponse(
            version = request.version,
            statusCode = 200,
            reasonPhrase = "OK",
            headers = HttpHeaders.EMPTY,
        )
    }

    /**
     * 発行したコールバックトークンと `SID` の双方が一致する有効な購読エントリのみを解決する。
     */
    private suspend fun resolveSubscriptionEntry(
        sessionJob: CompletableJob,
        sid: String,
        requestTarget: String,
    ): PendingEntry? {
        val path = requestTarget.substringBefore('?')
        if (!path.startsWith(EVENT_CALLBACK_PREFIX)) {
            return null
        }
        val token = path.removePrefix(EVENT_CALLBACK_PREFIX)
        if (token.isEmpty()) {
            return null
        }
        var expiredEntry: PendingEntry? = null
        val entry = synchronized(lock) {
            if (activeSessionJob !== sessionJob) {
                return null
            }
            val candidate = entriesByToken[token] ?: return null
            if (candidate.sid != null && !candidate.renewInProgress && candidate.expiresAt.hasPassedNow()) {
                removeAndCloseEntryLocked(entry = candidate, cause = null)
                expiredEntry = candidate
                return@synchronized null
            }
            candidate
        }
        expiredEntry?.let { finishTerminatedEntry(it) }
        if (entry == null) {
            return null
        }

        val establishedSid = entry.sid
        if (establishedSid != null) {
            return if (establishedSid == sid) entry else null
        }
        // SUBSCRIBE の 200 OK 受信直前に SEQ: 0 が先行到着した場合のみ SID 確定を待つ
        val resolvedSid = withTimeoutOrNull(PENDING_SID_WAIT_TIMEOUT) {
            entry.sidDeferred.await()
        }
        return if (resolvedSid == sid) entry else null
    }

    private fun enqueueEventLocked(
        entry: PendingEntry,
        message: EventMessage,
    ) {
        if (entry.queueClosed) {
            return
        }
        if (message.sequenceNumber == 0L && entry.initialEvent == null && !entry.initialDelivered) {
            entry.initialEvent = message
        } else {
            if (entry.pendingEvents.size >= EVENT_CHANNEL_CAPACITY) {
                entry.pendingEvents.removeFirst()
                entry.droppedByOverflow = true
            }
            entry.pendingEvents.addLast(message)
        }
        entry.eventSignal.trySend(Unit)
    }

    private fun closeEntryQueueLocked(
        entry: PendingEntry,
        cause: Throwable?,
    ) {
        entry.queueClosed = true
        if (entry.queueCloseCause == null) {
            entry.queueCloseCause = cause
        }
        entry.eventSignal.trySend(Unit)
        entry.eventSignal.close()
    }

    private fun removeAndCloseEntryLocked(
        entry: PendingEntry,
        cause: Throwable?,
    ) {
        entriesByToken.remove(entry.token)
        entry.sid?.let { sid ->
            if (entriesBySid[sid] === entry) {
                entriesBySid.remove(sid)
            }
        }
        closeEntryQueueLocked(entry = entry, cause = cause)
    }

    private fun finishTerminatedEntry(
        entry: PendingEntry,
    ) {
        entry.ended.set(true)
        entry.sidDeferred.complete(null)
        entry.renewCompletion?.complete(Unit)
        entry.scheduleSignal.close()
        entry.renewJob?.cancel()
    }

    private suspend fun runAutoRenewLoop(
        entry: PendingEntry,
    ) {
        while (entry.sessionJob.isActive && !entry.ended.get()) {
            val snapshot = synchronized(lock) {
                if (entry.ended.get() || activeSessionJob !== entry.sessionJob) {
                    return
                }
                AutoRenewSnapshot(
                    renewedAt = entry.lastRenewedAt,
                    timeout = entry.currentTimeout,
                    requestedTimeout = entry.lastRequestedTimeout,
                    generation = entry.renewGeneration,
                )
            }
            val renewDelay = calculateRenewDelay(snapshot.timeout)
            val remaining = renewDelay - snapshot.renewedAt.elapsedNow()
            if (remaining > Duration.ZERO) {
                val rescheduled = withTimeoutOrNull(remaining) {
                    entry.scheduleSignal.receiveCatching().isSuccess
                } ?: false
                if (rescheduled) {
                    continue
                }
            }
            if (entry.ended.get() || !entry.sessionJob.isActive) {
                return
            }
            onBeforeAutoRenewLock?.invoke()
            try {
                val renewed = renewEntry(
                    entry = entry,
                    requestedTimeout = snapshot.requestedTimeout,
                    expectedGeneration = snapshot.generation,
                    notifyScheduleChanged = false,
                )
                if (renewed == null) {
                    // 待機中に手動 renew 等の別更新が成功したため古い自動更新を取り消して再計算する
                    onAutoRenewSkippedStaleGeneration?.invoke()
                    continue
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                terminateEntry(
                    entry = entry,
                    cause = e,
                )
                return
            }
        }
    }

    private suspend fun renewEntry(
        entry: PendingEntry,
        requestedTimeout: Duration,
        expectedGeneration: Long?,
        notifyScheduleChanged: Boolean,
    ): Duration? =
        entry.renewMutex.withLock {
            val isAutoRenew = expectedGeneration != null
            val completion = CompletableDeferred<Unit>()
            var expiredEntry: PendingEntry? = null
            val sid = synchronized(lock) {
                checkSubscriptionActiveLocked(entry)
                if (expectedGeneration != null && entry.renewGeneration != expectedGeneration) {
                    return@withLock null
                }
                if (entry.expiresAt.hasPassedNow()) {
                    removeAndCloseEntryLocked(entry = entry, cause = null)
                    expiredEntry = entry
                    return@synchronized null
                }
                val currentSid = entry.sid
                    ?: throw IllegalStateException("EventSubscription SID is not initialized")
                // 期限前に開始した更新が確定するまで、旧期限による破棄を保留する
                entry.renewInProgress = true
                entry.renewCompletion = completion
                currentSid
            }
            if (expiredEntry != null) {
                finishTerminatedEntry(expiredEntry)
                throw IllegalStateException("EventSubscription has expired")
            }
            val validSid = sid ?: throw IllegalStateException("EventSubscription SID is not initialized")
            val effectiveTimeout = requestedTimeout.coerceAtLeast(1.seconds)
            var succeeded = false
            var invalidatedByPeer = false
            var failureCause: Throwable? = null
            try {
                val response = requestRenewal(entry, validSid, effectiveTimeout)
                if (response.statusCode !in 200..299) {
                    if (response.statusCode == 412) {
                        // UDA 1.1 Table 4-5: 412 は SID がデバイス側で無効であることを示すため即時終了対象とする
                        invalidatedByPeer = true
                    }
                    throw IOException(
                        "GENA SUBSCRIBE renew failed: HTTP ${response.statusCode} ${response.reasonPhrase}",
                    )
                }
                val actualTimeout = GenaCodec.parseTimeoutHeader(response.headers["TIMEOUT"])
                    ?: effectiveTimeout
                val renewedAt = timeSource.markNow()
                synchronized(lock) {
                    clearRenewalLocked(entry, completion)
                    // 終了後に届いた成功応答で購読を復活させない
                    checkSubscriptionActiveLocked(entry)
                    entry.currentTimeout = actualTimeout
                    entry.lastRenewedAt = renewedAt
                    entry.expiresAt = renewedAt + actualTimeout
                    entry.lastRequestedTimeout = effectiveTimeout
                    entry.renewGeneration++
                    succeeded = true
                }
                if (notifyScheduleChanged) {
                    entry.scheduleSignal.trySend(Unit)
                }
                actualTimeout
            } catch (e: Throwable) {
                failureCause = e
                throw e
            } finally {
                if (!succeeded) {
                    var shouldTerminate = false
                    val autoRenewFailure = if (isAutoRenew && failureCause !is CancellationException) {
                        failureCause
                    } else {
                        null
                    }
                    synchronized(lock) {
                        clearRenewalLocked(entry, completion)
                        if (!entry.ended.get() &&
                            (autoRenewFailure != null || invalidatedByPeer || entry.expiresAt.hasPassedNow())
                        ) {
                            removeAndCloseEntryLocked(
                                entry = entry,
                                cause = autoRenewFailure,
                            )
                            shouldTerminate = true
                        }
                    }
                    if (shouldTerminate) {
                        finishTerminatedEntry(entry)
                    }
                }
                // 更新結果（成功・失敗・終了）を状態へ反映したあとで待機中の NOTIFY を解放する
                completion.complete(Unit)
            }
        }

    private suspend fun requestRenewal(
        entry: PendingEntry,
        sid: String,
        effectiveTimeout: Duration,
    ): HttpResponse =
        httpClient.request(
            method = "SUBSCRIBE",
            url = entry.eventSubUrl,
            headers = HttpHeaders.of(
                "SID" to sid,
                "TIMEOUT" to GenaCodec.formatTimeoutHeader(effectiveTimeout),
            ),
            followRedirects = false,
            sourceInterface = entry.sourceInterface,
        )

    private fun checkSubscriptionActiveLocked(
        entry: PendingEntry,
    ) {
        check(!entry.ended.get() && activeSessionJob === entry.sessionJob && entry.sessionJob.isActive) {
            "EventSubscription is no longer active"
        }
    }

    private fun clearRenewalLocked(
        entry: PendingEntry,
        completion: CompletableDeferred<Unit>,
    ) {
        entry.renewInProgress = false
        if (entry.renewCompletion === completion) {
            entry.renewCompletion = null
        }
    }

    // 同じ機器の埋め込みデバイスも含め、広告を受けた経路の購読だけを終了する。
    fun invalidateSubscriptions(
        device: Device,
        interfaceInfo: NetworkInterfaceInfo,
    ) {
        val urls = mutableSetOf<String>()
        fun collectUrls(
            current: Device,
        ) {
            current.services.mapTo(urls) { it.eventSubUrl.trim() }
            current.embeddedDevices.forEach(::collectUrls)
        }
        collectUrls(device)
        val entries = synchronized(lock) {
            entriesByToken.values.filter { it.sourceInterface == interfaceInfo && it.eventSubUrl in urls }
        }
        entries.forEach { terminateEntry(it, cause = null) }
    }

    private fun terminateEntry(
        entry: PendingEntry,
        cause: Throwable?,
    ): Boolean {
        if (!entry.ended.compareAndSet(false, true)) {
            return false
        }
        entry.sidDeferred.complete(null)
        val completionToRelease = synchronized(lock) {
            removeAndCloseEntryLocked(entry = entry, cause = cause)
            val pending = entry.renewCompletion
            entry.renewCompletion = null
            pending
        }
        completionToRelease?.complete(Unit)
        entry.scheduleSignal.close()
        entry.renewJob?.cancel()
        return true
    }

    private suspend fun sendUnsubscribeBestEffort(
        eventSubUrl: String,
        sid: String,
        sourceInterface: NetworkInterfaceInfo,
    ) {
        try {
            httpClient.request(
                method = "UNSUBSCRIBE",
                url = eventSubUrl,
                headers = HttpHeaders.of("SID" to sid),
                followRedirects = false,
                sourceInterface = sourceInterface,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // UNSUBSCRIBE はベストエフォート送信とし、失敗しても購読解除自体は完了させる
        }
    }

    private inner class ManagedSubscription(
        private val entry: PendingEntry,
        override val subscriptionId: String,
    ) : EventSubscription {
        override val timeout: Duration
            get() = entry.currentTimeout

        override val events: Flow<EventMessage> = flow {
            while (true) {
                val polled = synchronized(lock) {
                    val initial = entry.initialEvent
                    if (initial != null) {
                        entry.initialEvent = null
                        entry.initialDelivered = true
                        QueuePollResult.Item(initial)
                    } else if (entry.pendingEvents.isNotEmpty()) {
                        val item = entry.pendingEvents.removeFirst()
                        val delivered = if (entry.droppedByOverflow) {
                            entry.droppedByOverflow = false
                            item.copy(hasGap = true)
                        } else {
                            item
                        }
                        QueuePollResult.Item(delivered)
                    } else if (entry.queueClosed) {
                        QueuePollResult.Closed(entry.queueCloseCause)
                    } else {
                        QueuePollResult.Wait
                    }
                }
                when (polled) {
                    is QueuePollResult.Item -> emit(polled.message)

                    is QueuePollResult.Closed -> {
                        polled.cause?.let { throw it }
                        return@flow
                    }

                    QueuePollResult.Wait -> {
                        entry.eventSignal.receiveCatching().getOrNull() ?: continue
                    }
                }
            }
        }

        override suspend fun renew(
            requestedTimeout: Duration,
        ): Duration =
            renewEntry(
                entry = entry,
                requestedTimeout = requestedTimeout,
                expectedGeneration = null,
                notifyScheduleChanged = true,
            ) ?: entry.currentTimeout

        override suspend fun unsubscribe() {
            if (!terminateEntry(entry = entry, cause = null)) {
                return
            }
            withContext(NonCancellable) {
                sendUnsubscribeBestEffort(
                    eventSubUrl = entry.eventSubUrl,
                    sid = subscriptionId,
                    sourceInterface = entry.sourceInterface,
                )
            }
        }

        override fun close() {
            terminateEntry(entry = entry, cause = null)
        }
    }

    internal companion object {
        private val NOTIFY_ALLOWED_METHODS: Set<String> = setOf("NOTIFY")
        private val PENDING_SID_WAIT_TIMEOUT: Duration = 5.seconds
        private val DEFAULT_EXPIRATION_CHECK_INTERVAL: Duration = 1.seconds
        private val MIN_RENEW_DELAY: Duration = 100.milliseconds
        private const val EVENT_CALLBACK_PREFIX: String = "/event/"
        internal const val EVENT_CHANNEL_CAPACITY: Int = 64

        /**
         * 確定した有効期間から、期限切れ前に更新を実行するための待機時間を算出する。
         *
         * 有効期間が 1 秒の場合でも 500 ミリ秒で更新が走るよう、必ず有効期間未満の値を返す。
         */
        internal fun calculateRenewDelay(
            timeout: Duration,
        ): Duration {
            val safeTimeout = timeout.coerceAtLeast(MIN_RENEW_DELAY * 2)
            return (safeTimeout / 2).coerceAtLeast(MIN_RENEW_DELAY)
        }
    }
}
