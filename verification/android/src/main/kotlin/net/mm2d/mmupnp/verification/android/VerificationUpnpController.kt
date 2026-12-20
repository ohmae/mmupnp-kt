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

package net.mm2d.mmupnp.verification.android

import android.net.wifi.WifiManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.mm2d.mmupnp.cp.ControlPoint
import net.mm2d.mmupnp.cp.SearchTarget
import net.mm2d.mmupnp.host.DeviceHost

/**
 * [WifiManager.MulticastLock] の保持状態を抽象化するハンドル。
 */
internal interface MulticastLockHandle {
    /**
     * 現在ロックを保持していれば `true`。
     */
    val isHeld: Boolean

    /**
     * マルチキャストロックを取得する。
     */
    fun acquire()

    /**
     * マルチキャストロックを解放する。
     */
    fun release()
}

/**
 * [WifiManager.MulticastLock] を包む実装。
 */
internal class WifiMulticastLockHandle(
    private val lock: WifiManager.MulticastLock,
) : MulticastLockHandle {
    override val isHeld: Boolean
        get() = lock.isHeld

    override fun acquire() {
        lock.acquire()
    }

    override fun release() {
        lock.release()
    }
}

/**
 * Android 検証アプリにおける [ControlPoint] / [DeviceHost] の起動・停止と
 * `MulticastLock` の所有権を一元管理するコントローラー。
 *
 * どちらかが起動中または稼働中の間はロックを保持し、両方が不要になった時点または
 * [close] 時に解放する。ロック取得自体に失敗した場合は必要フラグを直前値へ巻き戻し、
 * 例外をエラー表示コールバックへ届ける。
 */
internal class VerificationUpnpController(
    private val controlPoint: ControlPoint,
    private val deviceHost: DeviceHost,
    private val createMulticastLock: () -> MulticastLockHandle?,
    private val onStatusChanged: (String) -> Unit,
) {
    private val cpMutex: Mutex = Mutex()
    private val hostMutex: Mutex = Mutex()
    private val lockGuard: Any = Any()
    private var cpNeedsMulticastLock: Boolean = false
    private var hostNeedsMulticastLock: Boolean = false
    private var closed: Boolean = false
    private var multicastLock: MulticastLockHandle? = null

    /**
     * ControlPoint を起動し、M-SEARCH を送信する。
     */
    suspend fun startControlPoint() {
        cpMutex.withLock {
            try {
                if (!updateControlPointLockNeed(true)) {
                    return
                }
                controlPoint.start()
                controlPoint.sendSearch(SearchTarget.All)
                onStatusChanged("ControlPoint started")
            } catch (e: CancellationException) {
                ignoreThrowable { updateControlPointLockNeed(controlPoint.isRunning.value) }
                throw e
            } catch (e: Exception) {
                ignoreThrowable { updateControlPointLockNeed(controlPoint.isRunning.value) }
                onStatusChanged("ControlPoint error: ${e::class.simpleName}: ${e.message}")
            }
        }
    }

    /**
     * ControlPoint を停止する。
     */
    suspend fun stopControlPoint() {
        cpMutex.withLock {
            try {
                controlPoint.stop()
                onStatusChanged("ControlPoint stopped")
            } finally {
                ignoreThrowable { updateControlPointLockNeed(controlPoint.isRunning.value) }
            }
        }
    }

    /**
     * DeviceHost を起動する。
     */
    suspend fun startDeviceHost() {
        hostMutex.withLock {
            try {
                if (!updateDeviceHostLockNeed(true)) {
                    return
                }
                deviceHost.start()
                onStatusChanged("DeviceHost started: ${deviceHost.endpoints.value.size} endpoints")
            } catch (e: CancellationException) {
                ignoreThrowable { updateDeviceHostLockNeed(deviceHost.isRunning.value) }
                throw e
            } catch (e: Exception) {
                ignoreThrowable { updateDeviceHostLockNeed(deviceHost.isRunning.value) }
                onStatusChanged("DeviceHost error: ${e::class.simpleName}: ${e.message}")
            }
        }
    }

    /**
     * DeviceHost を停止する。
     */
    suspend fun stopDeviceHost() {
        hostMutex.withLock {
            try {
                deviceHost.stop()
                onStatusChanged("DeviceHost stopped")
            } finally {
                ignoreThrowable { updateDeviceHostLockNeed(deviceHost.isRunning.value) }
            }
        }
    }

    /**
     * すべてのリソースとマルチキャストロックを解放し、以降の起動要求を受け付けなくする。
     */
    fun close() {
        synchronized(lockGuard) {
            closed = true
            cpNeedsMulticastLock = false
            hostNeedsMulticastLock = false
            releaseMulticastLockLocked()
        }
        controlPoint.close()
        deviceHost.close()
    }

    internal fun isControlPointLockNeededForTest(): Boolean =
        synchronized(lockGuard) { cpNeedsMulticastLock }

    internal fun isDeviceHostLockNeededForTest(): Boolean =
        synchronized(lockGuard) { hostNeedsMulticastLock }

    private fun updateControlPointLockNeed(
        needed: Boolean,
    ): Boolean =
        synchronized(lockGuard) {
            if (closed) {
                cpNeedsMulticastLock = false
                releaseMulticastLockLocked()
                return@synchronized false
            }
            val previous = cpNeedsMulticastLock
            cpNeedsMulticastLock = needed
            try {
                syncMulticastLockLocked()
            } catch (e: Throwable) {
                cpNeedsMulticastLock = previous
                if (!cpNeedsMulticastLock && !hostNeedsMulticastLock) {
                    releaseMulticastLockLocked()
                }
                throw e
            }
            true
        }

    private fun updateDeviceHostLockNeed(
        needed: Boolean,
    ): Boolean =
        synchronized(lockGuard) {
            if (closed) {
                hostNeedsMulticastLock = false
                releaseMulticastLockLocked()
                return@synchronized false
            }
            val previous = hostNeedsMulticastLock
            hostNeedsMulticastLock = needed
            try {
                syncMulticastLockLocked()
            } catch (e: Throwable) {
                hostNeedsMulticastLock = previous
                if (!cpNeedsMulticastLock && !hostNeedsMulticastLock) {
                    releaseMulticastLockLocked()
                }
                throw e
            }
            true
        }

    private fun syncMulticastLockLocked() {
        if (closed || (!cpNeedsMulticastLock && !hostNeedsMulticastLock)) {
            releaseMulticastLockLocked()
            return
        }
        val existing = multicastLock
        if (existing != null && existing.isHeld) {
            return
        }
        val lock = existing ?: createMulticastLock() ?: return
        try {
            if (!lock.isHeld) {
                lock.acquire()
            }
            multicastLock = lock
        } catch (e: Throwable) {
            if (existing == null) {
                if (lock.isHeld) {
                    ignoreThrowable { lock.release() }
                }
                multicastLock = null
            }
            throw e
        }
    }

    private fun releaseMulticastLockLocked() {
        multicastLock?.let { lock ->
            if (lock.isHeld) {
                ignoreThrowable { lock.release() }
            }
        }
        multicastLock = null
    }

    private inline fun ignoreThrowable(
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (_: Throwable) {
            // ロック解放や後始末時の二次例外は無視する
        }
    }
}
