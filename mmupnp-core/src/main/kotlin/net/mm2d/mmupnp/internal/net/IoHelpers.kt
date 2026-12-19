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

package net.mm2d.mmupnp.internal.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * 例外を無視して [AutoCloseable] を安全にクローズする。
 */
internal fun closeQuietly(
    closeable: AutoCloseable?,
) {
    if (closeable == null) {
        return
    }
    try {
        closeable.close()
    } catch (_: Exception) {
        // クローズ時の例外は無視する
    }
}

/**
 * [IOException] のみを無視して処理を実行する（Coroutine のキャンセル例外は伝播させる）。
 */
internal inline fun ignoreIoException(
    block: () -> Unit,
) {
    try {
        block()
    } catch (_: IOException) {
        // ネットワーク I/O エラーは無視する
    }
}

/**
 * Coroutine のキャンセル要求と同時に [resource] をクローズし、ブロッキング I/O を即時解放する。
 */
internal suspend fun <T> withCancellableResource(
    resource: AutoCloseable,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: () -> T,
): T =
    withContext(dispatcher) {
        val currentJob = currentCoroutineContext().job
        val cancelWatcher = launch(Dispatchers.Unconfined) {
            try {
                awaitCancellation()
            } finally {
                closeQuietly(resource)
            }
        }
        try {
            block()
        } catch (e: IOException) {
            if (!currentJob.isActive) {
                throw CancellationException("I/O cancelled", e)
            }
            throw e
        } finally {
            cancelWatcher.cancel()
            closeQuietly(resource)
        }
    }
