// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package data

import app.HurgeDnsRuleActions
import app.HurgeDnsRuleLogicalModeAnd
import app.HurgeDnsRuleLogicalModeOr
import app.HurgeDnsRuleMatchers
import app.HurgeDnsRuleState
import app.HurgeDnsRuleTypeDefault
import app.HurgeDnsRuleTypeLogical
import app.HurgeDnsServerState
import app.HurgeRouteRuleState
import features.logs.AndroidAppLogger
import kotlinx.serialization.json.Json

private val appStateJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

internal object StringListJson {
    fun encode(values: List<String>): String {
        return appStateJson.encodeToString(values)
    }

    fun decode(payload: String): List<String> {
        return runCatching {
            appStateJson.decodeFromString<List<String>>(payload)
        }.onFailure { error ->
            AndroidAppLogger.warn(LogTag, "Failed to decode persisted string list", error)
        }.getOrDefault(emptyList())
    }

    private const val LogTag = "AppStateJson"
}

internal object StringMapJson {
    fun encode(values: Map<String, String>): String {
        return appStateJson.encodeToString(values)
    }

    fun decode(payload: String): Map<String, String> {
        return runCatching {
            appStateJson.decodeFromString<Map<String, String>>(payload)
        }.onFailure { error ->
            AndroidAppLogger.warn(LogTag, "Failed to decode persisted string map", error)
        }.getOrDefault(emptyMap())
    }

    private const val LogTag = "AppStateJson"
}

internal object IntListJson {
    fun encode(values: List<Int>): String = appStateJson.encodeToString(values)

    fun decode(payload: String): List<Int> =
        runCatching {
            appStateJson.decodeFromString<List<Int>>(payload)
        }.onFailure { error ->
            AndroidAppLogger.warn("AppStateJson", "Failed to decode persisted integer list", error)
        }.getOrDefault(emptyList())
}

internal object HurgeDnsServerJson {
    fun encode(value: HurgeDnsServerState): String = appStateJson.encodeToString(value)

    fun decode(payload: String): HurgeDnsServerState =
        appStateJson.decodeFromString(payload)
}

private fun HurgeDnsRuleState.isValidPersistedDnsRule(): Boolean =
    id > 0 &&
        type in setOf(HurgeDnsRuleTypeDefault, HurgeDnsRuleTypeLogical) &&
        logicalMode in setOf(HurgeDnsRuleLogicalModeAnd, HurgeDnsRuleLogicalModeOr) &&
        matches.all { match -> match.field in HurgeDnsRuleMatchers } &&
        action in HurgeDnsRuleActions &&
        logicalRules.map(HurgeDnsRuleState::id).distinct().size == logicalRules.size &&
        logicalRules.all(HurgeDnsRuleState::isValidPersistedDnsRule)

internal object HurgeDnsRuleJson {
    fun encode(value: HurgeDnsRuleState): String = appStateJson.encodeToString(value)

    fun decode(payload: String): HurgeDnsRuleState {
        val decoded = appStateJson.decodeFromString<HurgeDnsRuleState>(payload)
        require(decoded.isValidPersistedDnsRule()) { "Invalid persisted DNS rule" }
        return decoded
    }
}

internal object HurgeRouteRuleJson {
    fun encode(value: HurgeRouteRuleState): String = appStateJson.encodeToString(value)

    fun decode(payload: String): HurgeRouteRuleState =
        appStateJson.decodeFromString(payload)
}
