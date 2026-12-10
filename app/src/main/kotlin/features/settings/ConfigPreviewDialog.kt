// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.AppState
import app.DefaultAtpdVpnTargetMode
import app.DefaultHonkNativeApiPort
import app.R
import app.toHonkCompileOptions
import data.toPersistedAppState
import engine.honk.config.HonkCompileDiagnostic
import engine.honk.config.HonkCompileResult
import engine.honk.config.HonkDaeCompiler
import features.dashboard.PlainTextCodeEditor
import features.dashboard.HurgeCodeEditorState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ui.components.AsteriskActionButton
import ui.components.AsteriskChipTone
import ui.components.AsteriskCodeCopyButton
import ui.components.AsteriskCodePreviewDialog
import ui.components.AsteriskInfoChip
import ui.components.rememberCodePreviewDocument
import ui.icons.AsteriskIcons as Icons

@Composable
internal fun ConfigPreviewDialog(
    appState: AppState,
    onDismissRequest: () -> Unit,
) {
    var compileResult by remember { mutableStateOf<HonkCompileResult?>(null) }
    var failureMessage by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(appState, attempt) {
        compileResult = null
        failureMessage = null
        try {
            compileResult = withContext(Dispatchers.Default) {
                val resolvedPort = appState.honkNativeApiPort.takeIf { it in 1..65535 }
                    ?: DefaultHonkNativeApiPort
                val enableGoogleVpnMode = appState.atpdVpnAutoMode ||
                    appState.atpdVpnTargetMode.equals(DefaultAtpdVpnTargetMode, ignoreCase = true)
                HonkDaeCompiler.compile(
                    state = appState.toPersistedAppState(),
                    apiPort = resolvedPort,
                    // Redact bearer secret so preview text/copy never leaks credentials.
                    apiSecret = "<redacted>",
                    enableGoogleVpnMode = enableGoogleVpnMode,
                    options = appState.toHonkCompileOptions(),
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            failureMessage = error.message
        }
    }

    val previewContent = compileResult?.daeText
    val diagnostics = compileResult?.diagnostics.orEmpty()
        .filter { it is HonkCompileDiagnostic.Error || it is HonkCompileDiagnostic.Warning }
    val document = rememberCodePreviewDocument(previewContent.orEmpty())
    val editorState = remember(document) {
        document?.let { HurgeCodeEditorState(it, placeCursorAtEnd = false) }
    }
    AsteriskCodePreviewDialog(
        title = stringResource(R.string.settings_config_preview),
        onDismissRequest = onDismissRequest,
        searchAvailable = previewContent != null && editorState != null,
        actions = {
            if (previewContent != null && editorState != null) {
                AsteriskCodeCopyButton(editorState::snapshotText)
            }
        },
        topBarContent = {
            if (diagnostics.isNotEmpty()) {
                CompileDiagnosticsBanner(diagnostics = diagnostics)
            }
        },
    ) { searchState, editorModifier ->
        if (previewContent != null && editorState != null) {
            PlainTextCodeEditor(
                state = editorState,
                modifier = Modifier.fillMaxSize().then(editorModifier),
                readOnly = true,
                searchState = searchState,
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (failureMessage != null) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    ) {
                        Text(stringResource(R.string.settings_config_preview_failed))
                        failureMessage?.takeIf(String::isNotBlank)?.let { detail ->
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        AsteriskActionButton(
                            text = stringResource(R.string.common_retry),
                            icon = Icons.Rounded.Refresh,
                            onClick = { attempt += 1 },
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                } else {
                    CircularProgressIndicator()
                }
            }
        }
    }
}

@Composable
private fun CompileDiagnosticsBanner(
    diagnostics: List<HonkCompileDiagnostic>,
) {
    val errorCount = diagnostics.count { it is HonkCompileDiagnostic.Error }
    val warningCount = diagnostics.count { it is HonkCompileDiagnostic.Warning }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = MaterialTheme.shapes.medium,
        color = if (errorCount > 0) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.tertiaryContainer
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 160.dp)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.settings_config_preview_diagnostics),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (errorCount > 0) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onTertiaryContainer
                    },
                    modifier = Modifier.weight(1f),
                )
                if (errorCount > 0) {
                    AsteriskInfoChip(
                        text = stringResource(R.string.settings_config_preview_errors_count, errorCount),
                        tone = AsteriskChipTone.Error,
                    )
                }
                if (warningCount > 0) {
                    AsteriskInfoChip(
                        text = stringResource(R.string.settings_config_preview_warnings_count, warningCount),
                        tone = AsteriskChipTone.Tertiary,
                    )
                }
            }
            diagnostics.forEach { diagnostic ->
                val prefix = buildString {
                    append(diagnostic.code)
                    diagnostic.sourceTag?.takeIf(String::isNotBlank)?.let { tag ->
                        append(" (")
                        append(tag)
                        append(')')
                    }
                    append(": ")
                }
                Text(
                    text = "$prefix${diagnostic.message}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (diagnostic is HonkCompileDiagnostic.Error) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onTertiaryContainer
                    },
                )
            }
        }
    }
}
