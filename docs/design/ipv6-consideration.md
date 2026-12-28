# IPv6 デュアルスタック対応検討

本書は、`:mmupnp-core` における将来の IPv6 デュアルスタック対応（UDA 2.0 Annex A）に向けて、
**仕様上の必須要件**、**現行実装の IPv4 依存箇所**、および**将来の設計提案**を区別して整理します。

## 1. 背景と位置づけ

現行の `:mmupnp-core` は [設計・開発方針](../guide/design-policy.md) に基づき、
UDA 1.1（IPv4）を基準として ControlPoint / DeviceHost の全体像を構築しています。
一方で、UDA 2.0 Annex A では IPv6（および IPv4/IPv6 デュアルスタック）が規定されており、
現行実装では将来の拡張に備えて IPv4 固有処理を `internal` パッケージへ隔離しています。

## 2. 仕様上の要件整理（UDA 2.0 Annex A と UDA 1.1 との区別）

本節は [UPnP Device Architecture 2.0（2020-04-17）](../spec/README.md) Annex A および
UDA 1.1 原典に基づく**仕様上の要件**を整理したものです。

### 2.1 IPv4（現行基準）と IPv6（UDA 2.0 Annex A）の比較

| 項目 | IPv4（現行基準: UDA 1.1） | IPv6（仕様要件: UDA 2.0 Annex A） |
| --- | --- | --- |
| SSDP マルチキャストアドレス | `239.255.255.250:1900` | リンクローカル `[FF02::C]:1900`、サイトローカル `[FF05::C]:1900` |
| SSDP `HOST` ヘッダ | `239.255.255.250:1900` | `[FF02::C]:1900` / `[FF05::C]:1900`（角括弧必須） |
| HTTP `Host` / URL リテラル | `192.0.2.10:8080` | `[fe80::1]:8080` / `[fd00::1]:8080`（角括弧必須） |
| ソケットファミリー | `StandardProtocolFamily.INET` | `StandardProtocolFamily.INET6` |
| アドレススコープ | RFC 1918 / リンクローカル `169.254/16` | リンクローカル `fe80::/10`、ULA `fc00::/7`（RFC 4193）、GUA |
| リンクローカルのゾーン ID | 不要 | 送信・接続時に受信インターフェースのスコープ ID（`NetworkInterface`）が必要 |
| IPv6 固有の SSDP ヘッダ（§A.4） | 不要 | `ssdp:alive` / `ssdp:byebye` / `ssdp:update` および `M-SEARCH` 応答に `OPT` と `NLS`（例: `01-NLS`）が必須 |

> **UDA 1.1 共通ヘッダとの区別**: `BOOTID.UPNP.ORG` および `CONFIGID.UPNP.ORG` は
> UDA 1.1 の時点ですでに広告メッセージで必須、`SEARCHPORT.UPNP.ORG` は UDA 1.1 でも任意のヘッダであり、
> IPv6 固有の追加要件ではありません。一方、IPv6 固有要件である `NLS`（§A.4.1）は
> ネットワーク構成変化ごとに変わる 1〜64 文字の文字列（GUID 推奨）が仕様要件であり、
> `BOOTID.UPNP.ORG` と同じ値を使うことは実装簡素化のための許容された選択肢です（必須ではありません）。

### 2.2 UDA 2.0 Annex A の主な必須要件（SHALL / SHALL NOT）

- **デュアルスタック対応（§A.2.2・§A.2.3）**: UDA 2.0 準拠のデバイスおよび ControlPoint は、
  IPv4・IPv6 の双方を実装しデュアルスタック動作に対応する必要がある。デュアルスタック動作中の
  デバイスは、利用可能なすべての非一時（non-temporary）GUA、ULA、リンクローカル、IPv4 アドレスで
  探索・広告を行う（一時アドレス〔RFC 4941〕や 6to4 / Teredo / ISATAP 等の移行アドレスは除外）。
- **リンクローカルスコープの受信必須（§A.2.3 a）**: デバイスおよび ControlPoint は、
  リンクローカルスコープ（`FF02::C`）での受信を**必須（SHALL）**で待ち受ける必要がある。
- **リンクローカルスコープ（`FF02::C`）の送信規則（§A.2.3 a）**: `FF02::C` 宛のマルチキャストメッセージでは、
  送信元アドレスおよび `LOCATION` URL の IP リテラルに**リンクローカルユニキャストアドレスのみ**を使用する（SHALL）。
- **サイトローカルスコープ（`FF05::C`）の送信規則（§A.2.3 f）**: `FF05::C` 宛のマルチキャストメッセージでは、
  送信元アドレスおよび `LOCATION` URL の IP リテラルに**取得済みの ULA または GUA** を使用する（SHALL）。
- **他スコープのマルチキャスト送信禁止（§A.2.3 g）**: Global、Organization-Local、Admin-Local
  スコープのマルチキャストメッセージは送信してはならない（SHALL NOT）。
- **プロトコル間の一貫性と禁止事項（§A.2.4・§A.4.1・§A.4.2・§A.4.6）**:
  - IPv4 と IPv6 の双方で広告するデバイスは同一の `USN` を使用し、同一の DDD / SCPD を返す（SHALL）。
  - デバイス記述の `URLBase` 要素は使用してはならない（SHALL NOT）。
  - IPv6 広告の `LOCATION` ヘッダに IPv4 アドレスを含めてはならない（SHALL NOT）。
  - `ssdp:alive` / `ssdp:byebye` / `ssdp:update` および `M-SEARCH` 応答には `OPT` と `NLS`
    （例: `01-NLS`）ヘッダを含める（SHALL）。`NLS` 値はネットワーク構成の変化時に更新される
    1〜64 文字の文字列とし（SHALL）、実装上の選択として GUID または `BOOTID.UPNP.ORG` と同じ値を
    使用できる。

## 3. 現行 `:mmupnp-core` の IPv4 依存箇所の棚卸し

以下は**現行実装**の確認結果と、IPv6 対応に向けた拡張方針の対応表です。
公開データモデル（`Device`、`Service`、`Action` 等）に `Inet4Address` 依存はなく、
IPv4 依存はすべて `internal` パッケージまたは内部実装クラスに閉じています。

| ファイル（現行実装） | 現行の IPv4 依存内容 | 将来の拡張方針（提案） |
| --- | --- | --- |
| `internal/net/NetworkInterfaces.kt` | `NetworkInterfaceInfo.address: Inet4Address`、`selectIpv4Interfaces()`、`isPrivateIpv4()`、`isSameSubnet()`（32 ビットマスク） | `address: InetAddress`（または `Ipv4` / `Ipv6` の sealed 表現）へ一般化し、128 ビットプレフィックス比較と IPv6 アドレス分類（リンクローカル / ULA / GUA / マルチキャスト / 未指定）を追加する |
| `internal/ssdp/SsdpMessage.kt` | `MULTICAST_ADDRESS_V4 = "239.255.255.250"` 固定の `HOST` ヘッダ生成 | プロトコルファミリーおよびスコープに応じた `HOST` ヘッダ（`[FF02::C]:port` / `[FF05::C]:port`）と、IPv6 広告および `M-SEARCH` 応答用の `OPT` / `NLS` ヘッダを生成できるよう拡張する |
| `internal/ssdp/SsdpInterfaceTransport.kt` | `StandardProtocolFamily.INET`・`IPV4_ANY_ADDRESS`・`MULTICAST_ADDRESS_V4` を固定使用 | `StandardProtocolFamily.INET6`・`::` バインド・`FF02::C`（および ULA / GUA 保有時の `FF05::C`）参加に対応するトランスポートを IPv4 と対称に構成する |
| `internal/net/TargetUrlValidator.kt` | `ValidatedEndpoint.address: Inet4Address`、`resolved.filterIsInstance<Inet4Address>()` | `InetAddress` を保持し、角括弧付き IPv6 リテラル・`Host` ヘッダの角括弧維持・リンクローカル接続時の `Inet6Address` スコープ ID 付与に対応する |
| `internal/gena/GenaCallbackValidator.kt` | `Inet4Address` フィルタおよび RFC 1918 判定 | 購読受付インターフェースと同一アドレスファミリーかつ同一ネットワークセグメント（リンクローカル / ULA / 同一プレフィックス）を検証する |
| `cp/DefaultControlPoint.kt` / `cp/GenaEventManager.kt` | `selectIpv4Interfaces()` 呼び出し、コールバック URL 組み立て（`http://$host:$port/...`） | IPv6 アドレス時は角括弧で囲んだホスト表記（`http://[$host]:$port/...`）を生成する |
| `host/DefaultDeviceHost.kt` | `selectIpv4Interfaces()` 呼び出し、`LOCATION` URL 組み立て | スコープ規則（`FF02::C` はリンクローカル、`FF05::C` は ULA / GUA）に従って URL を組み立て、角括弧を付与しつつリンクローカルのゾーン ID は外部公開 URL へ出力しない |

## 4. 将来の設計上の論点（提案）

### 4.1 リンクローカルアドレス（`fe80::/10`）とゾーン ID

- ネットワーク上に流す URL（`LOCATION`、`CALLBACK`、`SCPDURL` 等）にはゾーン ID（`%25eth0` 等）を
  含めず、IPv6 リテラルのみを角括弧付きで出力する。
- ControlPoint がリンクローカルアドレスへ実際に TCP 接続する際は、SSDP パケットを受信した
  `NetworkInterface` を使って `Inet6Address.getByAddress(null, addr.address, nif)` のように
  スコープ付き `Inet6Address` を構築して接続する。
- 現行の `TargetUrlValidator` はすでに `sourceInterface: NetworkInterfaceInfo?` を受け取る構造のため、
  この引数を利用してスコープ ID を補完できる。

### 4.2 デュアルスタック環境での重複発見とデバイス管理

- 同一デバイスが IPv4 と IPv6 の双方で `ssdp:alive` や `M-SEARCH` 応答を返す場合、
  UDN は同一だが `LOCATION` が複数存在する状態になる。
- 現行の `ControlPoint.devices` は UDN をキーに管理しているため、以下の案から方針を選択する。
  1. **優先アドレス方式**: 同一 UDN に対して単一の `Device` を維持し、到達確認済みの `LOCATION` を採用する
  2. **経路別キャッシュ＋代表投影方式**: 内部ではインターフェース／アドレスファミリー別に有効期限を管理し、
     公開 `devices` には代表 `Device` を投影する（片方が消失してももう一方で継続可能）
- 運用安定性の観点では案 2 を有力候補とする。

### 4.3 `HttpServer` のバインドと `HostedEndpoint`

- 現行の `DeviceHost` は選択された各インターフェースのアドレスへ個別に `ServerSocket` をバインドする構造であり、
  IPv6 アドレス（リンクローカル / ULA / GUA）をそのまま別エンドポイントとして追加できる。
- 公開モデルの `HostedEndpoint.address` は `String` 型のため、ゾーン ID を除いた IPv6 アドレス文字列を
  破壊的変更なしで格納できる。

### 4.4 GENA `CALLBACK` の同一セグメント検証（UDA 2.0 改訂版 §4.1.1）

- IPv4 で実装済みの「購読受付インターフェースと同一ネットワークセグメントのみ許可」の原則を
  IPv6 でも維持する提案とする。
- リンクローカル（`fe80::/10`）で受け付けた購読は同一インターフェースのリンクローカル宛のみ許可し、
  ULA（`fc00::/7`）や GUA では `interfaceAddress.networkPrefixLength` に基づく同一サブネット判定を行う。
- IPv4 受付に対して IPv6 `CALLBACK`（またはその逆）を指定するクロスファミリー配信は、
  セグメント境界の保証が困難なため拒否とする。

## 5. 公開 API への影響と互換性方針（提案）

`:mmupnp-core` には現行実装で `BinaryCompatibilityPlugin` を適用済みであるため、
将来の IPv6 対応では既存の公開 API を破壊せずに追加する方針とする。

- `ControlPointConfig` / `DeviceHostConfig` へアドレスファミリー設定
  （例: `IpProtocol` — `IPV4_ONLY` / `IPV6_ONLY` / `DUAL_STACK`）を追加する場合は、
  既存コンストラクタと `copy()` のオーバーロードを維持してバイナリ互換性を保つ。
- `UrlValidationPolicy.ANY_HTTP` の KDoc は現在「任意の IPv4 アドレス」と記述しているため、
  IPv6 対応時に「任意の IPv4 / IPv6 アドレス」へ更新する。

## 6. 段階的な導入計画（提案）

1. **ステップ 1（内部アドレス抽象化）**: `NetworkInterfaceInfo`、`TargetUrlValidator`、
   `GenaCallbackValidator`、`HttpClient` の `Host` / URL フォーマットを IPv4 / IPv6 共通化する。
   この段階では IPv6 を有効化せず、既存 IPv4 テストの全通過を維持する。
2. **ステップ 2（IPv6 SSDP トランスポートとスコープ対応）**: `SsdpInterfaceTransport` で
   `StandardProtocolFamily.INET6`、`FF02::C`（リンクローカル必須受信・送信）、および
   `FF05::C`（ULA / GUA 送信）に対応し、ループバック（`::1`）およびリンクローカルでの
   単体・結合テストを整備する。
3. **ステップ 3（デュアルスタック統合と実機検証）**: 同一 UDN の複数経路管理、設定 API の公開、
   macOS / Linux / Android 実機・エミュレーターでのデュアルスタック相互運用検証を実施する。
