// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.routing

import app.SingBoxRouteRuleActionReject
import app.SingBoxRouteRuleActionRoute
import app.SingBoxRouteRuleLogicalModeAnd
import app.SingBoxRouteRuleState
import app.SingBoxRouteRuleTypeLogical

internal fun SingBoxRouteRuleState.hasLegacyRouteModeMatcher(): Boolean =
    if (type == SingBoxRouteRuleTypeLogical) {
        logicalRules.any { it.enabled && it.hasLegacyRouteModeMatcher() }
    } else {
        clashMode.isNotBlank()
    }

internal fun SingBoxRouteRuleState.withoutInactiveFields(): SingBoxRouteRuleState {
    val matchRule = if (type == SingBoxRouteRuleTypeLogical) {
        SingBoxRouteRuleState(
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
        copy(logicalMode = SingBoxRouteRuleLogicalModeAnd, logicalRules = emptyList())
    }
    return matchRule.copy(
        outbound = outbound.takeIf { action == SingBoxRouteRuleActionRoute }.orEmpty(),
        rejectMethod = if (action == SingBoxRouteRuleActionReject) rejectMethod else "default",
        rejectNoDrop = action == SingBoxRouteRuleActionReject && rejectMethod != "drop" && rejectNoDrop,
    )
}
