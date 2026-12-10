// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.LocalAppServices
import app.LocalIsWideScreen
import app.R
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import system.ANDROID_APP_ICON_SIZE_DP
import system.ANDROID_PACKAGE_SCOPE_ALL
import system.ANDROID_PACKAGE_SCOPE_USER
import system.AndroidPackageProvider
import system.InstalledPackageInfo
import system.ProxyAppIconRequest
import system.toAndroidUserId
import ui.icons.AsteriskIcons as Icons
import ui.text.formatTemplate
import ui.theme.AsteriskMotion
import ui.theme.AsteriskShapeTokens
import utils.toTrimmedNonEmptyDistinctList

@Immutable
internal data class AppPackageEntry(
    val packageName: String,
    val appLabel: String? = null,
    val userId: Int? = null,
    val uid: Int? = null,
    val system: Boolean = false,
)

internal val AppPackageEntry.name: String
    get() = appLabel?.ifBlank { packageName } ?: packageName

internal suspend fun AndroidPackageProvider.loadProxyAppListPackages(
    showSystemApps: Boolean,
    currentUserOnly: Boolean,
    excludedPackageName: String,
): List<AppPackageEntry> = withContext(Dispatchers.Default) {
    val scope = if (showSystemApps) ANDROID_PACKAGE_SCOPE_ALL else ANDROID_PACKAGE_SCOPE_USER
    if (currentUserOnly) {
        return@withContext getCurrentUserPackagesInfo(scope)
            .map(InstalledPackageInfo::toAppPackageEntry)
            .filterNot { entry -> entry.packageName == excludedPackageName }
            .distinctBy { entry -> "${entry.userId}:${entry.uid}:${entry.packageName}" }
            .sortedWith(
                compareBy<AppPackageEntry> { entry -> entry.userId ?: 0 }
                    .thenBy { entry -> entry.name },
            )
    }

    val packageNames = listPackages(scope)
        .toTrimmedNonEmptyDistinctList()
        .sorted()

    if (packageNames.isEmpty()) {
        return@withContext emptyList()
    }

    getPackagesInfo(packageNames)
        .map(InstalledPackageInfo::toAppPackageEntry)
        .filterNot { entry -> entry.packageName == excludedPackageName }
        .distinctBy { entry -> "${entry.userId}:${entry.uid}:${entry.packageName}" }
        .sortedWith(
            compareBy<AppPackageEntry> { entry -> entry.userId ?: 0 }
                .thenBy { entry -> entry.name },
        )
}

private fun InstalledPackageInfo.toAppPackageEntry(): AppPackageEntry =
    AppPackageEntry(
        packageName = packageName,
        appLabel = appLabel.ifBlank { packageName },
        userId = uid.toAndroidUserId(),
        uid = uid,
        system = isSystem,
    )

/**
 * Header action that lets a [StringListEditor] holding Android package names be
 * maintained by checking installed apps. Values that are not installed packages stay untouched.
 */
@Composable
internal fun AppPackagePickerAction(
    values: List<String>,
    excludeSelf: Boolean = false,
    onValuesChange: (List<String>) -> Unit,
) {
    var showPicker by rememberSaveable { mutableStateOf(false) }
    IconButton(
        onClick = { showPicker = true },
        modifier = Modifier.size(StringListHeaderActionSize),
    ) {
        Icon(Icons.Rounded.Apps, stringResource(R.string.proxy_app_list_pick_installed_apps))
    }
    if (showPicker) {
        AppPackagePickerDialog(
            initialValues = values,
            excludedPackageName = if (excludeSelf) LocalContext.current.applicationContext.packageName else "",
            onDismissRequest = { showPicker = false },
            onConfirm = { nextValues ->
                showPicker = false
                onValuesChange(nextValues)
            },
        )
    }
}

@Composable
internal fun AppPackagePickerDialog(
    initialValues: List<String>,
    excludedPackageName: String,
    onDismissRequest: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    val services = LocalAppServices.current
    val packageCatalog = services.packageCatalog
    val tipNotifier = services.tipNotifier
    val isWideScreen = LocalIsWideScreen.current
    val title = stringResource(R.string.proxy_app_list_picker_title)
    val loadFailedMessage = stringResource(R.string.proxy_app_list_load_failed)
    var selectedPackages by rememberSaveable { mutableStateOf(initialValues.distinct()) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showSystemApps by rememberSaveable { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<AppPackageEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    val iconSizePx = with(LocalDensity.current) { ANDROID_APP_ICON_SIZE_DP.dp.roundToPx() }

    LaunchedEffect(showSystemApps, excludedPackageName) {
        loading = true
        val selectedOnLoad = selectedPackages.toSet()
        try {
            apps = packageCatalog.loadProxyAppListPackages(
                showSystemApps = showSystemApps,
                currentUserOnly = true,
                excludedPackageName = excludedPackageName,
            )
                .distinctBy(AppPackageEntry::packageName)
                .sortedBy { app -> app.packageName !in selectedOnLoad }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            tipNotifier.showError(error, loadFailedMessage)
            apps = emptyList()
        } finally {
            loading = false
        }
    }

    val visibleApps = remember(apps, searchQuery) {
        val query = searchQuery.trim()
        if (query.isEmpty()) {
            apps
        } else {
            apps.filter { app ->
                app.name.contains(query, ignoreCase = true) ||
                    app.packageName.contains(query, ignoreCase = true)
            }
        }
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        EditorPageScaffold(
            outerPadding = PaddingValues(),
            isWideScreen = isWideScreen,
            title = { Text(title) },
            saving = false,
            saveEnabled = true,
            onBack = onDismissRequest,
            onSave = { onConfirm(selectedPackages) },
            searchQuery = searchQuery,
            onSearchQueryChange = { searchQuery = it },
            searchPlaceholder = stringResource(R.string.proxy_app_list_search_label),
            actions = {
                AppPackagePickerMoreMenu(
                    showSystemApps = showSystemApps,
                    onToggleSystemApps = { showSystemApps = !showSystemApps },
                )
            },
        ) { listPadding ->
            Box(Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = listPadding,
                ) {
                    if (visibleApps.isEmpty() && !loading) {
                        item(key = "app_empty", contentType = "empty") {
                            ProxyAppListEmptyState()
                        }
                    } else {
                        items(
                            items = visibleApps,
                            key = { app -> app.packageName },
                            contentType = { "app" },
                        ) { app ->
                            ProxyAppListItemCard(
                                app = app,
                                checked = app.packageName in selectedPackages,
                                enabled = true,
                                sharedUid = false,
                                iconSizePx = iconSizePx,
                                onCheckedChange = { checked ->
                                    selectedPackages = togglePickedPackage(
                                        selectedPackages,
                                        app.packageName,
                                        checked,
                                    )
                                },
                            )
                        }
                    }
                }
                if (loading && apps.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(listPadding),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            strokeWidth = 2.5.dp,
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = stringResource(R.string.proxy_app_list_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppPackagePickerMoreMenu(
    showSystemApps: Boolean,
    onToggleSystemApps: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.common_more_actions))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.proxy_app_list_show_system_apps)) },
                onClick = onToggleSystemApps,
                leadingIcon = { Icon(Icons.Rounded.Apps, contentDescription = null) },
                trailingIcon = { AsteriskCheckbox(checked = showSystemApps, onCheckedChange = null) },
            )
        }
    }
}

internal fun togglePickedPackage(
    selected: List<String>,
    packageName: String,
    checked: Boolean,
): List<String> = when {
    checked && packageName !in selected -> selected + packageName
    !checked -> selected - packageName
    else -> selected
}

@Composable
internal fun ProxyAppListItemCard(
    app: AppPackageEntry,
    checked: Boolean,
    enabled: Boolean,
    sharedUid: Boolean,
    iconSizePx: Int,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    AsteriskSelectionCard(
        selected = checked,
        onClick = { if (enabled) onCheckedChange(!checked) },
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        enabled = enabled,
        containerColor = if (app.system) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIcon(
                app = app,
                enabled = enabled,
                iconSizePx = iconSizePx,
            )
            Spacer(Modifier.width(12.dp))
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = app.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.proxy_app_list_entry_summary)
                            .formatTemplate("package" to app.packageName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                AsteriskInfoChip(
                    text = app.uid?.toString() ?: "…",
                    tone = if (sharedUid) AsteriskChipTone.Tertiary else AsteriskChipTone.Secondary,
                )
                AsteriskCheckbox(
                    checked = checked,
                    onCheckedChange = { onCheckedChange(it) },
                    enabled = enabled,
                )
            }
        }
    }
}

@Composable
internal fun ProxyAppListEmptyState(
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.common_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AppIcon(
    app: AppPackageEntry,
    enabled: Boolean,
    iconSizePx: Int,
) {
    val backgroundColor by animateColorAsState(
        targetValue = if (enabled) {
            if (app.system) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.primaryContainer
            }
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = AsteriskMotion.effects(),
        label = "per-app-icon-background",
    )
    val appIconAlpha by animateFloatAsState(
        targetValue = if (enabled) 1f else 0.42f,
        animationSpec = AsteriskMotion.effects(),
        label = "per-app-icon-alpha",
    )
    val appIconColorFilter = if (enabled) {
        null
    } else {
        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    }

    Box(
        modifier = Modifier
            .size(ANDROID_APP_ICON_SIZE_DP.dp)
            .clip(AsteriskShapeTokens.SmallContainer)
            .background(backgroundColor),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = ProxyAppIconRequest(
                packageName = app.packageName,
                sizePx = iconSizePx,
            ),
            contentDescription = app.name,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = appIconAlpha
                },
            contentScale = ContentScale.Fit,
            colorFilter = appIconColorFilter,
        )
    }
}
