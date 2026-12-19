/*
 * Copyright 2026 OHMAE Ryosuke
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package net.mm2d.mmupnp

/**
 * ControlPoint 側が SSDP `LOCATION`・記述内 URL・HTTP リダイレクト先へ接続する際の
 * URL 検証ポリシー。
 */
public enum class UrlValidationPolicy {
    /**
     * `http` スキームかつ、受信元インターフェースの到達範囲またはプライベート／
     * リンクローカルアドレスに属する接続先のみ許可する既定ポリシー。
     */
    LOCAL_NETWORK_ONLY,

    /**
     * `http` スキームであれば任意の IPv4 アドレスへの接続を許可する緩和ポリシー。
     *
     * 特殊な構成の実機との互換目的で明示的に選択する場合に限り使用する。
     */
    ANY_HTTP,
}
