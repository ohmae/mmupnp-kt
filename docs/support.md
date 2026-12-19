# 対応範囲

本書は、`mmupnp-kt` が対象とするプロトコル、機能、動作環境、およびスコープ外事項の骨子をまとめる。
仕様原典の索引は [UPnP・DLNA・ARIBの仕様索引](spec/README.md) を参照する。

## 1. ターゲット動作環境

- **JVM**: Java 11 以上
- **Android**: Android 12（API 31）以上

`:mmupnp-core` は JVM 11 ターゲットでビルドするが、Android ランタイムでの互換性も
別途検証対象とし、Phase 1 から以下を分けて確認する。

- **API 31 環境**: 最小 Android アプリで依存解決・ビルド・SSDP 発見および HTTP 記述取得を確認する。
- **API 37 以降の端末（`targetSdk >= 37`）**: `ACCESS_LOCAL_NETWORK` 権限の許可時・拒否時の挙動を確認する。

## 2. UDA コア（`:mmupnp-core`）の対応範囲

### 2.1 対象仕様バージョン

- **出力（送信）**: 初期フェーズでは **UDA 1.1（IPv4）を基準** とし、UDA 1.0 機器との相互運用性を
  保ちつつ、UDA 2.0 改訂版で明確化された安全性・運用上の改善点（§4.1.1 の GENA 通知先制限等）も
  必要に応じて取り入れる。
- **入力（受信）**: UDA 1.0 / 1.1 / 2.0 の機器および実在機器の既知の仕様違反へ、
  安全性を損なわない範囲で可能な限り寛容に対応する。
- **初期未対応項目**: UDA 2.0 Annex A で必須とされる IPv6 デュアルスタック対応は、
  初期フェーズでは未対応とし、後続フェーズで対応を検討する。

### 2.2 機能一覧

| 領域 | ControlPoint（`net.mm2d.mmupnp.cp`） | DeviceHost（`net.mm2d.mmupnp.host`） | 備考 |
| --- | --- | --- | --- |
| **Discovery（SSDP）** | M-SEARCH 送信、NOTIFY（alive / byebye / update）受信、有効期限管理 | NOTIFY（alive / byebye / update）広告、M-SEARCH 応答 | 初期は IPv4 優先 |
| **Description（DDD / SCPD）** | デバイス記述・サービス記述の取得と寛容なパース、埋め込みデバイス対応 | デバイス記述・サービス記述の XML 生成と HTTP 配信 | 不変データモデルで表現 |
| **Control（SOAP）** | アクション呼び出し、戻り値および SOAP Fault の解釈 | SOAP リクエスト受信、ハンドラ実行、応答および SOAP Fault 返却 | Coroutines `suspend` ベース |
| **Eventing（GENA）** | SUBSCRIBE / 更新 / UNSUBSCRIBE、NOTIFY 受信サーバー、SEQ 管理 | SUBSCRIBE / 更新 / UNSUBSCRIBE 受付、購読管理、NOTIFY 配信 | 状態通知は `Flow` 等で提供 |

### 2.3 ネットワーク対応

| 項目 | 初期フェーズ | 後続フェーズ |
| --- | --- | --- |
| **IPv4** | 対応（優先実装） | 継続サポート |
| **IPv6** | 拡張しやすい抽象設計のみ確保 | デュアルスタック対応を検討 |
| **マルチホーム（複数 NIC）** | 対応 | 継続サポート |

## 3. スコープ外

以下は本プロジェクト（特に `:mmupnp-core`）のスコープ外とする。

- **旧 `ohmae/mmupnp` との互換性**: パッケージ構成・クラス設計・API ともに非互換とする。
- **UPnP Cloud（UDA 2.0 Annex C）**: LAN 外・インターネット越しの通信は扱わない。
- **HTTPS / TLS / Device Protection**: LAN 内の平文 HTTP 通信を対象とし、TLS ベースの拡張は対象外とする。
- **Android 固有のシステム制御**: `MulticastLock` 取得、`ACCESS_LOCAL_NETWORK` 権限の宣言・取得
  （Android 17 ターゲット時）、および Android Lifecycle 連携は `:mmupnp-core` に含めず、
  利用側または将来の Android 専用モジュールで扱う。

## 4. 将来検討する拡張モジュール

`:mmupnp-core`（UDA コア）の完成・安定後に、以下の追加モジュールを検討する。

- **UPnP AV**: MediaServer / MediaRenderer、ContentDirectory、ConnectionManager、
  AVTransport、RenderingControl、DIDL-Lite パース／生成
- **DLNA / ARIB 拡張**: `protocolInfo`、`DLNA.ORG_PN`、ARIB TR-B14 / TR-B15 系の番組メタデータ拡張
- **Android 向け補助モジュール**: `MulticastLock` やネットワーク監視などの Android 連携ヘルパー
