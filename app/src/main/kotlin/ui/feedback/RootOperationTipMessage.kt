// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package ui.feedback

import android.content.Context
import app.R
import features.settings.locale.localizedFromSavedLanguage

internal fun Throwable.rootOperationTipMessageOrNull(context: Context): String? {
    val detail = message.orEmpty()
    return if (detail.contains("Root access is required", ignoreCase = true)) {
        context.applicationContext.localizedFromSavedLanguage()
            .getString(R.string.settings_root_required)
    } else {
        null
    }
}
