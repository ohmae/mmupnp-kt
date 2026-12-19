# UPnP・DLNA・ARIBの仕様索引

UPnPの原典は [OCFのUPnP仕様一覧][ocf] から参照できます。mmupnp-ktの対応範囲は
[対応範囲](../support.md)、実装・試験との対応は
[UDA要件対応表](../reference/uda-requirements.md)と
[AV要件対応表](../reference/upnp-av-requirements.md)を参照してください。
用語や略称は[UPnP・DLNA用語集](../reference/glossary.md)で確認できます。

## UDA

| 版 | 公式PDF | ローカルでのファイル名 |
| --- | --- | --- |
| 1.0（2008-04-24） | [UPnP Forum][uda10] | `UPnP-arch-DeviceArchitecture-v1.0-20080424.pdf` |
| 1.0（2008-10-15） | [UPnP Forum][uda10-october] | `UPnP-arch-DeviceArchitecture-v1.0-20081015.pdf` |
| 1.1（2008-10-15） | [OCF][uda11] | `UPnP-arch-DeviceArchitecture-v1.1.pdf` |
| 2.0（2015-02-20） | [OCF][uda20] | `UPnP-arch-DeviceArchitecture-v2.0-20150220.pdf` |
| 2.0（2020-04-17） | [OCF][uda20-revision] | `UPnP-arch-DeviceArchitecture-v2.0-20200417.pdf` |

以下の節番号は [UDA 2.0の2015年版][uda20] に基づきます。
[2020年版][uda20-revision]は §4.1.1 に通知先URLの条件を追記した改訂版です。
旧版を参照するときは [OCFのアーカイブ][uda-archive] も確認できます。

| 主題 | 節 |
| --- | --- |
| アドレッシング | §0 |
| SSDPの形式、広告、検索 | §§1.1–1.3 |
| HTTP・XML共通規則 | §§2.1–2.2、§2.7 |
| DDD・SCPD、データ型、記述取得 | §§2.3–2.5、§2.11、Annex B |
| SOAP制御 | §3 |
| GENA購読・通知 | §§4.1–4.3 |
| IPv6、Cloud | Annex A、Annex C |

## AV

[OCFのMediaServer:1・MediaRenderer:1一覧][ocf-av]から、本文（2002-06-25）と
Control Point Requirements の Annex A（2010-10-06）を取得できます。
以下のPDFはリンク先URLの末尾のファイル名で保存します。

| 文書 | 主な参照箇所 | CP要件 |
| --- | --- | --- |
| [AV Architecture:1][av-architecture] | §§4–7（機器の役割、再生、転送） | — |
| [MediaServer:1][mediaserver] | §§2–3（サービス構成、デバイス記述） | — |
| [MediaRenderer:1][mediarenderer] | §§2–3（サービス構成、デバイス記述） | — |
| [ContentDirectory:1][contentdirectory] | §§2.4–2.8、§§5–7（Browse、DIDL-Lite） | [Annex A][contentdirectory-cp] |
| [ConnectionManager:1][connectionmanager] | §§2.2–2.5、§5（接続管理、`protocolInfo`） | [Annex A][connectionmanager-cp] |
| [AVTransport:1][avtransport] | §§2.2–2.5、§5（再生制御、LastChange） | [Annex A][avtransport-cp] |
| [RenderingControl:1][renderingcontrol] | §§2.2–2.4、§5（音量、LastChange） | [Annex A][renderingcontrol-cp] |

[AVのXML試験データ][av-test-files]も参照できます。ZIPには複数の版が入っています。

## DLNA

DLNA Interoperability Guidelines（2016年6月版）の入手は、[SpireSparkの案内][dlna-guidelines]から問い合わせます。
IEC版の本文はIEC Webstoreで購入できます。

| 調べたいこと | 参照先 |
| --- | --- |
| 機器の役割、発見・制御、HTTP配信 | [IEC 62481-1-1:2017][dlna-architecture] |
| メディア形式とプロファイル（`DLNA.ORG_PN`） | [IEC 62481-2:2017][dlna-media-formats] |
| リンク保護 | [IEC 62481-3:2017][dlna-link-protection] |
| DLNA 4.0の概要 | [DLNA 4.0 White Paper][dlna-white-paper]（`DLNA-4-0-White-Paper.pdf`） |

## ARIB

放送・録画機器が返すDIDL-Liteの拡張（`arib:longDescription`など）は、次のIPインタフェースの運用規定を参照します。
日本語版の入手条件と版は各資料の案内で確認できます。

| 文書 | 入手案内 | 英語版PDFの参照箇所 | ローカルでのファイル名 |
| --- | --- | --- | --- |
| TR-B14（地上デジタル放送） | [ARIBの入手案内][arib-trb14] | [6.7-E1 第5分冊][arib-trb14-pdf] §8.3（PDFの197–198、203ページ） | `ARIB-TR-B14-6.7-E1-fascicle-5.pdf` |
| TR-B15（BS／広帯域CS） | [ARIBの入手案内][arib-trb15] | [4.6-E1 第4分冊][arib-trb15-pdf] §8.1（PDFの114、120ページ） | `ARIB-TR-B15-4.6-E1-fascicle-4.pdf` |

放送信号側の番組情報や記述子は [STD-B10][arib-stdb10]、映像・音声の符号化や多重化は
[STD-B32][arib-stdb32] を参照します。

## ローカル資料の準備

PDFと必要な公式XMLのZIPを `docs/spec/local/originals/` に保存します。XMLを読むときは同じ場所に展開します。
PDFから抽出したUTF-8テキストは `docs/spec/local/text/` に置きます。
`docs/spec/local/` 配下はGitの管理対象から除外しています。

リポジトリのルートで次を実行すると、保存先を作成し、例としてUDA 2.0の2015年版を取得できます。
ほかのPDFは上の索引から同じ場所に保存します。表紙の日付で版を確認してください。

```sh
mkdir -p docs/spec/local/originals docs/spec/local/text
curl -L --fail --show-error \
  --output docs/spec/local/originals/UPnP-arch-DeviceArchitecture-v2.0-20150220.pdf \
  https://openconnectivity.org/wp-content/uploads/2015/11/UPnP-arch-DeviceArchitecture.pdf
```

`pdfminer.six` が入ったPython環境で次を実行すると、各PDFと同名の `.txt` を生成します。
抽出結果にはページ区切りが残ります。表や図を照合するときはPDFを開いてください。

```sh
python3 - <<'PY'
from pathlib import Path
from pdfminer.high_level import extract_text

root = Path("docs/spec/local")
for pdf in sorted((root / "originals").glob("*.pdf")):
    output = root / "text" / f"{pdf.stem}.txt"
    output.write_text(extract_text(pdf), encoding="utf-8")
PY
rg --no-ignore -n 'BOOTID' docs/spec/local/text
```

[ocf]: https://openconnectivity.org/developer/specifications/upnp-resources/upnp/
[ocf-av]: https://openconnectivity.org/developer/specifications/upnp-resources/upnp/mediaserver1-and-mediarenderer1/
[uda-archive]: https://openconnectivity.org/developer/specifications/upnp-resources/upnp/archive-of-previously-published-upnp-device-architectures/
[uda10]: https://upnp.org/specs/arch/UPnP-arch-DeviceArchitecture-v1.0-20080424.pdf
[uda10-october]: https://upnp.org/specs/arch/UPnP-arch-DeviceArchitecture-v1.0.pdf
[uda11]: https://openconnectivity.org/upnp-specs/UPnP-arch-DeviceArchitecture-v1.1.pdf
[uda20]: https://openconnectivity.org/wp-content/uploads/2015/11/UPnP-arch-DeviceArchitecture.pdf
[uda20-revision]: https://openconnectivity.org/upnp-specs/UPnP-arch-DeviceArchitecture-v2.0-20200417.pdf
[av-architecture]: https://upnp.org/specs/av/UPnP-av-AVArchitecture-v1-20020625.pdf
[mediaserver]: https://upnp.org/specs/av/UPnP-av-MediaServer-v1-Device.pdf
[mediarenderer]: https://upnp.org/specs/av/UPnP-av-MediaRenderer-v1-Device.pdf
[contentdirectory]: https://upnp.org/specs/av/UPnP-av-ContentDirectory-v1-Service.pdf
[connectionmanager]: https://upnp.org/specs/av/UPnP-av-ConnectionManager-v1-Service.pdf
[avtransport]: https://upnp.org/specs/av/UPnP-av-AVTransport-v1-Service.pdf
[renderingcontrol]: https://upnp.org/specs/av/UPnP-av-RenderingControl-v1-Service.pdf
[contentdirectory-cp]: https://upnp.org/specs/av/UPnP-av-ContentDirectory-v1-Service-AnnexA-20101006.pdf
[connectionmanager-cp]: https://upnp.org/specs/av/UPnP-av-ConnectionManager-v1-Service-AnnexA-20101006.pdf
[avtransport-cp]: https://upnp.org/specs/av/UPnP-av-AVTransport-v1-Service-AnnexA-20101006.pdf
[renderingcontrol-cp]: https://upnp.org/specs/av/UPnP-av-RenderingControl-v1-Service-AnnexA-20101006.pdf
[av-test-files]: https://upnp.org/specs/av/UPnP-av-TestFiles-20070927.zip
[dlna-guidelines]: https://spirespark.com/dlna/guidelines
[dlna-architecture]: https://webstore.iec.ch/en/publication/32437
[dlna-media-formats]: https://webstore.iec.ch/en/publication/28036
[dlna-link-protection]: https://webstore.iec.ch/en/publication/31411
[dlna-white-paper]: https://www.dlna.org/s/DLNA-4-0-White-Paper.pdf
[arib-trb14]: https://www.arib.or.jp/kikaku/kikaku_hoso/tr-b14.html
[arib-trb14-pdf]: https://www.arib.or.jp/english/html/overview/doc/8-TR-B14v6_7-1p5-E1.pdf
[arib-trb15]: https://www.arib.or.jp/kikaku/kikaku_hoso/tr-b15.html
[arib-trb15-pdf]: https://www.arib.or.jp/english/html/overview/doc/8-TR-B15v4_6-1p4-E1.pdf
[arib-stdb10]: https://www.arib.or.jp/kikaku/kikaku_hoso/std-b10.html
[arib-stdb32]: https://www.arib.or.jp/kikaku/kikaku_hoso/std-b32.html
