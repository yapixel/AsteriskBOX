// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.atpd

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

object AtpdStatusParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        coerceInputValues = true
    }

    fun parseJson(raw: String): Result<AtpdRuntimeStatus> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Empty atpd status JSON"))
        }
        return runCatching {
            val element = json.parseToJsonElement(trimmed)
            val obj = element as? JsonObject
                ?: throw IllegalArgumentException("Expected JSON object for atpd status")
            if ("daemon_running" !in obj) {
                throw IllegalArgumentException("Missing required field 'daemon_running' in atpd status")
            }
            json.decodeFromJsonElement<AtpdRuntimeStatus>(obj)
        }
    }
}
