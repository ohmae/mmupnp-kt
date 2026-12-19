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
 * UPnP デバイス記述に含まれるアイコン情報の不変モデル。
 *
 * @property mimeType MIME タイプ（例: `image/png`）
 * @property width 幅（ピクセル）
 * @property height 高さ（ピクセル）
 * @property depth 色深度（ビット）
 * @property url アイコン URL（解決済み絶対 URL または元の相対 URL）
 */
public data class Icon(
    public val mimeType: String,
    public val width: Int,
    public val height: Int,
    public val depth: Int,
    public val url: String,
)
