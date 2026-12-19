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

import net.mm2d.mmupnp.Device

/**
 * [ControlPoint] によるデバイスの発見・更新・消失イベント。
 *
 * [ControlPoint.events] は差分通知ストリームであり、購読開始前のイベントや処理遅延時の
 * バッファ超過分は取りこぼし得る。現在認識している正確なデバイス一覧は常に [ControlPoint.devices]
 * から参照すること。
 */
public sealed interface DiscoveryEvent {
    /** 対象のデバイスモデル。 */
    public val device: Device

    /**
     * 新しいデバイスの DDD 取得および各サービスの SCPD 取得試行が完了し、新たに登録された。
     *
     * 個別のサービスで SCPD 取得に失敗した場合、そのサービスは
     * [net.mm2d.mmupnp.Service.description] が `null` の状態で [device] に含まれる。
     */
    public data class Found(
        override val device: Device,
    ) : DiscoveryEvent

    /**
     * 既存デバイスの記述または接続情報が更新された。
     */
    public data class Updated(
        override val device: Device,
    ) : DiscoveryEvent

    /**
     * デバイスが `ssdp:byebye` を送信したか、キャッシュ有効期限が切れて消失した。
     */
    public data class Lost(
        override val device: Device,
    ) : DiscoveryEvent
}
