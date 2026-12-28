# 別モジュールでの UPnP AV 検討

本書は、`:mmupnp-core`（UDA コア）の上に構築する UPnP AV 向け拡張モジュールについて、
**仕様上の対象範囲**、**現行 `:mmupnp-core` の制約・前提**、および**将来の設計提案**を
区別して整理します。

## 1. 背景とモジュール分割方針（提案）

[設計・開発方針](../guide/design-policy.md) および [対応範囲](../support.md) に示すとおり、
本プロジェクトの最終的な活用像は Android 向け UPnP プレーヤー／サーバーを含むメディアセンターアプリの
基盤となることです。現行の `:mmupnp-core` は UDA（SSDP / DDD / SCPD / SOAP / GENA）の
汎用コアに責務を絞り、ランタイム依存を `kotlin-stdlib` と `kotlinx-coroutines-core` のみに維持しています。

このため、UPnP AV および周辺拡張は以下のように別モジュールへ分離する構成を将来案とします。

| モジュール案 | 公開座標案 | 依存先 | 主な責務 |
| --- | --- | --- | --- |
| `:mmupnp-core`（現行） | `net.mm2d.mmupnp:mmupnp-core` | なし（Coroutines のみ） | UDA コア |
| `:mmupnp-av`（提案） | `net.mm2d.mmupnp:mmupnp-av` | `:mmupnp-core` | MediaServer:1 / MediaRenderer:1、4 標準サービス、DIDL-Lite、`LastChange` |
| `:mmupnp-dlna`（将来案） | `net.mm2d.mmupnp:mmupnp-dlna` | `:mmupnp-av` | `protocolInfo` の `DLNA.ORG_*` パース・生成、ARIB TR-B14 / TR-B15 拡張メタデータ |
| `:mmupnp-android`（将来案） | `net.mm2d.mmupnp:mmupnp-android` | `:mmupnp-core` | `MulticastLock`、`ConnectivityManager` 連携、Android 17 権限ヘルパー |

DLNA / ARIB 拡張については、まず `:mmupnp-av` 内で未知の XML 要素・属性を欠落させずに保持できる
拡張ポイント（生要素マップや拡張パーサー差し込み口）を用意し、実アプリ要件が固まった段階で
`:mmupnp-dlna` を独立させるか `:mmupnp-av` 内のサブパッケージとするかを判断します。

## 2. 対象仕様と機能範囲（仕様要件）

仕様原典の索引は [UPnP・DLNA・ARIBの仕様索引](../spec/README.md) を参照してください。

### 2.1 デバイス種別

- **MediaServer:1** (`urn:schemas-upnp-org:device:MediaServer:1`)
- **MediaRenderer:1** (`urn:schemas-upnp-org:device:MediaRenderer:1`)

### 2.2 標準サービス（v1 基準・上位バージョン互換）

| サービス | サービス種別（接頭辞） | 主なアクション・イベント |
| --- | --- | --- |
| **ContentDirectory** | `urn:schemas-upnp-org:service:ContentDirectory:` | `Browse`、`Search`、`GetSearchCapabilities`、`GetSortCapabilities`、`GetSystemUpdateID`、`SystemUpdateID` / `ContainerUpdateIDs` イベント |
| **ConnectionManager** | `urn:schemas-upnp-org:service:ConnectionManager:` | `GetProtocolInfo`、`GetCurrentConnectionIDs`、`GetCurrentConnectionInfo`、`PrepareForConnection`、`ConnectionComplete` |
| **AVTransport** | `urn:schemas-upnp-org:service:AVTransport:` | `SetAVTransportURI`、`SetNextAVTransportURI`、`Play`、`Pause`、`Stop`、`Seek`、`GetTransportInfo`、`GetPositionInfo`、`GetMediaInfo`、`LastChange` イベント |
| **RenderingControl** | `urn:schemas-upnp-org:service:RenderingControl:` | `GetVolume`、`SetVolume`、`GetMute`、`SetMute`、`LastChange` イベント |

UPnP のバージョン互換規則により、実機には `:1` だけでなく `:2` / `:3` / `:4` を名乗る機器も存在します。
サービス検索時はバージョン番号の下位互換（v1 相当のアクション呼び出し）を考慮し、
プレフィックス一致またはバージョン解析を行えるようにします。

## 3. パッケージ・API 設計方針（提案）

`:mmupnp-core` で採用した「通信層と不変データモデルの分離」「Coroutines / `Flow` 前提」
「厳格な出力と寛容な入力」の原則を踏襲します。

### 3.1 パッケージ構成案

- `net.mm2d.mmupnp.av`: デバイス種別・サービス種別定数、共通データ型
  （`AvActionResult`、`ProtocolInfo`、再生時間、AV エラーコード）
- `net.mm2d.mmupnp.av.didl`: DIDL-Lite 不変モデル（`DidlDocument`、`DidlObject`、`DidlContainer`、
  `DidlItem`、`DidlResource`）、パーサー、シリアライザー
- `net.mm2d.mmupnp.av.event`: `LastChange` イベントモデルおよびパーサー／シリアライザー
- `net.mm2d.mmupnp.av.cp`: ControlPoint 向け型付きクライアント（`ContentDirectoryClient`、
  `ConnectionManagerClient`、`AvTransportClient`、`RenderingControlClient`）
- `net.mm2d.mmupnp.av.host`: DeviceHost 向け SCPD 定義ビルダーおよび型付きアクションハンドラ支援

### 3.2 ControlPoint 向け型付きクライアントのイメージ

現行の `:mmupnp-core` が提供する `ActionResult` は非ジェネリックな `Map<String, String>` ベースの結果型です。
`:mmupnp-core` の公開 API を変更せずに型安全なレスポンスを扱うため、`:mmupnp-av` 側で専用の
ジェネリック結果型（例: `AvActionResult<out T>`）を定義し、`ActionResult.Fault` をそのまま内包する案とします。

```kotlin
// 将来の設計イメージ（:mmupnp-av 側で定義する結果型案）
public sealed interface AvActionResult<out T> {
    public data class Success<out T>(
        public val value: T,
    ) : AvActionResult<T>

    public data class Fault(
        public val fault: ActionResult.Fault,
    ) : AvActionResult<Nothing>
}

// 利用イメージ
val cds = ContentDirectoryClient(controlPoint, contentDirectoryService)
when (
    val result: AvActionResult<BrowseResponse> = cds.browse(
        objectId = "0",
        browseFlag = BrowseFlag.BROWSE_DIRECT_CHILDREN,
        startingIndex = 0,
        requestedCount = 50,
    )
) {
    is AvActionResult.Success -> {
        val items = result.value.didl.objects
    }
    is AvActionResult.Fault -> {
        val error = result.fault.error
    }
}
```

- `LastChange` イベントは `controlPoint.observeEvents(service)` を変換する `Flow` 拡張として提供し、
  内部の XML をパースした型付き変更イベントを流せるようにします。

### 3.3 DIDL-Lite モデルと拡張性

DIDL-Lite には `dc:*`、`upnp:*`、`dlna:*`、`arib:*`、および各家電メーカーの独自名前空間が混在します。
以下の設計により、コアモデルを肥大化させずに実機データを失わない構造とします。

- よく使われる標準プロパティ（`id`、`parentId`、`title`、`upnp:class`、`dc:creator`、`dc:date`、
  `upnp:album`、`upnp:artist`、`upnp:albumArtURI`、`res` 等）は型付きプロパティとして提供する。
- すべての要素・属性（未知の名前空間を含む）を保持する汎用プロパティコレクションを併設し、
  ARIB（`arib:longDescription` 等）やベンダー拡張を後から参照・パースできるようにする。
- DIDL-Lite のシリアライザーは `DeviceHost` 側の MediaServer 実装や、
  `SetAVTransportURI` の `CurrentURIMetaData` 生成の双方で再利用する。

## 4. 実機仕様違反・相互運用性の論点

国内レコーダー・NAS・テレビ等の実機で頻出する仕様違反へ初期設計段階から備えておく必要があります。

- **DIDL-Lite の名前空間宣言欠落・不正文字**: `xmlns:dc` や `xmlns:upnp` が欠落した DIDL-Lite や、
  XML 1.0 禁止文字を含む番組タイトルを寛容にパースする。
- **`LastChange` の二重エスケープ・入れ子 XML**: `LastChange` 状態変数の値自体がエスケープ済み XML
  （`<Event xmlns="urn:schemas-upnp-org:metadata-1-0/AVT/">...`）であり、さらにその内部の
  `AVTransportURIMetaData` が再エスケープされた DIDL-Lite を含む。段階的なパースと
  サイズ上限の適用を行う。
- **時間文字列の揺れ**: `RelTime` / `TrackDuration` / `res@duration` には `H:MM:SS`、
  `H:MM:SS.mmm`、`H:MM:SS.F/S`、`NOT_IMPLEMENTED`、空文字などが混在するため、
  厳格な例外にせず `Duration?` 変換と生文字列の両方を扱えるようにする。
- **`Browse` ページングの差異**: `RequestedCount = 0` の解釈や `TotalMatches` の不整合
  （`0` を返すサーバー等）に対して、呼び出し側が安全に反復取得できる補助設計とする。

## 5. 現行 `:mmupnp-core` への影響評価

現行 `:mmupnp-core` の公開 API と照合した結果、`:mmupnp-av` の実装のために
**`:mmupnp-core` の公開 API を破壊的に変更する必要はありません**。

- **結果型**: `:mmupnp-core` の非ジェネリックな `ActionResult` はそのまま維持し、
  `:mmupnp-av` 側で `AvActionResult<T>` 等の専用型を定義してラップする。
- **XML パーサー／ライターの共有**: 現行 `:mmupnp-core` 内の `XmlParser` / `XmlWriter` は `internal` である。
  `:mmupnp-av` でも同様の寛容な XML 処理が必要になるため、
  1. `:mmupnp-av` 側で DIDL-Lite / `LastChange` 向けの軽量パーサーを独立実装する（`:mmupnp-core` の公開 API を増やさない）
  2. 必要であれば内部共有モジュールを検討する
  の 2 案を比較し、まずは公開 API 面を最小に保つ案 1 を基本とする。
- **SOAP Fault エラーコード**: 現行の `UpnpError(code, description)` は任意のエラーコードを生成できるため、
  AV 固有の 700 番台エラー定数は `:mmupnp-av` 側でそのまま定義できる。

## 6. 段階的な実装ロードマップ（提案）

1. **AV Phase 1（ControlPoint 向け基盤）**:
   - `:mmupnp-av` モジュール追加（`:mmupnp-core` 依存、`BinaryCompatibilityPlugin` /
     `DokkaPlugin` / `DependencyGuardPlugin` 適用）
   - DIDL-Lite モデル・パーサー・シリアライザー、`ProtocolInfo` パーサー、`LastChange` パーサー
   - `ContentDirectoryClient` / `ConnectionManagerClient` / `AvTransportClient` / `RenderingControlClient`
   - [AV の XML 試験データ](../spec/README.md) と実機相当フィクスチャを用いた回帰テスト
2. **AV Phase 2（DeviceHost 向け支援とサンプル連携）**:
   - MediaServer:1 / MediaRenderer:1 の `ServiceDefinition` テンプレートと型付きアクションハンドラ支援
   - `LastChange` 通知の生成・スロットリング（AV 仕様の 200ms 間隔モデレーション）支援
   - サンプルアプリ（メディアブラウザ／簡易レンダラー）での相互運用検証
3. **AV Phase 3（DLNA / ARIB 拡張）**:
   - `DLNA.ORG_PN` / `DLNA.ORG_OP` / `DLNA.ORG_FLAGS` 等の構造化モデル
   - ARIB TR-B14 / TR-B15 番組メタデータ拡張の追加
