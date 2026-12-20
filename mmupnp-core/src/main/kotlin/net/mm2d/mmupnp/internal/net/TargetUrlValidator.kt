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

import net.mm2d.mmupnp.UrlValidationPolicy
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

/**
 * 検証済みの HTTP 接続先情報。
 *
 * DNS リバインディングを防ぐため、HTTP クライアントは [address] へ直接接続し、
 * `Host` ヘッダに [hostHeader] を送信する。
 */
internal data class ValidatedEndpoint(
    val uri: URI,
    val hostHeader: String,
    val address: Inet4Address,
    val port: Int,
    val requestTarget: String,
)

/**
 * ホスト名の名前解決を抽象化するインターフェース（テスト差し替え用）。
 */
internal fun interface HostResolver {
    fun resolveAll(
        host: String,
    ): List<InetAddress>

    companion object {
        val SYSTEM: HostResolver = HostResolver { host ->
            InetAddress.getAllByName(host).toList()
        }
    }
}

/**
 * 接続先 URL が検証ルールに違反した場合に送出される例外。
 */
internal class TargetUrlValidationException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * ControlPoint 側が接続する URL（LOCATION / SCPDURL / リダイレクト先等）を検証するバリデータ。
 */
internal class TargetUrlValidator(
    private val policy: UrlValidationPolicy,
    private val allowLoopback: Boolean,
    private val hostResolver: HostResolver = HostResolver.SYSTEM,
) {
    /**
     * 指定された URL を解析・名前解決・検証し、直接接続可能な [ValidatedEndpoint] を返す。
     */
    fun validate(
        url: String,
        sourceInterface: NetworkInterfaceInfo? = null,
    ): ValidatedEndpoint {
        val uri = parseUri(url)
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http") {
            throw TargetUrlValidationException("Unsupported URL scheme: ${uri.scheme}")
        }
        if (uri.rawUserInfo != null) {
            throw TargetUrlValidationException("URL must not contain userinfo")
        }
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: throw TargetUrlValidationException("URL host is missing: $url")
        val port = if (uri.port == -1) 80 else uri.port
        if (port !in 1..65535) {
            throw TargetUrlValidationException("Invalid port: $port")
        }

        val resolved = try {
            hostResolver.resolveAll(host)
        } catch (e: Exception) {
            throw TargetUrlValidationException("Failed to resolve host: $host", e)
        }
        val ipv4Addresses = resolved.filterIsInstance<Inet4Address>()
        if (ipv4Addresses.isEmpty()) {
            throw TargetUrlValidationException("No IPv4 address resolved for host: $host")
        }

        val accepted = ipv4Addresses.firstOrNull { addr ->
            isAllowedAddress(
                address = addr,
                sourceInterface = sourceInterface,
            )
        } ?: throw TargetUrlValidationException(
            "Target address is not allowed by policy $policy: $host ($ipv4Addresses)",
        )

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
            address = accepted,
            port = port,
            requestTarget = requestTarget,
        )
    }

    /**
     * 稼働中のインターフェース候補集合を使って URL を 1 回の名前解決で検証し、
     * 直接接続可能な [ValidatedEndpoint] と最適な送信元インターフェースの組を返す。
     */
    fun validateForInterfaces(
        url: String,
        candidates: List<NetworkInterfaceInfo>,
    ): Pair<ValidatedEndpoint, NetworkInterfaceInfo?> {
        if (candidates.isEmpty()) {
            return validate(url = url, sourceInterface = null) to null
        }
        val uri = parseUri(url)
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http") {
            throw TargetUrlValidationException("Unsupported URL scheme: ${uri.scheme}")
        }
        if (uri.rawUserInfo != null) {
            throw TargetUrlValidationException("URL must not contain userinfo")
        }
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: throw TargetUrlValidationException("URL host is missing: $url")
        val port = if (uri.port == -1) 80 else uri.port
        if (port !in 1..65535) {
            throw TargetUrlValidationException("Invalid port: $port")
        }

        val resolved = try {
            hostResolver.resolveAll(host)
        } catch (e: Exception) {
            throw TargetUrlValidationException("Failed to resolve host: $host", e)
        }
        val ipv4Addresses = resolved.filterIsInstance<Inet4Address>()
        if (ipv4Addresses.isEmpty()) {
            throw TargetUrlValidationException("No IPv4 address resolved for host: $host")
        }

        var acceptedAddress: Inet4Address? = null
        var matchedInterface: NetworkInterfaceInfo? = null
        for (addr in ipv4Addresses) {
            val sameSubnet = candidates.firstOrNull { it.isSameSubnet(addr) }
            val fallback = when {
                sameSubnet != null -> sameSubnet
                addr.isLoopbackAddress -> candidates.firstOrNull { it.isLoopback }
                else -> candidates.firstOrNull { !it.isLoopback } ?: candidates.first()
            }
            if (isAllowedAddress(address = addr, sourceInterface = fallback)) {
                acceptedAddress = addr
                matchedInterface = fallback
                break
            }
        }
        val accepted = acceptedAddress ?: throw TargetUrlValidationException(
            "Target address is not allowed by policy $policy: $host ($ipv4Addresses)",
        )

        val hostHeader = if (port == 80) host else "$host:$port"
        val rawPath = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val requestTarget = if (uri.rawQuery != null) {
            "$rawPath?${uri.rawQuery}"
        } else {
            rawPath
        }
        val endpoint = ValidatedEndpoint(
            uri = uri,
            hostHeader = hostHeader,
            address = accepted,
            port = port,
            requestTarget = requestTarget,
        )
        return endpoint to matchedInterface
    }

    private fun parseUri(
        url: String,
    ): URI =
        try {
            URI(url.trim())
        } catch (e: Exception) {
            throw TargetUrlValidationException("Invalid URL syntax: $url", e)
        }

    private fun isAllowedAddress(
        address: Inet4Address,
        sourceInterface: NetworkInterfaceInfo?,
    ): Boolean {
        if (NetworkInterfaces.isDisallowedHostAddress(address)) {
            return false
        }
        if (address.isLoopbackAddress) {
            return allowLoopback || sourceInterface?.isLoopback == true
        }
        return when (policy) {
            UrlValidationPolicy.ANY_HTTP -> true

            UrlValidationPolicy.LOCAL_NETWORK_ONLY -> isAllowedLocalAddress(
                address = address,
                sourceInterface = sourceInterface,
            )
        }
    }

    private fun isAllowedLocalAddress(
        address: Inet4Address,
        sourceInterface: NetworkInterfaceInfo?,
    ): Boolean {
        if (sourceInterface != null && !sourceInterface.isLoopback) {
            return sourceInterface.isSameSubnet(address) ||
                NetworkInterfaces.isPrivateIpv4(address)
        }
        return NetworkInterfaces.isPrivateIpv4(address)
    }
}
