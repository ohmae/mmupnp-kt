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

import net.mm2d.mmupnp.internal.toImmutableList
import java.net.NetworkInterface
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * [DeviceHost] の動作設定。
 *
 * @property interfaces SSDP 送受信および HTTP 待受に使用するネットワークインターフェース
 * （空の場合は稼働中の IPv4 インターフェースを自動選択）。選択された各インターフェースの IPv4 アドレスにのみ
 * HTTP サーバーをバインドし、SSDP 広告と HTTP 公開範囲を一致させる。
 * @property allowLoopback ループバックインターフェースを利用対象に含めるか
 * @property port 各インターフェースの HTTP サーバー待受ポート（`0` の場合は空きポートを自動選択）
 * @property advertisementMaxAge SSDP `CACHE-CONTROL: max-age` の有効期限（既定 1800 秒）。
 * 自動再広告はこの値の半分を目安に実行される。
 * @property serverHeader HTTP / SSDP の `SERVER` ヘッダ値
 * @property httpReadTimeout HTTP サーバーの 1 回の読取タイムアウト
 * @property httpTotalTimeout HTTP サーバーのリクエスト読取全体期限
 * @property maxHeaderBytes HTTP リクエストヘッダの最大バイト数
 * @property maxBodyBytes HTTP リクエストボディの最大バイト数
 * @property maxConcurrentConnections インターフェースごとの HTTP サーバー最大同時接続数
 * @property defaultSubscriptionTimeout GENA `SUBSCRIBE` で `TIMEOUT` 未指定または `infinite` 時の既定購読期間
 * @property maxSubscriptionTimeout GENA `SUBSCRIBE` で許可する購読期間の最大値
 * @property maxSubscriptionsPerService サービスごとの最大同時 GENA 購読数
 * @property eventDeliveryTimeout GENA `NOTIFY` 配信 1 件の接続・読取全体期限
 * @property coroutineContext 内部処理のベースとなる [CoroutineContext]。
 * 外部の `Job` を含む場合、内部スコープはその子 `SupervisorJob` として起動される。
 */
public class DeviceHostConfig(
    interfaces: List<NetworkInterface> = emptyList(),
    public val allowLoopback: Boolean = false,
    public val port: Int = 0,
    public val advertisementMaxAge: Duration = 1800.seconds,
    public val serverHeader: String = DEFAULT_SERVER_HEADER,
    public val httpReadTimeout: Duration = 10.seconds,
    public val httpTotalTimeout: Duration = 30.seconds,
    public val maxHeaderBytes: Int = 16 * 1024,
    public val maxBodyBytes: Int = 1024 * 1024,
    public val maxConcurrentConnections: Int = 32,
    public val defaultSubscriptionTimeout: Duration = 1800.seconds,
    public val maxSubscriptionTimeout: Duration = 1800.seconds,
    public val maxSubscriptionsPerService: Int = 64,
    public val eventDeliveryTimeout: Duration = 10.seconds,
    public val coroutineContext: CoroutineContext = EmptyCoroutineContext,
) {
    public val interfaces: List<NetworkInterface> = interfaces.toImmutableList()

    /**
     * 一部の設定を差し替えた新しい [DeviceHostConfig] を返す。
     */
    public fun copy(
        interfaces: List<NetworkInterface> = this.interfaces,
        allowLoopback: Boolean = this.allowLoopback,
        port: Int = this.port,
        advertisementMaxAge: Duration = this.advertisementMaxAge,
        serverHeader: String = this.serverHeader,
        httpReadTimeout: Duration = this.httpReadTimeout,
        httpTotalTimeout: Duration = this.httpTotalTimeout,
        maxHeaderBytes: Int = this.maxHeaderBytes,
        maxBodyBytes: Int = this.maxBodyBytes,
        maxConcurrentConnections: Int = this.maxConcurrentConnections,
        defaultSubscriptionTimeout: Duration = this.defaultSubscriptionTimeout,
        maxSubscriptionTimeout: Duration = this.maxSubscriptionTimeout,
        maxSubscriptionsPerService: Int = this.maxSubscriptionsPerService,
        eventDeliveryTimeout: Duration = this.eventDeliveryTimeout,
        coroutineContext: CoroutineContext = this.coroutineContext,
    ): DeviceHostConfig =
        DeviceHostConfig(
            interfaces = interfaces,
            allowLoopback = allowLoopback,
            port = port,
            advertisementMaxAge = advertisementMaxAge,
            serverHeader = serverHeader,
            httpReadTimeout = httpReadTimeout,
            httpTotalTimeout = httpTotalTimeout,
            maxHeaderBytes = maxHeaderBytes,
            maxBodyBytes = maxBodyBytes,
            maxConcurrentConnections = maxConcurrentConnections,
            defaultSubscriptionTimeout = defaultSubscriptionTimeout,
            maxSubscriptionTimeout = maxSubscriptionTimeout,
            maxSubscriptionsPerService = maxSubscriptionsPerService,
            eventDeliveryTimeout = eventDeliveryTimeout,
            coroutineContext = coroutineContext,
        )

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is DeviceHostConfig) return false
        return interfaces == other.interfaces &&
            allowLoopback == other.allowLoopback &&
            port == other.port &&
            advertisementMaxAge == other.advertisementMaxAge &&
            serverHeader == other.serverHeader &&
            httpReadTimeout == other.httpReadTimeout &&
            httpTotalTimeout == other.httpTotalTimeout &&
            maxHeaderBytes == other.maxHeaderBytes &&
            maxBodyBytes == other.maxBodyBytes &&
            maxConcurrentConnections == other.maxConcurrentConnections &&
            defaultSubscriptionTimeout == other.defaultSubscriptionTimeout &&
            maxSubscriptionTimeout == other.maxSubscriptionTimeout &&
            maxSubscriptionsPerService == other.maxSubscriptionsPerService &&
            eventDeliveryTimeout == other.eventDeliveryTimeout &&
            coroutineContext == other.coroutineContext
    }

    override fun hashCode(): Int {
        var result = interfaces.hashCode()
        result = 31 * result + allowLoopback.hashCode()
        result = 31 * result + port
        result = 31 * result + advertisementMaxAge.hashCode()
        result = 31 * result + serverHeader.hashCode()
        result = 31 * result + httpReadTimeout.hashCode()
        result = 31 * result + httpTotalTimeout.hashCode()
        result = 31 * result + maxHeaderBytes
        result = 31 * result + maxBodyBytes
        result = 31 * result + maxConcurrentConnections
        result = 31 * result + defaultSubscriptionTimeout.hashCode()
        result = 31 * result + maxSubscriptionTimeout.hashCode()
        result = 31 * result + maxSubscriptionsPerService
        result = 31 * result + eventDeliveryTimeout.hashCode()
        result = 31 * result + coroutineContext.hashCode()
        return result
    }

    override fun toString(): String =
        "DeviceHostConfig(interfaces=${interfaces.size}, allowLoopback=$allowLoopback, " +
            "port=$port, advertisementMaxAge=$advertisementMaxAge)"

    public companion object {
        /** 既定の `SERVER` ヘッダ値（UDA 1.1 形式）。 */
        public val DEFAULT_SERVER_HEADER: String =
            "${System.getProperty("os.name", "OS")}/${System.getProperty("os.version", "1.0")} UPnP/1.1 mmupnp-kt/0.0.1"
    }
}

/**
 * [DeviceHost] が実際に公開しているインターフェースごとのエンドポイント情報。
 *
 * SSDP の広告先および HTTP サーバーの実待受アドレスの双方と一致する。
 *
 * @property interfaceName ネットワークインターフェース名
 * @property address HTTP バインドおよび SSDP 広告を行っている IPv4 アドレス
 * @property port 当該アドレスで待ち受けている HTTP サーバーのポート番号
 * @property descriptionUrl 公開しているデバイス記述（DDD）の URL
 */
public data class HostedEndpoint(
    public val interfaceName: String,
    public val address: String,
    public val port: Int,
    public val descriptionUrl: String,
)
