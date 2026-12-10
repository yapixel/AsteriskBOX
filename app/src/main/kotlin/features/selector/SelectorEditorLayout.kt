// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.selector

import app.HurgeSelectorTypeSelector
import app.HurgeSelectorTypeUrlTest
import app.SupportedHurgeSelectorTypes

internal sealed interface SelectorEditorSection {
    data object Remarks : SelectorEditorSection

    data object Type : SelectorEditorSection

    data class ConnectionOptions(
        val showUrlTestSettings: Boolean,
        val showTolerance: Boolean,
        val showFallbackMaxDelay: Boolean,
    ) : SelectorEditorSection

    data class MemberHeader(
        val showDefaultOutbound: Boolean,
    ) : SelectorEditorSection

    data object MemberContent : SelectorEditorSection
}

internal fun selectorEditorSections(
    type: String,
    fallbackEnabled: Boolean,
): List<SelectorEditorSection> {
    require(type in SupportedHurgeSelectorTypes) { "Unsupported selector type" }
    return listOf(
        SelectorEditorSection.Remarks,
        SelectorEditorSection.Type,
        SelectorEditorSection.ConnectionOptions(
            showUrlTestSettings = type == HurgeSelectorTypeUrlTest,
            showTolerance = type == HurgeSelectorTypeUrlTest && !fallbackEnabled,
            showFallbackMaxDelay = type == HurgeSelectorTypeUrlTest && fallbackEnabled,
        ),
        SelectorEditorSection.MemberHeader(
            showDefaultOutbound = type == HurgeSelectorTypeSelector,
        ),
        SelectorEditorSection.MemberContent,
    )
}

internal fun selectorDefaultOptionTags(members: List<String>): List<String?> =
    members.ifEmpty { listOf(null) }
