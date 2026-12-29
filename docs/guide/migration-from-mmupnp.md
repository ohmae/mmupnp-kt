# 旧版（ohmae/mmupnp）からの移行ガイド

本書は、旧 [ohmae/mmupnp](https://github.com/ohmae/mmupnp) **v3.1.6** を基準として、
`mmupnp-kt`（`:mmupnp-core`）へ移行する際の設計上の違い、主要 API の対応関係、
およびコードの書き換え例をまとめます。

## 1. 移行の前提（非互換な再設計）

`mmupnp-kt` は旧 `ohmae/mmupnp` とのソース互換性・バイナリ互換性を持ちません。
パッケージ・アーティファクトともに新規に設計しています。

| 項目 | 旧 `ohmae/mmupnp`（v3.1.6） | `mmupnp-kt` |
| --- | --- | --- |
| Maven 座標 | `net.mm2d.mmupnp:mmupnp` | `net.mm2d.mmupnp:mmupnp-core` |
| パッケージ | `net.mm2d.upnp` | `net.mm2d.mmupnp` / `.cp` / `.host` |
| 動作要件 | Java 7 以上（Kotlin 1.3 以上） | Java 11 以上 / Android 12（API 31）以上 |
| 非同期モデル | コールバック・独自スレッド管理（一部 `suspend` 補助あり） | Kotlin Coroutines（`suspend` / `Flow`）前提 |
| モデルの性質 | 双方向参照・通信メソッドを持つ可変モデル | 不変データモデル（通信責務は `ControlPoint` 側） |
| デバイス公開 | ControlPoint のみ | `ControlPoint` と `DeviceHost` の双方に対応 |
| 時間表現 | `Long` / `Int`（ミリ秒・秒） | `kotlin.time.Duration` |

## 2. 設計思想の主な変更点

### 2.1 通信層とデータモデルの分離

旧版では `Device`、`Service`、`Action` が内部に `ControlPoint` への参照を持ち、
`action.invokeSync(...)` や `service.subscribeSync(...)` のようにモデル自身のメソッドで通信を行いました。

`mmupnp-kt` では、`Device` / `Service` / `Action` / `StateVariable` をすべて不変データモデルとし、
通信処理は `ControlPoint` へ集約しています。これにより、Jetpack Compose の UI 状態や
ViewModel の `StateFlow` へ記述モデルをそのまま安全に保持できます。

### 2.2 Coroutines と `Flow` による状態・イベント管理

旧版の `DiscoveryListener` や `EventListener`（旧 `NotifyEventListener`）に代わり、
`mmupnp-kt` では `StateFlow` / `SharedFlow` / `Flow` を使用します。

- デバイス一覧の正本は `ControlPoint.devices: StateFlow<List<Device>>` です。
- 発見・更新・消失の差分は `ControlPoint.events: SharedFlow<DiscoveryEvent>` で購読します。
- GENA イベントは `ControlPoint.observeEvents(service): Flow<EventMessage>` で、
  収集の開始・自動更新・キャンセル時の解除までを一貫して扱えます。

### 2.3 SOAP Fault と通信エラーの明確な区別

旧版の `Action.invokeSync`（および `invokeAsync`）は、既定（`returnErrorResponse = false`）では
SOAP エラー応答時に `IOException` を送出します。
`returnErrorResponse = true` を指定した場合のみ、SOAP Fault の内容が
`Action.ERROR_CODE_KEY` や `Action.ERROR_DESCRIPTION_KEY` などのキーで戻り値 `Map<String, String>` へ
格納されます。

`mmupnp-kt` では戻り値を `ActionResult`（`Success` / `Fault`）の sealed interface で表現します。
通信障害やタイムアウトは `IOException` として送出され、UPnP プロトコル上の SOAP Fault は
`ActionResult.Fault` として型レベルで明確に分離されます。
例外として扱いたい場合は `result.getOrThrow()` を呼ぶことで `SoapFaultException` へ変換できます。

### 2.4 URL 検証とセキュリティの既定強化

`mmupnp-kt` では SSRF や DNS リバインディングへの対策として、既定で
`UrlValidationPolicy.LOCAL_NETWORK_ONLY` が有効です。特殊なネットワーク構成の機器を扱う場合のみ
`ControlPointConfig.urlValidationPolicy` を明示的に変更してください。

## 3. 主要 API 対応表

| 用途 | 旧 `ohmae/mmupnp`（v3.1.6） | `mmupnp-kt` |
| --- | --- | --- |
| ControlPoint 生成 | `ControlPointFactory.create(...)` | `ControlPoint(ControlPointConfig(...))` |
| 初期化・開始 | `initialize()` → `start()` | `suspend fun start()` |
| 停止・破棄 | `stop()` → `terminate()` | `suspend fun stop()` → `close()` |
| デバイス検索 | `search(st)` | `suspend fun sendSearch(target, mx)` |
| 発見通知 | `addDiscoveryListener(listener)` | `devices: StateFlow<List<Device>>` / `events: SharedFlow<DiscoveryEvent>` |
| デバイス取得 | `deviceList` / `getDevice(udn)` | `devices.value` / `findDevice(udn)` |
| LOCATION からの取得 | `tryAddDevice(uuid, location)` / `tryAddPinnedDevice(location)`（管理一覧へ登録を試行） | `suspend fun fetchDevice(location, fetchServiceDescriptions)`（取得して返すのみで `devices` / `events` へは登録しないため単純置換不可） |
| サービス検索 | `device.findServiceById(id)` | `device.findServiceById(id)` |
| アクション検索 | `service.findAction(name)` / `device.findAction(name)` | `service.findAction(name)` |
| アクション実行 | `action.invokeSync(args, returnErrorResponse)` / `invokeAsync(...)` | `controlPoint.invokeAction(service, actionName, args)` |
| イベント購読 | `service.subscribeSync(keepRenew)` + `addEventListener(...)`（旧 `addNotifyEventListener` は非推奨） | `controlPoint.observeEvents(service)` または `controlPoint.subscribe(service)` |
| 購読解除 | `service.unsubscribeSync()` / `unsubscribeAsync()` | `Flow` キャンセルまたは `subscription.unsubscribe()` |

## 4. コード移行例

### 4.1 探索の開始とデバイス監視

**旧版（`ohmae/mmupnp` v3.1.6）:**

```kotlin
val cp = ControlPointFactory.create()
cp.addDiscoveryListener(
    Adapter.discoveryListener(
        discover = { device -> println("Found: ${device.friendlyName}") },
        lost = { device -> println("Lost: ${device.friendlyName}") },
    ),
)
cp.initialize()
cp.start()
cp.search()
```

**新版（`mmupnp-kt`）:**

```kotlin
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.mm2d.mmupnp.cp.ControlPoint
import net.mm2d.mmupnp.cp.SearchTarget

suspend fun observeDevices(): Nothing = coroutineScope {
    val cp = ControlPoint()
    val collectorJob = launch {
        cp.devices.collect { devices ->
            println("Devices: ${devices.map { it.friendlyName }}")
        }
    }
    try {
        cp.start()
        cp.sendSearch(SearchTarget.All)
        awaitCancellation()
    } finally {
        collectorJob.cancel()
        withContext(NonCancellable) {
            cp.stop()
        }
        cp.close()
    }
}
```

### 4.2 SOAP アクション呼び出し

**旧版（`ohmae/mmupnp` v3.1.6）:**

```kotlin
val action = device.findAction("Browse") ?: return
// 既定 (returnErrorResponse = false) では SOAP Fault 時に IOException が送出される。
// エラー内容を Map で受け取る場合は returnErrorResponse = true を指定する。
val result = action.invokeSync(
    argumentValues = mapOf(
        "ObjectID" to "0",
        "BrowseFlag" to "BrowseDirectChildren",
        "Filter" to "*",
        "StartingIndex" to "0",
        "RequestedCount" to "20",
        "SortCriteria" to "",
    ),
    returnErrorResponse = true,
)
val errorCode = result[Action.ERROR_CODE_KEY]
```

**新版（`mmupnp-kt`）:**

```kotlin
import net.mm2d.mmupnp.ActionResult
import net.mm2d.mmupnp.Device
import net.mm2d.mmupnp.cp.ControlPoint

suspend fun browseRoot(
    cp: ControlPoint,
    device: Device,
) {
    val service = device.findServiceById("urn:upnp-org:serviceId:ContentDirectory") ?: return
    val result = cp.invokeAction(
        service = service,
        actionName = "Browse",
        arguments = mapOf(
            "ObjectID" to "0",
            "BrowseFlag" to "BrowseDirectChildren",
            "Filter" to "*",
            "StartingIndex" to "0",
            "RequestedCount" to "20",
            "SortCriteria" to "",
        ),
    )
    when (result) {
        is ActionResult.Success -> {
            val didl = result["Result"]
            val numberReturned = result["NumberReturned"]
            println("returned=$numberReturned, didlLength=${didl?.length ?: 0}")
        }
        is ActionResult.Fault -> {
            println("UPnP Error ${result.error.code}: ${result.error.description}")
        }
    }
}
```

### 4.3 GENA イベント購読

**旧版（`ohmae/mmupnp` v3.1.6）:**

```kotlin
// v3.1.6 では EventListener が推奨（NotifyEventListener は非推奨）。
// どちらも通常の interface のため、ラムダで渡す場合は Adapter を経由する。
cp.addEventListener(
    Adapter.eventListener { service, seq, properties ->
        properties.forEach { (variable, value) ->
            println("${service.serviceId}: $variable=$value (seq=$seq)")
        }
    },
)
service.subscribeSync(keepRenew = true)
```

**新版（`mmupnp-kt`）:**

```kotlin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.mm2d.mmupnp.Service
import net.mm2d.mmupnp.cp.ControlPoint

fun subscribeEvents(
    scope: CoroutineScope,
    cp: ControlPoint,
    service: Service,
): Job =
    scope.launch {
        cp.observeEvents(service).collect { message ->
            message.properties.forEach { (variable, value) ->
                println("${service.serviceId}: $variable=$value (seq=${message.sequenceNumber})")
            }
        }
    }
// 購読解除時は返却された Job を cancel() するだけで UNSUBSCRIBE が送信される
```

## 5. 旧版との差分・注意事項

- **アイコン画像のバイナリ取得**: `Icon` はメタデータと URL のみを保持します。
  画像データの取得はアプリ側の画像ローダー（Coil 等）または HTTP クライアントで行ってください。
- **`Device` の `findAction` 直接呼び出し**: `mmupnp-kt` では `device.findServiceById(...)` または
  `device.findServiceByType(...)` で対象サービスを特定してから `service.findAction(...)` を呼び出します。
  複数サービス間でアクション名が重複するケースでの曖昧さを避けるための設計です。
- **IPv6 デュアルスタック**: 旧版 v3.1.6 では IPv4/IPv6 デュアルスタックが既定でしたが、
  `mmupnp-kt` の現行実装は IPv4 のみ対応しており、IPv6 は未対応です。IPv6 対応方針は
  [IPv6 デュアルスタック対応検討](https://github.com/ohmae/mmupnp-kt/blob/main/docs/design/ipv6-consideration.md) を参照してください。
- **ネットワークインターフェースの変化への追従**: Android 等で Wi-Fi 切り替えが発生した場合は、
  アプリ側でネットワーク変化を検知し、`stop()` → `start()` で再起動してください。
- **UPnP AV（MediaServer / MediaRenderer / DIDL-Lite）**: `:mmupnp-core` は UDA コアに責務を絞っています。
  UPnP AV の専用抽象化は別モジュールとして検討中です（[UPnP AV モジュール検討](https://github.com/ohmae/mmupnp-kt/blob/main/docs/design/upnp-av-consideration.md)）。
