// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.routing

import app.HurgeRouteRuleActionReject
import app.HurgeRouteRuleActionRoute
import app.HurgeRouteRuleLogicalModeAnd
import app.HurgeRouteRuleState
import app.HurgeRouteRuleTypeLogical

internal fun HurgeRouteRuleState.hasLegacyRouteModeMatcher(): Boolean =
    if (type == HurgeRouteRuleTypeLogical) {
        logicalRules.any { it.enabled && it.hasLegacyRouteModeMatcher() }
    } else {
        clashMode.isNotBlank()
    }

internal fun HurgeRouteRuleState.withoutInactiveFields(): HurgeRouteRuleState {
    val matchRule = if (type == HurgeRouteRuleTypeLogical) {
        HurgeRouteRuleState(
            id = id,
            remarks = remarks,
            enabled = enabled,
            type = type,
            logicalMode = logicalMode,
            logicalRules = logicalRules,
            invert = invert,
            action = action,
            outbound = outbound,
            rejectMethod = rejectMethod,
            rejectNoDrop = rejectNoDrop,
        )
    } else {
        copy(logicalMode = HurgeRouteRuleLogicalModeAnd, logicalRules = emptyList())
    }
    return matchRule.copy(
        outbound = outbound.takeIf { action == HurgeRouteRuleActionRoute }.orEmpty(),
        rejectMethod = if (action == HurgeRouteRuleActionReject) rejectMethod else "default",
        rejectNoDrop = action == HurgeRouteRuleActionReject && rejectMethod != "drop" && rejectNoDrop,
    )
}
