// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.network

import app.ManagedDirectOutboundTag
import app.ManagedGlobalSelectorTag
import app.ManagedLocalInboundTag
import app.ManagedRootInboundTag
import app.ManagedTunInboundTag
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

internal const val APP_GLOBAL_SELECTOR = ManagedGlobalSelectorTag
internal const val APP_LOCAL_INBOUND = ManagedLocalInboundTag
internal const val APP_TUN_INBOUND = ManagedTunInboundTag
internal const val APP_DIRECT_OUTBOUND = ManagedDirectOutboundTag
internal const val APP_ROOT_INBOUND = ManagedRootInboundTag

internal val SingBoxJson = Json {
    ignoreUnknownKeys = false
    isLenient = false
    explicitNulls = false
    prettyPrint = true
    prettyPrintIndent = "  "
}

internal val SingBoxImportJson = Json(SingBoxJson) {
    allowComments = true
}

internal fun parseSingBoxJson(content: String): JsonObject {
    if (content.isBlank()) {
        error("Configuration JSON is empty")
    }
    return SingBoxImportJson.parseToJsonElement(content) as? JsonObject
        ?: error("Configuration root must be a JSON object")
}

internal fun encodeSingBoxJson(root: JsonObject): String =
    SingBoxJson.encodeToString(JsonElement.serializer(), root).trimEnd('\r', '\n') + "\n"

internal fun JsonObject.updated(
    name: String,
    value: JsonElement?,
): JsonObject = JsonObject(
    buildMap {
        putAll(this@updated)
        if (value == null) {
            remove(name)
        } else {
            put(name, value)
        }
    },
)

internal fun jsonPointerToken(value: String): String =
    value.replace("~", "~0").replace("/", "~1")
