// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package ui.components

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import app.LocalAppServices
import app.R
import kotlinx.coroutines.launch
import ui.clipboard.setPlainText

@Composable
internal fun AsteriskValueRow(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    titleMinWidth: Dp = 96.dp,
    valueMaxLines: Int = 2,
    monospace: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val valueText: @Composable () -> Unit = {
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            fontFamily = if (monospace) FontFamily.Monospace else null,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = valueMaxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
    val rowContent: @Composable (Modifier) -> Unit = { flowModifier ->
        FlowRow(
            modifier = flowModifier.heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            Text(
                text = title,
                modifier = Modifier.widthIn(min = titleMinWidth).padding(top = 10.dp, end = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (trailing == null) {
                CopyableValue(value, inset = 10.dp, content = valueText)
            } else {
                Box(Modifier.padding(vertical = 10.dp)) { valueText() }
            }
        }
    }
    if (trailing == null) {
        rowContent(modifier.fillMaxWidth())
    } else {
        Row(
            modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            rowContent(Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

@Composable
internal fun CopyableValue(value: String, inset: Dp, content: @Composable () -> Unit) {
    if (value.isBlank() || value == "—") {
        Box(Modifier.padding(vertical = inset)) { content() }
        return
    }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val notifier = LocalAppServices.current.tipNotifier
    val copied = stringResource(R.string.common_copied)
    val copyLabel = stringResource(R.string.monitor_copy_value)
    Box(
        Modifier
            .layout { measurable, constraints ->
                val extra = inset.roundToPx()
                val child = measurable.measure(constraints.offset(horizontal = 2 * extra))
                layout(child.width - 2 * extra, child.height) { child.place(-extra, 0) }
            }
            .clip(MaterialTheme.shapes.extraSmall)
            .clickable(onClickLabel = copyLabel) {
                scope.launch {
                    clipboard.setPlainText(value)
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) notifier.show(copied)
                }
            }
            .padding(inset),
    ) {
        SelectionContainer(content = content)
    }
}
