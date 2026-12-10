// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.logs

import android.content.Context
import java.io.File

internal fun Context.androidHurgeErrorLog(): CoreLogFile {
    return CoreLogFile(path = androidCoreLogErrorFile().absolutePath, defaultLevel = "error")
}

internal fun Context.androidCoreLogErrorFile(): File {
    return File(androidHurgeLogDirectory(), "error.log")
}

internal fun Context.androidAppLogcatFile(): File {
    return File(androidHurgeLogDirectory(), "logcat.log")
}

private fun Context.androidHurgeLogDirectory(): File {
    return File(filesDir, AndroidHurgeLogDirectoryPath).apply {
        mkdirs()
    }
}

private const val AndroidHurgeLogDirectoryPath = "sing-box/logs"
