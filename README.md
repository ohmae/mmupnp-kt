<img src="artwork/icon.svg" alt="mmupnp-kt" width="128" height="128" />

# mmupnp-kt

Kotlin Coroutines / `Flow` を前提にゼロベースで設計した JVM / Android 向け UPnP ライブラリです。
ControlPoint（探索・記述取得・SOAP 制御・GENA 購読）と
DeviceHost（広告・記述配信・SOAP 応答・GENA 通知）の双方を `:mmupnp-core` で提供します。

## 特長

- **Coroutines / `Flow` ネイティブ**: `suspend` 関数と `StateFlow` / `SharedFlow` / `Flow` による構造化並行性設計
- **不変データモデル**: `Device` / `Service` / `Action` / `StateVariable` は通信状態を持たず、
  UI 状態管理へそのまま安全に利用可能
- **依存関係**: `:mmupnp-core` が直接依存するのは Kotlin 標準ライブラリと `kotlinx-coroutines-core` のみ
- **実機互換性と安全境界**: 仕様準拠の出力と実機仕様違反への寛容な入力、URL 検証（SSRF / DNS リバインディング対策）を両立

## 動作環境

- **JVM**: Java 11 以上
- **Android**: Android 12（API 31）以上

通信には IPv4 と平文 HTTP を使用します。信頼できる LAN 内で利用してください。

## 0 系のバージョンと互換性

### 0.0.x

作者による検証段階のため、第三者の利用は推奨しません。
パッチバージョンの更新でも、ソース互換性・バイナリ互換性のいずれも保証しません。
必要に応じて破壊的変更を行い、互換性を保つためだけの実装は原則として残しません。

### 0.1.0〜

同じマイナーバージョン内の更新では、ソース互換性を保証します。
`@Deprecated` を付けた公開 API は、原則として次のマイナーバージョンで削除します。

パッチバージョンの更新でもバイナリ互換性は保証しません。
更新時には、このライブラリを使うコードを再コンパイルしてください。
他のライブラリを通じてアプリが mmupnp-kt に推移的に依存する構成は推奨しません。

## 導入

Maven Central から `:mmupnp-core` を追加します。

```kotlin
dependencies {
    implementation("net.mm2d.mmupnp:mmupnp-core:0.0.2")
}
```

Android で利用する場合は、マニフェスト権限や `WifiManager.MulticastLock` の設定が必要です。
詳細は [利用ガイド](docs/guide/usage.md) を参照してください。

## ソースから試す

ビルドには JDK 25 を使用します。リポジトリのルートで次のコマンドを実行すると、
コアライブラリの検証とビルドができます。

```sh
./gradlew :mmupnp-core:check :mmupnp-core:assemble
```

デスクトップサンプルを試すには、別々のターミナルで次のコマンドを実行します。

```sh
./gradlew :sample-device:run
./gradlew :sample-browser:run
```

デバイス側で「Start」を押してから、ブラウザ側で「Start」を押すと探索が始まります。

## モジュール構成

| モジュール | 役割 |
| --- | --- |
| `:mmupnp-core` | UDA コアライブラリ（`net.mm2d.mmupnp:mmupnp-core`） |
| `:sample-browser` | `ControlPoint` を用いた UPnP ブラウザ参考実装（Compose Desktop） |
| `:sample-device` | `DeviceHost` を用いた UPnP デバイス参考実装（Compose Desktop） |
| `:verification:android` | Android 12 / 17 ランタイム・権限検証用最小アプリおよび計装テスト |
| `:verification:lan-responder` | 外部 LAN 疎通・権限検証用の応答相手ハーネス |

## ライブラリを利用する方へ

[ドキュメントサイト](https://ohmae.github.io/mmupnp-kt/)

- [利用ガイド](docs/guide/usage.md)
- [旧版（ohmae/mmupnp）からの移行ガイド](docs/guide/migration-from-mmupnp.md)
- [対応範囲](docs/guide/support.md)
- [API リファレンス](https://ohmae.github.io/mmupnp-kt/api/)

## ライブラリを開発する方へ

- [コードスタイル](docs/design/code-style.md)
- [設計・開発方針](docs/design/design-policy.md)
- [IPv6 デュアルスタック対応検討](docs/design/ipv6-consideration.md)
- [別モジュールでの UPnP AV 検討](docs/design/upnp-av-consideration.md)
- [UPnP・DLNA・ARIB の仕様索引](docs/spec/README.md)

### API リファレンス（Dokka）

API リファレンスは `main` への push ごとに更新されます。
ローカルで生成する場合は以下を実行してください。

```sh
./gradlew dokkaGeneratePublicationHtml
```

生成先: `build/dokka/html/index.html`

## 開発方針

AIが主体となって開発を行います。

## 作者

大前 良介 (OHMAE Ryosuke)

## ライセンス

[Apache-2.0 license](LICENSE)

```
Copyright 2026 OHMAE Ryosuke

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
```
