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

import net.mm2d.mmupnp.UrlValidationPolicy
import net.mm2d.mmupnp.internal.http.HttpHeaders
import net.mm2d.mmupnp.internal.toImmutableList
import java.net.NetworkInterface
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * [ControlPoint] の動作設定。
 *
 * 各種タイムアウトは正の有限値（`isFinite()` かつ `> Duration.ZERO`）、
 * 上限値は正の整数（[maxRedirects] は 0 以上）、ポート番号は `0..65535` である必要がある。
 *
 * @property interfaces 探索に使用するネットワークインターフェース
 * （空の場合は稼働中の IPv4 インターフェースを自動選択）
 * @property allowLoopback ループバックインターフェースを探索および接続先検証で許可するか
 * @property httpConnectTimeout HTTP 接続タイムアウト（正の有限値）
 * @property httpReadTimeout HTTP 1 回の読取タイムアウト（正の有限値）
 * @property httpTotalTimeout HTTP リクエスト全体の読取期限（正の有限値、既定 30 秒）
 * @property maxRedirects HTTP リダイレクトの最大追従回数（`0` 以上、`0` でリダイレクト無効）
 * @property maxHeaderBytes HTTP レスポンスヘッダの最大バイト数（正の整数）
 * @property maxBodyBytes HTTP レスポンスボディの最大バイト数（正の整数）
 * @property urlValidationPolicy `LOCATION`・`SCPDURL`・`controlURL`・`eventSubURL`・リダイレクト先の URL 検証ポリシー
 * @property eventCallbackPort GENA `NOTIFY` 受信サーバーの待受ポート（`0..65535`、`0` の場合は空きポートを自動選択）
 * @property maxConcurrentEventConnections GENA `NOTIFY` 受信サーバーのインターフェースあたり最大同時接続数（正の整数）
 * @property userAgent HTTP / SSDP の `USER-AGENT` ヘッダ値（CR/LF および不正制御文字を含まないこと）
 * @property coroutineContext 内部処理のベースとなる [CoroutineContext]。
 * 外部の `Job` を含む場合、内部スコープはその子 `SupervisorJob` として起動される。
 * @throws IllegalArgumentException いずれかの設定値が許容範囲外、または [userAgent] に不正な制御文字が含まれる場合
 */
public class ControlPointConfig(
    interfaces: List<NetworkInterface> = emptyList(),
    public val allowLoopback: Boolean = false,
    public val httpConnectTimeout: Duration = 5.seconds,
    public val httpReadTimeout: Duration = 10.seconds,
    public val httpTotalTimeout: Duration = 30.seconds,
    public val maxRedirects: Int = 3,
    public val maxHeaderBytes: Int = 16 * 1024,
    public val maxBodyBytes: Int = 1024 * 1024,
    public val urlValidationPolicy: UrlValidationPolicy = UrlValidationPolicy.LOCAL_NETWORK_ONLY,
    public val eventCallbackPort: Int = 0,
    public val maxConcurrentEventConnections: Int = 32,
    public val userAgent: String = DEFAULT_USER_AGENT,
    public val coroutineContext: CoroutineContext = EmptyCoroutineContext,
) {
    public val interfaces: List<NetworkInterface> = interfaces.toImmutableList()

    init {
        require(httpConnectTimeout.isFinite() && httpConnectTimeout > Duration.ZERO) {
            "httpConnectTimeout must be finite and positive: $httpConnectTimeout"
        }
        require(httpReadTimeout.isFinite() && httpReadTimeout > Duration.ZERO) {
            "httpReadTimeout must be finite and positive: $httpReadTimeout"
        }
        require(httpTotalTimeout.isFinite() && httpTotalTimeout > Duration.ZERO) {
            "httpTotalTimeout must be finite and positive: $httpTotalTimeout"
        }
        require(maxRedirects >= 0) {
            "maxRedirects must be non-negative: $maxRedirects"
        }
        require(maxHeaderBytes > 0) {
            "maxHeaderBytes must be positive: $maxHeaderBytes"
        }
        require(maxBodyBytes > 0) {
            "maxBodyBytes must be positive: $maxBodyBytes"
        }
        require(eventCallbackPort in 0..65535) {
            "eventCallbackPort must be in 0..65535: $eventCallbackPort"
        }
        require(maxConcurrentEventConnections > 0) {
            "maxConcurrentEventConnections must be positive: $maxConcurrentEventConnections"
        }
        require(HttpHeaders.isValidHeaderValue(userAgent)) {
            "userAgent must not contain CR/LF or invalid control characters"
        }
    }

    /**
     * 一部の設定を差し替えた新しい [ControlPointConfig] を返す。
     */
    public fun copy(
        interfaces: List<NetworkInterface> = this.interfaces,
        allowLoopback: Boolean = this.allowLoopback,
        httpConnectTimeout: Duration = this.httpConnectTimeout,
        httpReadTimeout: Duration = this.httpReadTimeout,
        httpTotalTimeout: Duration = this.httpTotalTimeout,
        maxRedirects: Int = this.maxRedirects,
        maxHeaderBytes: Int = this.maxHeaderBytes,
        maxBodyBytes: Int = this.maxBodyBytes,
        urlValidationPolicy: UrlValidationPolicy = this.urlValidationPolicy,
        eventCallbackPort: Int = this.eventCallbackPort,
        maxConcurrentEventConnections: Int = this.maxConcurrentEventConnections,
        userAgent: String = this.userAgent,
        coroutineContext: CoroutineContext = this.coroutineContext,
    ): ControlPointConfig =
        ControlPointConfig(
            interfaces = interfaces,
            allowLoopback = allowLoopback,
            httpConnectTimeout = httpConnectTimeout,
            httpReadTimeout = httpReadTimeout,
            httpTotalTimeout = httpTotalTimeout,
            maxRedirects = maxRedirects,
            maxHeaderBytes = maxHeaderBytes,
            maxBodyBytes = maxBodyBytes,
            urlValidationPolicy = urlValidationPolicy,
            eventCallbackPort = eventCallbackPort,
            maxConcurrentEventConnections = maxConcurrentEventConnections,
            userAgent = userAgent,
            coroutineContext = coroutineContext,
        )

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is ControlPointConfig) return false
        return interfaces == other.interfaces &&
            allowLoopback == other.allowLoopback &&
            httpConnectTimeout == other.httpConnectTimeout &&
            httpReadTimeout == other.httpReadTimeout &&
            httpTotalTimeout == other.httpTotalTimeout &&
            maxRedirects == other.maxRedirects &&
            maxHeaderBytes == other.maxHeaderBytes &&
            maxBodyBytes == other.maxBodyBytes &&
            urlValidationPolicy == other.urlValidationPolicy &&
            eventCallbackPort == other.eventCallbackPort &&
            maxConcurrentEventConnections == other.maxConcurrentEventConnections &&
            userAgent == other.userAgent &&
            coroutineContext == other.coroutineContext
    }

    override fun hashCode(): Int {
        var result = interfaces.hashCode()
        result = 31 * result + allowLoopback.hashCode()
        result = 31 * result + httpConnectTimeout.hashCode()
        result = 31 * result + httpReadTimeout.hashCode()
        result = 31 * result + httpTotalTimeout.hashCode()
        result = 31 * result + maxRedirects
        result = 31 * result + maxHeaderBytes
        result = 31 * result + maxBodyBytes
        result = 31 * result + urlValidationPolicy.hashCode()
        result = 31 * result + eventCallbackPort
        result = 31 * result + maxConcurrentEventConnections
        result = 31 * result + userAgent.hashCode()
        result = 31 * result + coroutineContext.hashCode()
        return result
    }

    override fun toString(): String =
        "ControlPointConfig(interfaces=${interfaces.size}, allowLoopback=$allowLoopback, " +
            "urlValidationPolicy=$urlValidationPolicy)"

    public companion object {
        /** 既定の `USER-AGENT` ヘッダ値（UDA 1.1 形式）。 */
        public val DEFAULT_USER_AGENT: String =
            "${System.getProperty("os.name", "OS")}/${System.getProperty("os.version", "1.0")} UPnP/1.1 mmupnp-kt/0.0.1"
    }
}
