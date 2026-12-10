// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.selector

import app.AppState
import app.DefaultHurgeUrlTestIdleTimeout
import app.DefaultHurgeUrlTestInterval
import app.DefaultHurgeUrlTestTolerance
import app.DefaultHurgeUrlTestUrl
import app.ManagedOutboundChoice
import app.OutboundGroupState
import app.HurgeSelectorTypeSelector
import app.HurgeSelectorTypeUrlTest
import app.HurgeSelectorState
import app.SupportedHurgeSelectorTypes
import app.nextAvailableSelectorId
import app.selectableManagedOutbounds
import app.selectorRegexMemberTags
import engine.network.HurgeUnsigned16Max
import engine.network.isNonNegativeHurgeDuration
import engine.network.isHurgeDurationNotGreaterThan
import engine.network.hurgeDurationNanosOrNull
import java.net.URI

internal fun selectorTargetChoices(
    state: AppState,
    selectorId: Int = 0,
): List<ManagedOutboundChoice> = selectableManagedOutbounds(
    state = state,
    excludedTag = state.selectors.firstOrNull { selector -> selector.id == selectorId }?.tag.orEmpty(),
    excludedSelectorId = selectorId,
    includeGlobalSelector = false,
).sortedBy(ManagedOutboundChoice::selectorTargetPriority)

internal fun selectorCardMemberCount(memberTags: Iterable<String>): Int = memberTags.count()

internal fun selectorCardMemberCount(
    state: AppState,
    selector: HurgeSelectorState,
): Int {
    if (selector.nodeNameRegex.isNotBlank()) return state.selectorRegexMemberTags(selector).size
    val targets = selectorTargetChoices(state = state, selectorId = selector.id)
    return selectorEffectiveMemberTags(
        state = state,
        memberReferences = selector.outbounds,
        targets = targets,
    ).size
}

internal fun selectorCustomSectionIndexOffset(managedSelectorCount: Int): Int =
    if (managedSelectorCount > 0) managedSelectorCount + 2 else 1

internal fun isSelectorReorderEnabled(
    query: String,
    selectorCount: Int,
): Boolean = query.isBlank() && selectorCount > 1

internal fun selectorDefaultMemberIndex(
    members: List<String>,
    default: String,
): Int = members.indexOf(default).coerceAtLeast(0)

internal fun AppState.withSavedSelector(
    draft: HurgeSelectorState,
): AppState {
    val normalized = validateSelectorDraft(this, draft)
    val original = selectors.firstOrNull { selector -> selector.id == normalized.id }
    val saved = if (original == null) {
        normalized.copy(id = nextAvailableSelectorId())
    } else {
        normalized
    }
    return copy(
        selectors = if (original == null) {
            selectors + saved
        } else {
            selectors.map { selector ->
                if (selector.id == saved.id) saved else selector
            }
        },
        nextSelectorId = if (original == null) {
            maxOf(nextSelectorId, saved.id + 1)
        } else {
            nextSelectorId
        },
    )
}

internal fun validateSelectorDraft(
    state: AppState,
    draft: HurgeSelectorState,
): HurgeSelectorState {
    val type = draft.type.trim().lowercase()
    require(type in SupportedHurgeSelectorTypes) { "Unsupported selector type" }
    val remarks = draft.remarks.trim()
    require(remarks.isNotEmpty()) { "Selector remarks are required" }

    val pattern = draft.nodeNameRegex.trim()
    require(pattern.isEmpty() || selectorTargetRegexOrNull(pattern) != null) { "Invalid node name regex" }
    val normalized: HurgeSelectorState
    val members: List<String>
    if (pattern.isNotEmpty()) {
        val groupIds = state.outboundGroups.mapTo(mutableSetOf(), OutboundGroupState::id)
        normalized = draft.copy(
            outbounds = emptyList(),
            nodeNameRegex = pattern,
            matchOutboundGroupIds = draft.matchOutboundGroupIds?.filter(groupIds::contains)?.distinct(),
        )
        members = state.selectorRegexMemberTags(normalized)
    } else {
        val availableTargets = selectorTargetChoices(state = state, selectorId = draft.id)
        val requestedMembers = draft.outbounds
            .map(String::trim)
            .filter(String::isNotEmpty)
            .toSet()
        val memberReferences = availableTargets
            .map(ManagedOutboundChoice::tag)
            .filter(requestedMembers::contains)
        require(memberReferences.size == requestedMembers.size) {
            "Selector contains an unavailable outbound"
        }
        normalized = draft.copy(outbounds = memberReferences, nodeNameRegex = "", matchOutboundGroupIds = null)
        members = selectorEffectiveMemberTags(
            state = state,
            memberReferences = memberReferences,
            targets = availableTargets,
        )
        require(members.isNotEmpty()) { "Selector requires at least one outbound" }
    }
    return when (type) {
        HurgeSelectorTypeSelector -> {
            val default = draft.default.trim().ifBlank { members.firstOrNull().orEmpty() }
            require(default.isEmpty() || default in members) { "Selector default must be a member" }
            normalized.copy(
                type = type,
                remarks = remarks,
                default = default,
            )
        }
        HurgeSelectorTypeUrlTest -> {
            val url = draft.url.trim().ifBlank { DefaultHurgeUrlTestUrl }
            val interval = effectiveUrlTestDuration(draft.interval, DefaultHurgeUrlTestInterval)
            val idleTimeout = effectiveUrlTestDuration(draft.idleTimeout, DefaultHurgeUrlTestIdleTimeout)
            val fallbackMaxDelay = draft.fallbackMaxDelay.trim()
            require(isValidUrlTestUrl(url)) { "URLTest URL is invalid" }
            require(isValidHurgeDuration(interval)) { "URLTest interval is invalid" }
            require(draft.fallbackEnabled || draft.tolerance in 0..HurgeUnsigned16Max) {
                "URLTest tolerance is invalid"
            }
            require(isValidHurgeDuration(idleTimeout)) { "URLTest idle timeout is invalid" }
            require(isHurgeDurationNotGreaterThan(interval, idleTimeout)) {
                "URLTest interval must not exceed idle timeout"
            }
            require(!draft.fallbackEnabled || fallbackMaxDelay.isEmpty() || isValidHurgeDuration(fallbackMaxDelay)) {
                "URLTest fallback maximum delay is invalid"
            }
            normalized.copy(
                type = type,
                remarks = remarks,
                default = "",
                url = url,
                interval = interval,
                idleTimeout = idleTimeout,
                tolerance = draft.tolerance.takeIf { it in 0..HurgeUnsigned16Max }
                    ?: DefaultHurgeUrlTestTolerance,
                fallbackMaxDelay = fallbackMaxDelay,
            )
        }
        else -> error("Unreachable selector type")
    }
}

internal fun isValidUrlTestUrl(value: String): Boolean {
    val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return false
    if (uri.scheme !in setOf("http", "https")) return false
    if (!uri.host.isNullOrBlank()) return true
    val authority = uri.rawAuthority?.substringAfterLast('@') ?: return false
    if (authority.any(Char::isWhitespace)) return false
    val host = when {
        authority.startsWith('[') -> authority.substringAfter('[').substringBefore(']')
        authority.count { it == ':' } <= 1 -> authority.substringBefore(':')
        else -> ""
    }
    return host.isNotBlank()
}

internal fun isValidHurgeDuration(value: String): Boolean =
    isNonNegativeHurgeDuration(value)

internal fun effectiveUrlTestDuration(value: String, defaultValue: String): String =
    value.trim().takeUnless { duration ->
        duration.isEmpty() || hurgeDurationNanosOrNull(duration)?.signum() == 0
    } ?: defaultValue
