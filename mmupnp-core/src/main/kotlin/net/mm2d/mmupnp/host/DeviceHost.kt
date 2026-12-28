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

import kotlinx.coroutines.flow.StateFlow
import net.mm2d.mmupnp.internal.net.HostResolver
import net.mm2d.mmupnp.internal.ssdp.SsdpMessage
import java.io.IOException

/**
 * UPnP デバイスとしてネットワーク上に自身を広告し、DDD / SCPD を配信するホスト。
 *
 * テストや UI プレビュー用途で独自の Empty / Fake 実装を定義できるよう
 * インターフェースとして公開している。
 *
 * ### ライフサイクル契約
 * - [start] は対象 IPv4 インターフェースのうち少なくとも 1 つで HTTP サーバーと SSDP 受信の
 *   起動に成功し、初回 `ssdp:alive` の送信を試みたうえで稼働状態を公開して復帰する。
 *   利用可能な IPv4 インターフェースが存在しない場合、またはすべてのインターフェースでバインドに
 *   失敗した場合は [IOException] を送出する。起動途中で失敗またはキャンセル（外部の親 `Job` の
 *   キャンセルを含む）された場合は、開いたソケット・HTTP サーバー・内部 `Job` をすべて解放し、
 *   [isRunning] は `false`、[endpoints] は空のまま復帰する。
 * - [stop] は `ssdp:byebye` の送信を試みたうえで SSDP ソケット・HTTP サーバー・内部コルーチンを終了し、
 *   [endpoints] をクリアしてから復帰する（再 [start] 可能）。
 * - [close] はインスタンスを永続的に終了する終端操作である。呼び出し後は再び [start] できない
 *   （呼び出すと [IllegalStateException]）。同期的にリソースを解放するため、`ssdp:byebye` の送信を
 *   伴う優雅な停止を行いたい場合は先に [stop] を呼び出すこと。
 * - [DeviceHostConfig.coroutineContext] に外部の `Job` が含まれる場合、内部処理はその子
 *   `SupervisorJob` として実行される。[stop] / [close] は外部 `Job` をキャンセルせず、
 *   外部 `Job` がキャンセルされた場合は内部ソケットと HTTP サーバーが自動的に解放されて停止状態へ遷移する。
 */
public interface DeviceHost : AutoCloseable {
    /**
     * ホストが稼働中かどうかを表す状態。
     */
    public val isRunning: StateFlow<Boolean>

    /**
     * 公開中のインターフェースごとのエンドポイント一覧（変更不可リスト）。
     *
     * 各エンドポイントのアドレスは、SSDP 広告先および HTTP サーバーの実バインド先と一致する。
     */
    public val endpoints: StateFlow<List<HostedEndpoint>>

    /**
     * 現在有効な GENA イベント購読の総数。停止中は `0` となる。
     */
    public val subscriptionCount: StateFlow<Int>

    /**
     * 指定したサービスの SOAP アクション要求を処理するハンドラを設定する。
     *
     * [handler] に `null` を渡すと登録を解除する。[start] 前・稼働中のいずれでも呼び出せる。
     *
     * @param serviceId 対象サービスの `serviceId`
     * @param handler 設定するハンドラ（解除時は `null`）
     * @throws IllegalArgumentException デバイス定義に存在しない [serviceId] を指定した場合
     */
    public fun setActionHandler(
        serviceId: String,
        handler: ActionHandler?,
    )

    /**
     * 指定したサービスの状態変数の現在値を更新し、稼働中であればイベント対象の変数を
     * 全購読者へ GENA `NOTIFY` として非同期に配信する。
     *
     * [start] 前に呼び出した場合は初期状態値として保持され、新規購読時の初期イベント（`SEQ: 0`）に
     * 反映される。稼働中の配信は購読者ごとに順序保証されたキューで非同期実行されるため、
     * アクションハンドラ内から呼び出しても応答をブロックしない。
     *
     * @param serviceId 対象サービスの `serviceId`
     * @param values 更新する状態変数名と値のマップ
     * @throws IllegalArgumentException デバイス定義に存在しない [serviceId] を指定した場合
     */
    public fun updateStateVariables(
        serviceId: String,
        values: Map<String, String>,
    )

    /**
     * 指定したサービスの現在の状態変数マップのスナップショット（変更不可）を返す。
     *
     * @param serviceId 対象サービスの `serviceId`
     * @throws IllegalArgumentException デバイス定義に存在しない [serviceId] を指定した場合
     */
    public fun stateVariables(
        serviceId: String,
    ): Map<String, String>

    /**
     * 対象 IPv4 インターフェースで HTTP サーバーおよび SSDP 広告・検索応答を開始する。
     *
     * 少なくとも 1 つの IPv4 インターフェースで HTTP・SSDP 双方の起動に成功し、
     * 初回 `ssdp:alive` のベストエフォート送信を試みた後に [endpoints] と [isRunning] (`true`) を
     * 公開して復帰する。すでに稼働中の場合は何もせず復帰する。
     * 起動途中で失敗またはキャンセルされた場合は途中まで開いたリソースをすべて解放し、
     * 停止状態を維持する。
     *
     * @throws IOException 利用可能な IPv4 インターフェースがない、または全インターフェースでバインドに失敗した場合
     * @throws IllegalStateException [close] 済みのインスタンスに対して呼び出した場合
     */
    public suspend fun start()

    /**
     * `ssdp:byebye` のベストエフォート送信を試みたうえで、SSDP 応答・HTTP サーバー・内部コルーチンを停止する。
     *
     * 復帰時点で [isRunning] は `false`、[endpoints] は空リストとなり、全ソケットとサーバーが閉じられている。
     * `ssdp:byebye` は UDP によるベストエフォート送信であり、到達および全インターフェースでの送信成功は
     * 保証しない。停止中または [close] 済みの場合は何もせず復帰する。
     */
    public suspend fun stop()

    /**
     * 稼働中の各インターフェースから `ssdp:alive` パケットの送信を試みて復帰する。
     *
     * UDP によるベストエフォート送信であり、正常復帰は送信試行の完了のみを示す
     * （各インターフェースでの送信成功や受信側への到達は保証しない）。
     *
     * @throws IllegalStateException 未起動または停止中（[isRunning] が `false`）の状態で呼び出した場合
     */
    public suspend fun advertise()

    /**
     * インスタンスを永続的に終了し、保持しているソケット・HTTP サーバー・内部コルーチンを解放する。
     *
     * この操作は終端操作であり、呼び出し後は再び [start] を呼び出すことはできない。
     */
    public override fun close()

    public companion object {
        /** デバイス記述（DDD）の既定配信パス。 */
        public const val DESCRIPTION_PATH: String = "/description.xml"
    }
}

/**
 * 標準実装の [DeviceHost] インスタンスを生成する。
 *
 * 現行の [DeviceHost] 公開 API（[DeviceHost.setActionHandler]・[DeviceHost.updateStateVariables]・
 * [DeviceHost.stateVariables]）は `serviceId` をキーとして対象サービスを特定するため、
 * 本ライブラリでは埋め込みデバイスを含むデバイスツリー全体で `serviceId` が一意であることを要求する。
 * また、DDD 出力・解析結果との一致を保つため、`serviceId` に前後の空白や XML 1.0 禁止文字を含めることはできない。
 *
 * 各サービスの配信パス（`scpdPath`・`controlPath`・`eventSubPath`）はクエリ・フラグメント・
 * 先頭の複数スラッシュ（`//`）・パストラバーサルを含まない安全なオリジン形式パスである必要があり、
 * 同種パス間の重複および `scpdPath` と [DeviceHost.DESCRIPTION_PATH] の衝突は許可されない
 * （異なる HTTP メソッドでルーティングされる異種パス間の共有は許可される）。
 *
 * @param device 公開するデバイスの不変定義
 * @param config 動作設定
 * @throws IllegalArgumentException `serviceId` が空・前後空白あり・XML 禁止文字あり・ツリー内重複の場合、
 * または配信パスが不正もしくは同種パス間で衝突している場合
 */
public fun DeviceHost(
    device: DeviceDefinition,
    config: DeviceHostConfig = DeviceHostConfig(),
): DeviceHost =
    DefaultDeviceHost(
        device = device,
        config = config,
        multicastPort = SsdpMessage.MULTICAST_PORT,
        hostResolver = HostResolver.SYSTEM,
    )
