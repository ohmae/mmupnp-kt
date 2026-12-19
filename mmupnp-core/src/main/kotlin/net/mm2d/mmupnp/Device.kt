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

package net.mm2d.mmupnp

import net.mm2d.mmupnp.internal.toImmutableList

/**
 * UPnP デバイス記述（DDD）から得られるデバイスの不変モデル。
 *
 * 通信状態や親への参照を持たず、渡されたコレクションは防御的にコピーされるため、
 * UI 状態やドメイン層へそのまま安全に受け渡せる。
 *
 * @property udn デバイスを一意に識別する UDN（例: `uuid:...`）
 * @property deviceType デバイス種別（例: `urn:schemas-upnp-org:device:Basic:1`）
 * @property friendlyName 利用者向けの表示名
 * @property manufacturer 製造元名
 * @property manufacturerUrl 製造元 URL
 * @property modelDescription モデル説明
 * @property modelName モデル名
 * @property modelNumber モデル番号
 * @property modelUrl モデル情報 URL
 * @property serialNumber シリアル番号
 * @property upc UPC コード
 * @property presentationUrl プレゼンテーション URL（解決済み絶対 URL）
 * @property location デバイス記述を取得した LOCATION URL
 * @property baseUrl 相対 URL 解決に用いたベース URL
 * @property icons デバイスが提供するアイコン一覧（変更不可）
 * @property services デバイスが提供するサービス一覧（変更不可）
 * @property embeddedDevices 埋め込みデバイス一覧（変更不可）
 */
public class Device(
    public val udn: String,
    public val deviceType: String,
    public val friendlyName: String,
    public val manufacturer: String = "",
    public val manufacturerUrl: String? = null,
    public val modelDescription: String? = null,
    public val modelName: String = "",
    public val modelNumber: String? = null,
    public val modelUrl: String? = null,
    public val serialNumber: String? = null,
    public val upc: String? = null,
    public val presentationUrl: String? = null,
    public val location: String = "",
    public val baseUrl: String = location,
    icons: List<Icon> = emptyList(),
    services: List<Service> = emptyList(),
    embeddedDevices: List<Device> = emptyList(),
) {
    public val icons: List<Icon> = icons.toImmutableList()
    public val services: List<Service> = services.toImmutableList()
    public val embeddedDevices: List<Device> = embeddedDevices.toImmutableList()

    /**
     * 指定したサービス ID に一致するサービスをこのデバイス直下から検索する。
     */
    public fun findServiceById(
        serviceId: String,
    ): Service? =
        services.firstOrNull { it.serviceId == serviceId }

    /**
     * 指定したサービス種別に一致するサービスをこのデバイス直下から検索する。
     */
    public fun findServiceByType(
        serviceType: String,
    ): Service? =
        services.firstOrNull { it.serviceType == serviceType }

    /**
     * 指定した UDN に一致するデバイスを自身および埋め込みデバイスから再帰的に検索する。
     */
    public fun findDeviceByUdn(
        udn: String,
    ): Device? {
        if (this.udn == udn) {
            return this
        }
        for (embedded in embeddedDevices) {
            val found = embedded.findDeviceByUdn(udn)
            if (found != null) {
                return found
            }
        }
        return null
    }

    /**
     * 一部のプロパティを差し替えた新しい [Device] を返す。
     */
    public fun copy(
        udn: String = this.udn,
        deviceType: String = this.deviceType,
        friendlyName: String = this.friendlyName,
        manufacturer: String = this.manufacturer,
        manufacturerUrl: String? = this.manufacturerUrl,
        modelDescription: String? = this.modelDescription,
        modelName: String = this.modelName,
        modelNumber: String? = this.modelNumber,
        modelUrl: String? = this.modelUrl,
        serialNumber: String? = this.serialNumber,
        upc: String? = this.upc,
        presentationUrl: String? = this.presentationUrl,
        location: String = this.location,
        baseUrl: String = this.baseUrl,
        icons: List<Icon> = this.icons,
        services: List<Service> = this.services,
        embeddedDevices: List<Device> = this.embeddedDevices,
    ): Device =
        Device(
            udn = udn,
            deviceType = deviceType,
            friendlyName = friendlyName,
            manufacturer = manufacturer,
            manufacturerUrl = manufacturerUrl,
            modelDescription = modelDescription,
            modelName = modelName,
            modelNumber = modelNumber,
            modelUrl = modelUrl,
            serialNumber = serialNumber,
            upc = upc,
            presentationUrl = presentationUrl,
            location = location,
            baseUrl = baseUrl,
            icons = icons,
            services = services,
            embeddedDevices = embeddedDevices,
        )

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is Device) return false
        return udn == other.udn &&
            deviceType == other.deviceType &&
            friendlyName == other.friendlyName &&
            manufacturer == other.manufacturer &&
            manufacturerUrl == other.manufacturerUrl &&
            modelDescription == other.modelDescription &&
            modelName == other.modelName &&
            modelNumber == other.modelNumber &&
            modelUrl == other.modelUrl &&
            serialNumber == other.serialNumber &&
            upc == other.upc &&
            presentationUrl == other.presentationUrl &&
            location == other.location &&
            baseUrl == other.baseUrl &&
            icons == other.icons &&
            services == other.services &&
            embeddedDevices == other.embeddedDevices
    }

    override fun hashCode(): Int {
        var result = udn.hashCode()
        result = 31 * result + deviceType.hashCode()
        result = 31 * result + friendlyName.hashCode()
        result = 31 * result + manufacturer.hashCode()
        result = 31 * result + (manufacturerUrl?.hashCode() ?: 0)
        result = 31 * result + (modelDescription?.hashCode() ?: 0)
        result = 31 * result + modelName.hashCode()
        result = 31 * result + (modelNumber?.hashCode() ?: 0)
        result = 31 * result + (modelUrl?.hashCode() ?: 0)
        result = 31 * result + (serialNumber?.hashCode() ?: 0)
        result = 31 * result + (upc?.hashCode() ?: 0)
        result = 31 * result + (presentationUrl?.hashCode() ?: 0)
        result = 31 * result + location.hashCode()
        result = 31 * result + baseUrl.hashCode()
        result = 31 * result + icons.hashCode()
        result = 31 * result + services.hashCode()
        result = 31 * result + embeddedDevices.hashCode()
        return result
    }

    override fun toString(): String =
        "Device(udn=$udn, deviceType=$deviceType, friendlyName=$friendlyName, location=$location, " +
            "services=${services.size}, embeddedDevices=${embeddedDevices.size})"
}
