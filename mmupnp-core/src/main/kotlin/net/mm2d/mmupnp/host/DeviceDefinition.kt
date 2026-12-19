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

import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.Icon
import net.mm2d.mmupnp.StateVariable
import net.mm2d.mmupnp.internal.toImmutableList

/**
 * [DeviceHost] が公開する UPnP デバイスの不変定義。
 *
 * 渡されたコレクションは防御的にコピーされるため、生成後に元の可変リストを変更しても影響を受けない。
 *
 * @property udn デバイスを一意に識別する UDN（例: `uuid:...`）
 * @property deviceType デバイス種別（例: `urn:schemas-upnp-org:device:Basic:1`）
 * @property friendlyName 利用者向けの表示名
 * @property manufacturer 製造元名
 * @property manufacturerUrl 製造元 URL（任意）
 * @property modelDescription モデル説明（任意）
 * @property modelName モデル名
 * @property modelNumber モデル番号（任意）
 * @property modelUrl モデル情報 URL（任意）
 * @property serialNumber シリアル番号（任意）
 * @property upc UPC コード（任意）
 * @property presentationUrl プレゼンテーション URL（任意）
 * @property icons アイコン一覧（変更不可）
 * @property services 提供するサービス定義一覧（変更不可）
 * @property embeddedDevices 埋め込みデバイス定義一覧（変更不可）
 */
public class DeviceDefinition(
    public val udn: String,
    public val deviceType: String,
    public val friendlyName: String,
    public val manufacturer: String,
    public val manufacturerUrl: String? = null,
    public val modelDescription: String? = null,
    public val modelName: String,
    public val modelNumber: String? = null,
    public val modelUrl: String? = null,
    public val serialNumber: String? = null,
    public val upc: String? = null,
    public val presentationUrl: String? = null,
    icons: List<Icon> = emptyList(),
    services: List<ServiceDefinition> = emptyList(),
    embeddedDevices: List<DeviceDefinition> = emptyList(),
) {
    public val icons: List<Icon> = icons.toImmutableList()
    public val services: List<ServiceDefinition> = services.toImmutableList()
    public val embeddedDevices: List<DeviceDefinition> = embeddedDevices.toImmutableList()

    /**
     * 一部のプロパティを差し替えた新しい [DeviceDefinition] を返す。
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
        icons: List<Icon> = this.icons,
        services: List<ServiceDefinition> = this.services,
        embeddedDevices: List<DeviceDefinition> = this.embeddedDevices,
    ): DeviceDefinition =
        DeviceDefinition(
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
            icons = icons,
            services = services,
            embeddedDevices = embeddedDevices,
        )

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is DeviceDefinition) return false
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
        result = 31 * result + icons.hashCode()
        result = 31 * result + services.hashCode()
        result = 31 * result + embeddedDevices.hashCode()
        return result
    }

    override fun toString(): String =
        "DeviceDefinition(udn=$udn, deviceType=$deviceType, friendlyName=$friendlyName, " +
            "services=${services.size}, embeddedDevices=${embeddedDevices.size})"
}

/**
 * [DeviceHost] が公開する UPnP サービスの不変定義。
 *
 * 渡されたコレクションは防御的にコピーされるため、生成後に元の可変リストを変更しても影響を受けない。
 *
 * @property serviceType サービス種別（例: `urn:schemas-upnp-org:service:Sample:1`）
 * @property serviceId サービス識別子（例: `urn:upnp-org:serviceId:Sample`）
 * @property scpdPath サービス記述 XML を配信するパス（空の場合は自動割り当て）
 * @property controlPath SOAP 制御を受け付けるパス（空の場合は自動割り当て）
 * @property eventSubPath GENA イベント購読を受け付けるパス（空の場合は自動割り当て）
 * @property actions サービスが公開するアクション一覧（変更不可）
 * @property stateVariables サービスが公開する状態変数一覧（変更不可）
 */
public class ServiceDefinition(
    public val serviceType: String,
    public val serviceId: String,
    public val scpdPath: String = "",
    public val controlPath: String = "",
    public val eventSubPath: String = "",
    actions: List<Action> = emptyList(),
    stateVariables: List<StateVariable> = emptyList(),
) {
    public val actions: List<Action> = actions.toImmutableList()
    public val stateVariables: List<StateVariable> = stateVariables.toImmutableList()

    /**
     * 一部のプロパティを差し替えた新しい [ServiceDefinition] を返す。
     */
    public fun copy(
        serviceType: String = this.serviceType,
        serviceId: String = this.serviceId,
        scpdPath: String = this.scpdPath,
        controlPath: String = this.controlPath,
        eventSubPath: String = this.eventSubPath,
        actions: List<Action> = this.actions,
        stateVariables: List<StateVariable> = this.stateVariables,
    ): ServiceDefinition =
        ServiceDefinition(
            serviceType = serviceType,
            serviceId = serviceId,
            scpdPath = scpdPath,
            controlPath = controlPath,
            eventSubPath = eventSubPath,
            actions = actions,
            stateVariables = stateVariables,
        )

    override fun equals(
        other: Any?,
    ): Boolean {
        if (this === other) return true
        if (other !is ServiceDefinition) return false
        return serviceType == other.serviceType &&
            serviceId == other.serviceId &&
            scpdPath == other.scpdPath &&
            controlPath == other.controlPath &&
            eventSubPath == other.eventSubPath &&
            actions == other.actions &&
            stateVariables == other.stateVariables
    }

    override fun hashCode(): Int {
        var result = serviceType.hashCode()
        result = 31 * result + serviceId.hashCode()
        result = 31 * result + scpdPath.hashCode()
        result = 31 * result + controlPath.hashCode()
        result = 31 * result + eventSubPath.hashCode()
        result = 31 * result + actions.hashCode()
        result = 31 * result + stateVariables.hashCode()
        return result
    }

    override fun toString(): String =
        "ServiceDefinition(serviceType=$serviceType, serviceId=$serviceId, " +
            "actions=${actions.size}, stateVariables=${stateVariables.size})"
}
