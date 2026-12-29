# mmupnp-kt

JVM と Android で UPnP 機器を操作したり、アプリを UPnP デバイスとして公開したりできる
Kotlin ライブラリです。機器の一覧や状態の変化を Kotlin Coroutines の `Flow` で受け取れます。

## サンプルで探索を試す

JDK 25 でリポジトリをビルドできる環境を用意し、信頼できる LAN に接続します。
リポジトリのルートで、2 つのターミナルからそれぞれ実行してください。

デバイスを公開する側で次のコマンドを実行し、起動した画面で「Start」を押します。

```sh
./gradlew :sample-device:run
```

もう一方でブラウザを起動し、「Start」を押すと、探索結果にデバイスが表示されます。

```sh
./gradlew :sample-browser:run
```

## アプリに組み込む

[利用ガイド](./guide/usage.md) で Gradle の設定と Android の権限を確認できます。
クラスや関数の詳細は <a href="./api/" target="_self">API リファレンス</a> で確認できます。

| やりたいこと | 使用するクラス |
| --- | --- |
| LAN 内の機器を探索し、操作やイベント購読を行う | `ControlPoint` |
| デバイスを公開し、操作に応答して状態変化を通知する | `DeviceHost` |

対応する仕様や制約は [対応範囲](./support.md)、
旧版の API との対応は [移行ガイド](./guide/migration-from-mmupnp.md) を参照してください。
