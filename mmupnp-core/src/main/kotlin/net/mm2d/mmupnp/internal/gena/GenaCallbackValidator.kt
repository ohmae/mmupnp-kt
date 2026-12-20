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

package net.mm2d.mmupnp.internal.gena

import net.mm2d.mmupnp.internal.net.HostResolver
import net.mm2d.mmupnp.internal.net.NetworkInterfaceInfo
import net.mm2d.mmupnp.internal.net.NetworkInterfaces
import net.mm2d.mmupnp.internal.net.TargetUrlValidationException
import net.mm2d.mmupnp.internal.net.ValidatedEndpoint
import java.net.Inet4Address
import java.net.URI

/**
 * DeviceHost 側で GENA `CALLBACK` ヘッダの配信先 URL を検証するバリデータ。
 *
 * UDA 2.0 改訂版 §4.1.1 の安全要件に従い、購読を受け付けたイベント購読 URL と
 * 同一ネットワークセグメントに属する配信先 URL のみを許可する。
 * セグメント外の配信先が 1 つでも含まれる購読要求は全体を拒否する。
 */
internal class GenaCallbackValidator(
    private val hostResolver: HostResolver = HostResolver.SYSTEM,
) {
    /**
     * `CALLBACK` ヘッダに含まれるすべての URL を検証し、直接接続可能な [ValidatedEndpoint] 一覧を返す。
     *
     * @throws TargetUrlValidationException 構文不正・非 HTTP・名前解決失敗・同一セグメント外の場合
     */
    fun validateAll(
        urls: List<String>,
        sourceInterface: NetworkInterfaceInfo,
    ): List<ValidatedEndpoint> {
        if (urls.isEmpty()) {
            throw TargetUrlValidationException("CALLBACK URL list is empty")
        }
        return urls.map { url ->
            validateSingle(
                url = url,
                sourceInterface = sourceInterface,
            )
        }
    }

    /**
     * 単一の配信先 URL を名前解決・同一ネットワークセグメント検証して [ValidatedEndpoint] を返す。
     */
    fun validateSingle(
        url: String,
        sourceInterface: NetworkInterfaceInfo,
    ): ValidatedEndpoint {
        val uri = try {
            URI(url.trim())
        } catch (e: Exception) {
            throw TargetUrlValidationException("Invalid CALLBACK URL syntax: $url", e)
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http") {
            throw TargetUrlValidationException("CALLBACK URL must use http scheme: $url")
        }
        if (uri.rawUserInfo != null) {
            throw TargetUrlValidationException("CALLBACK URL must not contain userinfo")
        }
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: throw TargetUrlValidationException("CALLBACK URL host is missing: $url")
        val port = if (uri.port == -1) 80 else uri.port
        if (port !in 1..65535) {
            throw TargetUrlValidationException("Invalid CALLBACK port: $port")
        }

        val resolved = try {
            hostResolver.resolveAll(host)
        } catch (e: Exception) {
            throw TargetUrlValidationException("Failed to resolve CALLBACK host: $host", e)
        }
        val ipv4Addresses = resolved.filterIsInstance<Inet4Address>()
        if (ipv4Addresses.isEmpty()) {
            throw TargetUrlValidationException("No IPv4 address resolved for CALLBACK host: $host")
        }

        // 名前解決結果に同一ネットワークセグメント外のアドレスが 1 つでも含まれる場合は拒否する
        val allAllowed = ipv4Addresses.all { addr ->
            isAllowedSegmentAddress(
                address = addr,
                sourceInterface = sourceInterface,
            )
        }
        if (!allAllowed) {
            throw TargetUrlValidationException(
                "CALLBACK address is outside the event subscription network segment: $host ($ipv4Addresses)",
            )
        }

        val hostHeader = if (port == 80) host else "$host:$port"
        val rawPath = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val requestTarget = if (uri.rawQuery != null) {
            "$rawPath?${uri.rawQuery}"
        } else {
            rawPath
        }
        return ValidatedEndpoint(
            uri = uri,
            hostHeader = hostHeader,
            address = ipv4Addresses.first(),
            port = port,
            requestTarget = requestTarget,
        )
    }

    private fun isAllowedSegmentAddress(
        address: Inet4Address,
        sourceInterface: NetworkInterfaceInfo,
    ): Boolean {
        if (NetworkInterfaces.isDisallowedHostAddress(address)) {
            return false
        }
        if (sourceInterface.isLoopback) {
            return address.isLoopbackAddress && sourceInterface.isSameSubnet(address)
        }
        if (address.isLoopbackAddress) {
            return false
        }
        if (!sourceInterface.isSameSubnet(address)) {
            return false
        }
        // プライベートネットワークでは RFC 1918 範囲内であることも明示確認する（UDA 2.0 改訂版 §4.1.1）
        if (NetworkInterfaces.isPrivateIpv4(sourceInterface.address)) {
            return NetworkInterfaces.isPrivateIpv4(address)
        }
        return true
    }
}
