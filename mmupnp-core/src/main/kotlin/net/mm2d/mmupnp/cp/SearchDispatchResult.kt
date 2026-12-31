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

package net.mm2d.mmupnp.cp

/**
 * [ControlPoint.sendSearch] による SSDP `M-SEARCH` パケット送信試行の結果。
 *
 * 集計単位は稼働中の各 IPv4 送信トランスポートに対する送信試行回数である。
 * 単一のネットワークインターフェースが複数の IPv4 アドレスを持つ場合や、
 * 同一インターフェースが複数指定された場合は、それぞれ個別の送信試行として計上される。
 *
 * UDP マルチキャストの性質上、送信成功はローカルソケットに対する送信処理が完了したことのみを表し、
 * ネットワーク上の機器への到達や応答の有無は保証しない。
 *
 * @property attemptedCount 送信を試行した回数
 * @property succeededCount ソケット送信処理に成功した回数
 * @throws IllegalArgumentException [attemptedCount] が負数、または
 * [succeededCount] が `0..attemptedCount` の範囲外の場合
 */
public data class SearchDispatchResult(
    public val attemptedCount: Int,
    public val succeededCount: Int,
) {
    init {
        require(attemptedCount >= 0) {
            "attemptedCount must be non-negative: $attemptedCount"
        }
        require(succeededCount in 0..attemptedCount) {
            "succeededCount ($succeededCount) must be in 0..$attemptedCount"
        }
    }

    /** 送信試行に失敗した回数。 */
    public val failedCount: Int
        get() = attemptedCount - succeededCount

    /** 少なくとも 1 回の送信処理に成功したか。 */
    public val hasSucceeded: Boolean
        get() = succeededCount > 0
}
