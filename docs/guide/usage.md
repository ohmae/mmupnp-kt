# 利用ガイド

本書は、`:mmupnp-core`（`net.mm2d.mmupnp:mmupnp-core`）を使って UPnP の ControlPoint および
DeviceHost を実装するための基本的な手順と注意点をまとめます。

本書は最新のソースコードに基づいて記述しており、未リリースの変更を含む場合があります。
特定のリリース版のドキュメントが必要な場合は、該当リリースの Git タグから参照してください。

公開 API の詳細は [API リファレンス](https://ohmae.github.io/mmupnp-kt/api/) を参照してください。

## 1. 動作環境と導入

0.0.x は作者による検証段階のため、第三者の利用は推奨しません。
更新時の互換性については [0 系のバージョンと互換性](../../README.md#0-系のバージョンと互換性) を参照してください。

導入前に [動作環境と対応範囲](./support.md) を確認してください。

### Gradle 依存関係

`:mmupnp-core` は Maven Central から導入できます。
`kotlinx-coroutines-core` を `api` 依存として公開しているため、
利用側が Coroutines を別途宣言していなくてもコンパイルできます。

```kotlin
dependencies {
    implementation("net.mm2d.mmupnp:mmupnp-core:0.0.2")
}
```

## 2. ControlPoint の使い方

`ControlPoint` は、ネットワーク上の UPnP デバイスを探索し、デバイス記述（DDD）・
サービス記述（SCPD）を取得して、SOAP アクションの実行や GENA イベント購読を行うためのクライアントです。

### 2.1 生成・起動・探索

`ControlPoint()` でインスタンスを生成し、`start()` で SSDP の送受信を開始します。
`sendSearch()` は UDP マルチキャストで `M-SEARCH` を送信して送信試行結果（`SearchDispatchResult`）を返し、
発見されたデバイスは `devices`（現在状態の正本）および `events`（差分通知）へ非同期に反映されます。

```kotlin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.mm2d.mmupnp.cp.ControlPoint
import net.mm2d.mmupnp.cp.DiscoveryEvent
import net.mm2d.mmupnp.cp.SearchTarget
import kotlin.time.Duration.Companion.seconds

suspend fun discoverDevices() = coroutineScope {
    val controlPoint = ControlPoint()
    val collectorJob = launch {
        controlPoint.events.collect { event ->
            when (event) {
                is DiscoveryEvent.Found -> println("発見: ${event.device.friendlyName}")
                is DiscoveryEvent.Updated -> println("更新: ${event.device.friendlyName}")
                is DiscoveryEvent.Lost -> println("消失: ${event.device.friendlyName}")
            }
        }
    }

    try {
        controlPoint.start()
        val result = controlPoint.sendSearch(target = SearchTarget.RootDevice, mx = 3.seconds)
        if (!result.hasSucceeded) {
            println("M-SEARCH の送信にすべて失敗しました")
        }
        delay(5.seconds)

        val currentDevices = controlPoint.devices.value
        println("認識中のデバイス数: ${currentDevices.size}")
    } finally {
        collectorJob.cancel()
        controlPoint.stop()
        controlPoint.close()
    }
}
```

- 現在認識している正確なデバイス一覧は常に `devices: StateFlow<List<Device>>` を参照してください。
  `events` は差分通知ストリームであり、購読開始前のイベントや処理遅延時の超過分は保持されません。
- `ControlPointConfig` を使うと、利用する `NetworkInterface`、ループバック許可（テスト向け）、
  HTTP タイムアウト、URL 検証ポリシー、親 `CoroutineContext` などを細かく設定できます。

### 2.2 LOCATION URL からの直接取得

キャッシュ済みの `LOCATION` URL から SSDP 探索を経由せずデバイス記述を再取得したい場合は、
`fetchDevice()` を利用します。取得したデバイスは `devices` や `events` には自動登録されません。

```kotlin
import net.mm2d.mmupnp.Device
import net.mm2d.mmupnp.cp.ControlPoint

suspend fun refetchDevice(
    controlPoint: ControlPoint,
    location: String,
): Device =
    controlPoint.fetchDevice(
        location = location,
        fetchServiceDescriptions = true,
    )
```

`fetchServiceDescriptions = true` とすると、各サービスの SCPD も取得して
`Service.description` へ格納します。個別サービスの SCPD 取得に失敗した場合は、
該当サービスの `description` が `null` のまま返却されます。
既定の URL 検証ポリシー（`UrlValidationPolicy.LOCAL_NETWORK_ONLY`）が適用されるため、
LAN 内の到達可能な `LOCATION`（例: 事前に発見した `device.location`）を渡してください。

### 2.3 SOAP アクションの実行

`Device` や `Service` は通信状態を持たない不変データモデルです。
アクション実行時は、対象の `Service` を `controlPoint.invokeAction()` へ渡します。

```kotlin
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.Device
import net.mm2d.mmupnp.cp.ControlPoint

suspend fun turnOn(
    controlPoint: ControlPoint,
    device: Device,
) {
    val service = device.findServiceById("urn:upnp-org:serviceId:SwitchPower") ?: return
    val result = controlPoint.invokeAction(
        service = service,
        actionName = "SetTarget",
        arguments = mapOf("newTargetValue" to "1"),
    )
    when (result) {
        is ActionResult.Success -> {
            println("成功: ${result.arguments}")
        }
        is ActionResult.Fault -> {
            println("SOAP Fault: code=${result.error.code}, desc=${result.error.description}")
        }
    }
}
```

SOAP Fault を例外として扱いたい場合は `result.getOrThrow()` を使用できます。
この場合、成功時は出力引数 `Map<String, String>` を返し、`Fault` 時は `SoapFaultException` を送出します。
通信エラーやタイムアウト、URL 検証拒否などは `IOException` として送出されます。

### 2.4 GENA イベントの購読

最も簡単な方法は `observeEvents()` です。`Flow` の収集開始時に `SUBSCRIBE`（自動更新有効）を行い、
収集がキャンセルまたは終了すると自動で `UNSUBSCRIBE` を送信します。

```kotlin
import net.mm2d.mmupnp.Service
import net.mm2d.mmupnp.cp.ControlPoint
import kotlin.time.Duration.Companion.minutes

suspend fun observeServiceEvents(
    controlPoint: ControlPoint,
    service: Service,
) {
    controlPoint.observeEvents(service, requestedTimeout = 5.minutes).collect { message ->
        println("SEQ=${message.sequenceNumber}, gap=${message.hasGap}, props=${message.properties}")
    }
}
```

購読 ID（`SID`）や手動更新（`renew()`）を制御したい場合は `subscribe()` を使用し、
不要になったタイミングで `unsubscribe()` を呼び出してください。

### 2.5 ライフサイクル管理（`stop` と `close`）

- `stop()`: ソケット・HTTP サーバー・内部コルーチンを停止し、`devices` をクリアします。
  その後、再び `start()` で再開できます。
- `close()`: インスタンスを永続的に終了する終端操作です。呼び出し後は再び `start()` できません。
  `UNSUBSCRIBE` や `ssdp:byebye` などの優雅な停止を行いたい場合は、先に `stop()` を呼び出してください。
- `ControlPointConfig.coroutineContext` に親 `Job` を渡すと、内部処理はその子 `SupervisorJob` として
  動作し、親スコープのキャンセルに合わせてソケットも自動的に解放されます。

## 3. DeviceHost の使い方

`DeviceHost` は、自身のアプリケーションを UPnP デバイスとしてネットワークへ公開するためのホストです。
HTTP サーバーによる DDD / SCPD 配信、SSDP 広告・`M-SEARCH` 応答、SOAP アクション受付、
GENA イベント購読管理および `NOTIFY` 配信をまとめて提供します。

### 3.1 デバイス定義と起動・終了

`DeviceDefinition` と `ServiceDefinition` でデバイス構造を定義し、`DeviceHost()` で生成します。
`serviceId` は埋め込みデバイスを含むツリー全体で一意である必要があります。
終了時は `stop()` で `ssdp:byebye` の送信を試みたうえで `close()` を呼び出してください。

```kotlin
import kotlinx.coroutines.awaitCancellation
import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.Argument
import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.StateVariable
import net.mm2d.mmupnp.Udn
import net.mm2d.mmupnp.UpnpError
import net.mm2d.mmupnp.host.DeviceDefinition
import net.mm2d.mmupnp.host.DeviceHost
import net.mm2d.mmupnp.host.ServiceDefinition

suspend fun runSampleLightHost() {
    val serviceId = "urn:upnp-org:serviceId:SwitchPower"
    val definition = DeviceDefinition(
        udn = Udn.random(),
        deviceType = "urn:schemas-upnp-org:device:BinaryLight:1",
        friendlyName = "Sample Light",
        manufacturer = "Example",
        modelName = "Light-1",
        services = listOf(
            ServiceDefinition(
                serviceType = "urn:schemas-upnp-org:service:SwitchPower:1",
                serviceId = serviceId,
                actions = listOf(
                    Action(
                        name = "SetTarget",
                        arguments = listOf(
                            Argument("newTargetValue", ArgumentDirection.IN, "Target"),
                        ),
                    ),
                ),
                stateVariables = listOf(
                    StateVariable(name = "Target", dataType = "boolean", sendEvents = false, defaultValue = "0"),
                    StateVariable(name = "Status", dataType = "boolean", sendEvents = true, defaultValue = "0"),
                ),
            ),
        ),
    )

    val host = DeviceHost(definition)
    host.setActionHandler(serviceId) { request ->
        when (request.actionName) {
            "SetTarget" -> {
                val target = request["newTargetValue"]
                if (target != "0" && target != "1") {
                    ActionResult.Fault(UpnpError.ARGUMENT_VALUE_INVALID)
                } else {
                    host.updateStateVariables(serviceId, mapOf("Status" to target))
                    ActionResult.Success()
                }
            }
            else -> ActionResult.Fault(UpnpError.INVALID_ACTION)
        }
    }

    try {
        host.start()
        println("公開エンドポイント: ${host.endpoints.value}")
        awaitCancellation()
    } finally {
        host.stop()
        host.close()
    }
}
```

### 3.2 状態変数と GENA 通知

- `updateStateVariables(serviceId, values)` を呼ぶと内部状態が更新され、`sendEvents = true` の
  状態変数は全購読者へ GENA `NOTIFY` として非同期に配信されます。
- `start()` 前に設定した値は、新規購読時の初回イベント（`SEQ: 0`）へ反映されます。
- 配信は購読者ごとの非同期キューで行われるため、`ActionHandler` 内から呼び出しても応答をブロックしません。
- 現在の購読総数は `host.subscriptionCount: StateFlow<Int>` から観測できます。

### 3.3 検証責務の分担

- **`DeviceHost`（ライブラリ側）**: SOAP 構文、`Content-Type`、`SOAPACTION`、対象アクションの存在確認
  （`401 Invalid Action`）、SCPD に基づく必須 `IN` 引数の存在・重複・順序検証（`402 Invalid Args`）を行います。
- **`ActionHandler`（利用者側）**: 引数値のデータ型変換、許可値・範囲チェック、および現在状態に応じた
  業務ロジック上の検証を行い、必要に応じて `ActionResult.Fault` を返却します。

## 4. セキュリティと URL 検証ポリシー

- **ControlPoint 側**: 既定の `UrlValidationPolicy.LOCAL_NETWORK_ONLY` では、`http` スキームかつ
  受信元インターフェースの到達範囲またはプライベートネットワーク内のアドレスのみへ接続します。
  名前解決後の IP アドレスへ直接接続することで DNS リバインディングを防止します。
  特殊な構成の機器と通信する必要がある場合のみ `UrlValidationPolicy.ANY_HTTP` を明示指定してください。
- **DeviceHost 側**: GENA `CALLBACK` ヘッダの配信先 URL には UDA 2.0 改訂版 §4.1.1 の安全要件を適用し、
  購読を受け付けたネットワークセグメント外の URL が 1 つでも含まれる場合は購読要求を拒否します。

## 5. Android で利用する際の注意点

`:mmupnp-core` は純粋な JVM ライブラリであり、Android 固有の権限管理や `MulticastLock` 制御を
内包しません。Android アプリから利用する場合は、利用側アプリで以下を設定してください。

### 5.1 マニフェスト権限

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
<uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE" />
<!-- Android 17（API 37）以上をターゲットとする場合 -->
<uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />
```

### 5.2 `WifiManager.MulticastLock` の取得

Android 端末では省電力のため Wi-Fi マルチキャストパケットが既定で破棄されることがあります。
SSDP の `NOTIFY` 広告や `M-SEARCH` を確実に受信するため、`ControlPoint` や `DeviceHost` の
稼働中は `WifiManager.MulticastLock` を取得し、停止時に必ず解放してください。

```kotlin
import android.content.Context
import android.net.wifi.WifiManager

suspend fun withMulticastLock(
    context: Context,
    block: suspend () -> Unit,
) {
    val wifiManager = context.applicationContext.getSystemService(WifiManager::class.java)
    val multicastLock = wifiManager?.createMulticastLock("mmupnp")?.apply {
        setReferenceCounted(false)
        acquire()
    }
    try {
        block()
    } finally {
        if (multicastLock?.isHeld == true) {
            multicastLock.release()
        }
    }
}
```

### 5.3 Android 17（API 37）以降のローカルネットワーク権限

`targetSdk >= 37` のアプリでは、LAN 内通信を行う前に実行時権限
`android.permission.ACCESS_LOCAL_NETWORK` をユーザーへ要求する必要があります。
権限が拒否された状態で LAN 通信を行うと、`ControlPoint` / `DeviceHost` の送受信は
タイムアウトや `IOException` となるため、アプリ側で権限状態を確認したうえで開始してください。

## 6. サンプルアプリ

リポジトリ内には Compose Desktop で実装した参考アプリを含めています。
実際の UI 連携やライフサイクル管理の例として参照してください。

- `:sample-browser`: `ControlPoint` を用いた UPnP デバイスブラウザ（探索・詳細表示・SOAP 実行・GENA 購読）
- `:sample-device`: `DeviceHost` を用いた UPnP デバイスシミュレーター（広告・アクション応答・状態変数通知）
