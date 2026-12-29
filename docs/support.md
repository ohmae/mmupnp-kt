# 対応範囲

## 1. 動作環境

- **JVM**: Java 11 以上
- **Android**: Android 12（API 31）以上

`:mmupnp-core` は JVM 11 をターゲットにビルドしています。
Android 12 では、最小構成のアプリで依存関係の解決、ビルド、SSDP による機器の探索、
HTTP によるデバイス記述の取得を検証しています。

Android 17（API 37）以降で `targetSdk >= 37` の場合は、
`ACCESS_LOCAL_NETWORK` 権限の許可が必要です。
権限を拒否された場合の処理も含めて、[利用ガイド](./guide/usage.md) を参照してください。

## 2. UDA コア（`:mmupnp-core`）の対応範囲

### 2.1 対象仕様バージョン

- **送信**: UDA 1.1（IPv4）を基準に、UDA 1.0 機器との相互運用性を考慮しています。
  GENA の通知先制限など、UDA 2.0 で明確になった安全上の要件も取り入れています。
- **受信**: UDA 1.0 / 1.1 / 2.0 の機器を対象としています。
  一部の機器が返す仕様に沿わない応答も、安全に処理できる範囲で受け入れます。

各仕様の原典は GitHub の
[UPnP・DLNA・ARIB の仕様索引](https://github.com/ohmae/mmupnp-kt/blob/main/docs/spec/README.md)
を参照してください。

### 2.2 機能一覧

| 領域 | ControlPoint（`net.mm2d.mmupnp.cp`） | DeviceHost（`net.mm2d.mmupnp.host`） | 備考 |
| --- | --- | --- | --- |
| **Discovery（SSDP）** | M-SEARCH 送信、NOTIFY（alive / byebye / update）受信、有効期限管理 | NOTIFY（alive / byebye / update）広告、M-SEARCH 応答 | IPv4 のみ |
| **Description（DDD / SCPD）** | デバイス記述・サービス記述の取得と寛容なパース、埋め込みデバイス対応 | デバイス記述・サービス記述の XML 生成と HTTP 配信 | 不変データモデルで表現 |
| **Control（SOAP）** | アクション呼び出し、戻り値および SOAP Fault の解釈 | SOAP リクエスト受信、ハンドラ実行、応答および SOAP Fault 返却 | Coroutines `suspend` ベース |
| **Eventing（GENA）** | SUBSCRIBE / 更新 / UNSUBSCRIBE、NOTIFY 受信サーバー、SEQ 管理 | SUBSCRIBE / 更新 / UNSUBSCRIBE 受付、購読管理、NOTIFY 配信 | 状態通知は `Flow` 等で提供 |

### 2.3 ネットワーク対応

IPv4 に対応し、複数のネットワークインターフェースを利用できます。
UDA 2.0 Annex A が求める IPv6 デュアルスタック対応は今後の検討項目です。

## 3. 利用上の制約

- **旧版との互換性**: 旧 `ohmae/mmupnp` からパッケージ構成、クラス設計、API が変わりました。
  既存のアプリを移行する際は [移行ガイド](./guide/migration-from-mmupnp.md) を参照してください。
- **通信範囲**: 信頼できる LAN 内で平文 HTTP を使用します。
  UPnP Cloud（UDA 2.0 Annex C）、HTTPS、TLS、Device Protection には対応していません。
- **Android との連携**: `MulticastLock` の取得、`ACCESS_LOCAL_NETWORK` 権限の宣言と取得、
  Android Lifecycle に合わせた起動・停止はアプリ側で行ってください。

## 4. 今後検討する拡張モジュール

次の機能は追加モジュールとして検討しています。

- **UPnP AV**: MediaServer / MediaRenderer、ContentDirectory、ConnectionManager、
  AVTransport、RenderingControl、DIDL-Lite パース／生成
- **DLNA / ARIB 拡張**: `protocolInfo`、`DLNA.ORG_PN`、ARIB TR-B14 / TR-B15 系の番組メタデータ拡張
- **Android 向け補助モジュール**: `MulticastLock` やネットワーク監視などの Android 連携ヘルパー
