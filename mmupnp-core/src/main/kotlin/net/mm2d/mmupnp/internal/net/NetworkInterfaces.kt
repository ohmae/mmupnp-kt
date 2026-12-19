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

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * IPv4 通信に使用するネットワークインターフェース情報。
 */
internal data class NetworkInterfaceInfo(
    val networkInterface: NetworkInterface,
    val address: Inet4Address,
    val prefixLength: Short,
    val isLoopback: Boolean,
) {
    /**
     * 指定した IPv4 アドレスがこのインターフェースと同一サブネットに属するかを判定する。
     */
    fun isSameSubnet(
        target: Inet4Address,
    ): Boolean {
        val prefix = prefixLength.toInt().coerceIn(0, 32)
        if (prefix == 0) {
            return false
        }
        val mask = if (prefix == 32) {
            0xFFFFFFFFL
        } else {
            (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        }
        val selfBits = address.toIpv4Long()
        val targetBits = target.toIpv4Long()
        return (selfBits and mask) == (targetBits and mask)
    }
}

/**
 * IPv4 ネットワークインターフェースの列挙およびアドレス分類ユーティリティ。
 */
internal object NetworkInterfaces {
    /**
     * 利用可能な IPv4 ネットワークインターフェースを選択する。
     */
    fun selectIpv4Interfaces(
        configured: List<NetworkInterface>,
        allowLoopback: Boolean,
    ): List<NetworkInterfaceInfo> {
        val candidates = configured.ifEmpty {
            runCatching {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            }.getOrDefault(emptyList())
        }
        return candidates.flatMap { nif ->
            val active = runCatching {
                nif.isUp && (nif.supportsMulticast() || (allowLoopback && nif.isLoopback))
            }.getOrDefault(false)
            if (!active) {
                return@flatMap emptyList()
            }
            val loopback = runCatching { nif.isLoopback }.getOrDefault(false)
            if (loopback && !allowLoopback) {
                return@flatMap emptyList()
            }
            nif.interfaceAddresses.mapNotNull { ia ->
                val ipv4 = ia.address as? Inet4Address ?: return@mapNotNull null
                NetworkInterfaceInfo(
                    networkInterface = nif,
                    address = ipv4,
                    prefixLength = ia.networkPrefixLength,
                    isLoopback = loopback,
                )
            }
        }
    }

    /**
     * RFC 1918 のプライベート IPv4 アドレス（10/8、172.16/12、192.168/16）かを判定する。
     */
    fun isPrivateIpv4(
        address: Inet4Address,
    ): Boolean {
        val bytes = address.address
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return b0 == 10 ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168)
    }

    /**
     * ブロードキャスト・マルチキャスト・未指定アドレスなど、単一ホスト接続先として不適切な IPv4 アドレスかを判定する。
     */
    fun isDisallowedHostAddress(
        address: Inet4Address,
    ): Boolean {
        val bits = address.toIpv4Long()
        return address.isAnyLocalAddress ||
            address.isMulticastAddress ||
            bits == 0xFFFFFFFFL
    }
}

private fun Inet4Address.toIpv4Long(): Long {
    val bytes = address
    return ((bytes[0].toLong() and 0xFFL) shl 24) or
        ((bytes[1].toLong() and 0xFFL) shl 16) or
        ((bytes[2].toLong() and 0xFFL) shl 8) or
        (bytes[3].toLong() and 0xFFL)
}
