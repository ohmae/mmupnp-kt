# Module mmupnp-core

`mmupnp-core` は、Kotlin Coroutines と `Flow` を前提に設計された JVM / Android 向け
UPnP（UDA 1.1 基準・IPv4）コアライブラリです。
ControlPoint（探索・記述取得・SOAP 制御・GENA 購読）と
DeviceHost（広告・記述配信・SOAP 応答・GENA 通知）の双方を提供します。

主なパッケージは以下のとおりです。

- `net.mm2d.mmupnp`: デバイス・サービス・アクション・状態変数などの不変記述モデルと共通型
- `net.mm2d.mmupnp.cp`: ControlPoint の公開 API と探索・イベント購読モデル
- `net.mm2d.mmupnp.host`: DeviceHost の公開 API とデバイス定義・アクションハンドラ

# Package net.mm2d.mmupnp

UPnP デバイス記述（DDD）・サービス記述（SCPD）・SOAP 実行結果・URL 検証ポリシーなど、
ControlPoint と DeviceHost の双方で共通に利用する不変データモデルと基本型を提供します。

# Package net.mm2d.mmupnp.cp

ネットワーク上の UPnP デバイスを探索・制御・購読する [net.mm2d.mmupnp.cp.ControlPoint] と、
その設定（[net.mm2d.mmupnp.cp.ControlPointConfig]）、探索対象（[net.mm2d.mmupnp.cp.SearchTarget]）、
発見イベント（[net.mm2d.mmupnp.cp.DiscoveryEvent]）、GENA イベント購読（[net.mm2d.mmupnp.cp.EventSubscription] /
[net.mm2d.mmupnp.cp.EventMessage]）を提供します。

# Package net.mm2d.mmupnp.host

UPnP デバイスとして自身をネットワークへ公開する [net.mm2d.mmupnp.host.DeviceHost] と、
その設定（[net.mm2d.mmupnp.host.DeviceHostConfig]）、デバイス・サービス定義
（[net.mm2d.mmupnp.host.DeviceDefinition] / [net.mm2d.mmupnp.host.ServiceDefinition]）、
SOAP アクションハンドラ（[net.mm2d.mmupnp.host.ActionHandler]）を提供します。
