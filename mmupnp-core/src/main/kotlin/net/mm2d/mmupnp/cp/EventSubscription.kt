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

import kotlinx.coroutines.flow.Flow
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * [ControlPoint.subscribe] により確立された GENA イベント購読ハンドル。
 *
 * [events] から初期イベント（`SEQ: 0`）を含む状態変数変更通知を受信できる。
 * 購読が不要になったら [unsubscribe] を呼び出して解除すること。
 * [ControlPoint.observeEvents] を利用すると、購読の開始・自動更新・キャンセル時の解除を
 * 単一の [Flow] ライフサイクルで扱える。
 */
public interface EventSubscription : AutoCloseable {
    /**
     * デバイスから割り当てられた購読識別子（`SID`）。
     */
    public val subscriptionId: String

    /**
     * デバイスから最後に確定された購読有効期間。
     */
    public val timeout: Duration

    /**
     * この購読に対して受信したイベント通知ストリーム。
     *
     * [unsubscribe]、[close]、[ControlPoint.stop]、購読の有効期限切れ、または手動 [renew] での
     * `412 Precondition Failed` 応答により購読が終了するとストリームも完了する。
     * 自動更新に失敗した場合は例外で終了する。
     */
    public val events: Flow<EventMessage>

    /**
     * `SUBSCRIBE`（`SID` 指定）を送信して購読有効期限を手動で更新する。
     *
     * デバイスから `412 Precondition Failed` を受信した場合、その `SID` はデバイス側で無効とみなされるため、
     * 有効期限内であっても直ちに購読を終了し、管理状態の解放および [events] の終了を行ったうえで
     * [IOException] を送出する。
     * 一方で、有効期限内に一時的な通信エラー（タイムアウト等）や `5xx` 応答が発生した場合は
     * 既存購読を維持して [IOException] を送出し、期限内であれば再試行できる。
     *
     * @param requestedTimeout 要求する購読有効期間
     * @return デバイスが確定した新しい購読有効期間
     * @throws IllegalStateException すでに購読解除済み・有効期限切れ、または [ControlPoint] 停止中の場合
     * @throws IOException 通信エラーまたはデバイスが更新を拒否（`412`・`5xx` 等）した場合
     */
    public suspend fun renew(
        requestedTimeout: Duration = DEFAULT_TIMEOUT,
    ): Duration

    /**
     * `UNSUBSCRIBE` のベストエフォート送信を試みたうえで購読を解除し、[events] を終了する。
     *
     * すでに解除済みの場合は何もせず復帰する。
     */
    public suspend fun unsubscribe()

    /**
     * ローカルの購読管理とイベントストリームを同期的に解放する。
     *
     * デバイスへ `UNSUBSCRIBE` を送信する優雅な解除を行いたい場合は [unsubscribe] を使用すること。
     */
    public override fun close()

    public companion object {
        /** 購読・更新時に要求する既定の購読有効期間。 */
        public val DEFAULT_TIMEOUT: Duration = 300.seconds
    }
}
