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

package net.mm2d.mmupnp.internal

import java.util.Collections

/**
 * 渡されたリストの防御的コピーを作成し、変更不可な [List] として返す。
 *
 * 呼び出し元が元の可変リストを後から変更しても影響を受けず、
 * 返却されたリストを可変リストへキャストして変更する操作も拒否する。
 */
internal fun <T> List<T>.toImmutableList(): List<T> =
    if (isEmpty()) {
        emptyList()
    } else {
        Collections.unmodifiableList(ArrayList(this))
    }

/**
 * 渡されたマップの防御的コピー（挿入順序保持）を作成し、変更不可な [Map] として返す。
 *
 * 呼び出し元が元の可変マップを後から変更しても影響を受けず、
 * 返却されたマップを可変マップへキャストして変更する操作も拒否する。
 */
internal fun <K, V> Map<K, V>.toImmutableMap(): Map<K, V> =
    if (isEmpty()) {
        emptyMap()
    } else {
        Collections.unmodifiableMap(LinkedHashMap(this))
    }
