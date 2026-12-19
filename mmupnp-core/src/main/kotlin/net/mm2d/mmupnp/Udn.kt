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

import java.util.UUID

/**
 * UPnP の UDN（Unique Device Name）に関するユーティリティ。
 */
public object Udn {
    /**
     * ランダムな UUID ベースの UDN（`uuid:...`）を生成する。
     */
    public fun random(): String =
        "uuid:${UUID.randomUUID()}"
}
