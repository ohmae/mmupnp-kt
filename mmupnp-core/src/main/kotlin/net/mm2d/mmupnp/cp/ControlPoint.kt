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

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.Device
import net.mm2d.mmupnp.Service
import net.mm2d.mmupnp.internal.net.HostResolver
import net.mm2d.mmupnp.internal.ssdp.SsdpMessage
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * UPnP ネットワーク上のデバイスを探索し、DDD / SCPD を取得・管理する ControlPoint。
 *
 * 発見されたデバイスは通信状態を持たない不変モデル [Device] として [devices] および
 * [events] から公開される。テストや UI プレビュー用途で独自の Empty / Fake 実装を
 * 定義できるようインターフェースとして公開している。
 *
 * ### ライフサイクル契約
 * - [start] は対象 IPv4 インターフェースのうち少なくとも 1 つで SSDP 受信ソケットの起動に
 *   成功した時点で稼働状態を公開して復帰する。利用可能な IPv4 インターフェースが存在しない場合、
 *   またはすべてのインターフェースでバインドに失敗した場合は [IOException] を送出する。
 *   起動途中で失敗またはキャンセル（外部の親 `Job` のキャンセルを含む）された場合は、
 *   開いたソケットと内部 `Job` を解放し、[isRunning] は `false`、[devices] は空のまま復帰する。
 * - [stop] は受信ソケットを閉じて内部コルーチンを終了し、[devices] をクリアしてから復帰する（再 [start] 可能）。
 *   [stop] 復帰後、終了した起動セッションから [devices] や [events] が更新されることはない。
 * - [close] はインスタンスを永続的に終了する終端操作である。呼び出し後は再び [start] できない
 *   （呼び出すと [IllegalStateException]）。同期的にリソースを解放するため、優雅な停止が必要な場合は
 *   先に [stop] を呼び出すこと。
 * - [ControlPointConfig.coroutineContext] に外部の `Job` が含まれる場合、内部処理はその子
 *   `SupervisorJob` として実行される。[stop] / [close] は外部 `Job` をキャンセルせず、
 *   外部 `Job` がキャンセルされた場合は内部ソケットが自動的に解放されて停止状態へ遷移する。
 */
public interface ControlPoint : AutoCloseable {
    /**
     * ControlPoint が稼働中かどうかを表す状態。
     */
    public val isRunning: StateFlow<Boolean>

    /**
     * 現在認識しているルートデバイスの最新一覧（変更不可リスト）。
     *
     * [sendSearch] による `M-SEARCH` 応答だけでなく、機器からの受動的な `NOTIFY` 広告で
     * 発見されたデバイスも含まれる。現在状態の正本は常にこのプロパティとする。
     */
    public val devices: StateFlow<List<Device>>

    /**
     * デバイスの発見・更新・消失の差分通知ストリーム。
     *
     * 購読開始前のイベントは再生されず、コレクターの処理が追いつかず内部バッファを超過した場合は
     * 通知が取りこぼされ得る。現在認識している正確なデバイス一覧は [devices] から取得すること。
     */
    public val events: SharedFlow<DiscoveryEvent>

    /**
     * SSDP 受信および有効期限監視を開始する。
     *
     * 対象 IPv4 インターフェースのうち少なくとも 1 つでバインドと受信開始に成功すれば起動成功とし、
     * [isRunning] を `true` にして復帰する。すでに稼働中の場合は何もせず復帰する。
     * 起動途中で失敗またはキャンセルされた場合は途中まで開いたリソースをすべて解放する。
     *
     * @throws IOException 利用可能な IPv4 インターフェースがない、または全インターフェースで起動に失敗した場合
     * @throws IllegalStateException [close] 済みのインスタンスに対して呼び出した場合
     */
    public suspend fun start()

    /**
     * SSDP 受信・監視を停止し、内部コルーチンとソケットを解放して [devices] をクリアする。
     *
     * 復帰時点で [isRunning] は `false`、[devices] は空リストとなり、全ソケットと内部コルーチンが
     * 終了している。終了したセッションから [devices] や [events] が後から更新されることはない。
     * 停止中または [close] 済みの場合は何もせず復帰する。
     */
    public suspend fun stop()

    /**
     * 稼働中の各 IPv4 送信トランスポートから SSDP `M-SEARCH` パケットの送信を試み、送信試行の結果を返す。
     *
     * UDP によるベストエフォート送信であり、送信成功はローカルソケットに対する送信処理の完了のみを示す
     * （機器への到達や応答の有無は保証しない）。一部の送信試行で [IOException] が発生しても
     * 残りのトランスポートへの送信を継続し、試行結果の集計を [SearchDispatchResult] として返す。
     * すべての送信試行に失敗したかどうかは [SearchDispatchResult.hasSucceeded] で判別できる。
     *
     * また、[mx] の時間だけ応答を待機したりデバイス一覧を返したりしない。機器からの応答は非同期に処理され、
     * [devices] および [events] へ反映される。
     *
     * @param target 検索対象（既定は [SearchTarget.All]）
     * @param mx 機器側に応答の最大ランダム遅延時間として通知する `MX` 値（1〜5 秒へ正規化される）
     * @return 送信試行結果の集計
     * @throws IllegalStateException 未起動または停止中（[isRunning] が `false`）の状態で呼び出した場合
     */
    public suspend fun sendSearch(
        target: SearchTarget = SearchTarget.All,
        mx: Duration = 3.seconds,
    ): SearchDispatchResult

    /**
     * 現在認識しているデバイスから、指定した UDN に一致するデバイスを検索する。
     */
    public fun findDevice(
        udn: String,
    ): Device? {
        for (device in devices.value) {
            val found = device.findDeviceByUdn(udn)
            if (found != null) {
                return found
            }
        }
        return null
    }

    /**
     * 指定した `LOCATION` URL からデバイス記述（DDD）を直接取得し、[Device] モデルを返す。
     *
     * SSDP 探索を経由せずにキャッシュ済み `LOCATION` の生存確認や最新記述の再取得を行う用途で
     * 利用できる。取得したデバイスは [devices] や [events] には登録・通知されない。
     *
     * 接続先 URL およびリダイレクト先には [ControlPointConfig.urlValidationPolicy] に基づく
     * 検証が適用される。タイムアウトは [ControlPointConfig] の HTTP タイムアウト設定に従い、
     * 短時間で打ち切りたい場合は呼び出し側で `withTimeout` 等のコルーチンキャンセルを使用する。
     *
     * [fetchServiceDescriptions] が `true` の場合は、ルートデバイスおよび埋め込みデバイスが持つ
     * 各サービスの SCPD も取得して [Service.description] を構築する。個別サービスの SCPD 取得・
     * URL 検証拒否・パースに失敗した場合でもメソッド全体は失敗させず、該当サービスの
     * [Service.description] を `null` として返す。
     *
     * @param location デバイス記述（DDD）の URL
     * @param fetchServiceDescriptions 各サービスの SCPD も併せて取得するか（既定 `false`）
     * @return 取得・パースされた [Device] モデル
     * @throws IllegalArgumentException [location] が空の場合
     * @throws IllegalStateException [close] 済みのインスタンスに対して呼び出した場合
     * @throws IOException URL 検証拒否、通信エラー、タイムアウト、2xx 以外の HTTP 応答、
     * または DDD XML のパース失敗時
     */
    public suspend fun fetchDevice(
        location: String,
        fetchServiceDescriptions: Boolean = false,
    ): Device

    /**
     * 指定したサービスの SOAP アクションを呼び出し、実行結果を返す。
     *
     * [service] の `controlUrl` に対して [ControlPointConfig.urlValidationPolicy] に基づく
     * 接続先検証を行ったうえで HTTP `POST` リクエストを送信する。
     * [service] に取得済みの SCPD 定義が含まれる場合、入力引数は SCPD の定義順で送信される。
     *
     * UPnP プロトコル上の SOAP Fault（HTTP 500 + `<Fault>`）は [ActionResult.Fault] として返却し、
     * 通信エラー・タイムアウト・URL 検証拒否・想定外の HTTP ステータスや破損応答は [IOException] を送出する。
     *
     * @param service 呼び出し対象のサービス
     * @param actionName 実行するアクション名
     * @param arguments 入力引数名と値のマップ
     * @return アクションの実行結果（[ActionResult.Success] または [ActionResult.Fault]）
     * @throws IllegalArgumentException `service.controlUrl` または [actionName] が空の場合
     * @throws IllegalStateException [close] 済みのインスタンスに対して呼び出した場合
     * @throws IOException 通信エラー、URL 検証拒否、または解釈不能な応答を受信した場合
     */
    public suspend fun invokeAction(
        service: Service,
        actionName: String,
        arguments: Map<String, String> = emptyMap(),
    ): ActionResult

    /**
     * 指定したサービスの [Action] モデルを用いて SOAP アクションを呼び出す。
     *
     * 動作仕様および例外契約は文字列でアクション名を指定する [invokeAction] と同一である。
     */
    public suspend fun invokeAction(
        service: Service,
        action: Action,
        arguments: Map<String, String> = emptyMap(),
    ): ActionResult =
        invokeAction(
            service = service,
            actionName = action.name,
            arguments = arguments,
        )

    /**
     * 指定したサービスの GENA イベント購読を開始し、購読ハンドル [EventSubscription] を返す。
     *
     * 対象サービスの `eventSubUrl` に到達可能な稼働中 IPv4 インターフェース上で
     * イベント受信サーバーを待機させ、`SUBSCRIBE` 要求を送信する。
     * 初期イベント（`SEQ: 0`）を取りこぼさないよう、送信前に受信チャネルを確保したうえで購読を確立する。
     *
     * [autoRenew] が `true`（既定）の場合、デバイスから確定された有効期間の半分を目安に
     * 自動で購読更新を行う。自動更新に失敗した場合は購読を解除し、[EventSubscription.events] を
     * 例外で終了させる。[stop] または [close] が呼ばれた場合はすべての有効な購読が終了する。
     *
     * @param service 購読対象のサービス
     * @param requestedTimeout 要求する購読有効期間（既定 300 秒）
     * @param autoRenew 有効期限前に自動で購読更新を行うか（既定 `true`）
     * @return 確立された購読ハンドル
     * @throws IllegalArgumentException `service.eventSubUrl` が空の場合
     * @throws IllegalStateException 未起動・停止中（[isRunning] が `false`）または [close] 済みの場合
     * @throws IOException URL 検証拒否、通信エラー、またはデバイスが購読を拒否した場合
     */
    public suspend fun subscribe(
        service: Service,
        requestedTimeout: Duration = EventSubscription.DEFAULT_TIMEOUT,
        autoRenew: Boolean = true,
    ): EventSubscription

    /**
     * 指定したサービスの GENA イベント通知を [Flow] として購読・観測する。
     *
     * 収集開始時に [subscribe]（自動更新有効）を開始して受信した [EventMessage] を順次送出し、
     * 収集がキャンセルまたは終了すると `UNSUBSCRIBE` のベストエフォート送信を行って購読を解放する。
     *
     * @param service 購読対象のサービス
     * @param requestedTimeout 要求する購読有効期間（既定 300 秒）
     */
    public fun observeEvents(
        service: Service,
        requestedTimeout: Duration = EventSubscription.DEFAULT_TIMEOUT,
    ): Flow<EventMessage> =
        flow {
            val subscription = subscribe(
                service = service,
                requestedTimeout = requestedTimeout,
                autoRenew = true,
            )
            try {
                emitAll(subscription.events)
            } finally {
                withContext(NonCancellable) {
                    subscription.unsubscribe()
                }
            }
        }

    /**
     * インスタンスを永続的に終了し、保持しているソケットと内部コルーチンを解放する。
     *
     * この操作は終端操作であり、呼び出し後は再び [start] を呼び出すことはできない。
     */
    public override fun close()
}

/**
 * 標準実装の [ControlPoint] インスタンスを生成する。
 *
 * @param config 動作設定
 */
public fun ControlPoint(
    config: ControlPointConfig = ControlPointConfig(),
): ControlPoint =
    DefaultControlPoint(
        config = config,
        multicastPort = SsdpMessage.MULTICAST_PORT,
        hostResolver = HostResolver.SYSTEM,
    )
