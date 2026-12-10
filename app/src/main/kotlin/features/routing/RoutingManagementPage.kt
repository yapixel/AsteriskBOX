// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.routing

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateMapOf
import features.dns.DnsConfigurationMatchFields
import features.dns.DnsConfigurationMatchEditor
import features.dns.DnsConfigurationServerTypes
import features.dns.hasValidDnsConfigurationMatchers
import features.dns.mapDnsConfigurationTags

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import ui.layout.rememberRuleGridColumns
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import ui.components.EditDeleteDropdownMenu
import ui.components.SectionedLazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import ui.components.AsteriskScaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import ui.components.AsteriskTopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.AppState
import app.LocalAppServices
import app.LocalAppStateStore
import app.LocalIsWideScreen
import app.LocalNavigator
import app.LocalUpdateAppState
import app.HurgeRouteRuleActionReject
import app.HurgeRouteRuleActionRoute
import app.HurgeRouteRuleLogicalModeAnd
import app.HurgeRouteRuleLogicalModeOr
import app.HurgeRouteRuleState
import app.HurgeRouteRuleTypeDefault
import app.HurgeRouteRuleTypeLogical
import app.collectAppState
import app.managedInboundTags
import app.managedRuleSetChoices
import app.selectablePreferredByRouteEndpoints
import app.selectableManagedOutbounds
import engine.honk.config.validateHurgeConfiguration
import engine.network.APP_GLOBAL_SELECTOR
import engine.network.isCidrAddress
import engine.network.hurgeRuleMatcherValueError
import features.logs.FailureLogContext
import features.logs.reportFailure
import features.resources.runtime.hurgeRuleSetFiles
import features.settings.SettingsDropdownRow
import ui.components.AppPackagePickerAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.R
import sh.calvin.reorderable.ReorderableItem
import ui.components.AsteriskInfoChip
import ui.components.AsteriskPinnedConfigApplyLayout
import ui.components.EditorPagePane
import ui.components.EditorPageScaffold
import ui.components.ReferenceSelectionCard
import ui.components.RuleEditorChipGroupCard
import ui.components.RuleEditorChoice
import ui.components.RuleEditorChoiceCard
import ui.components.RuleEditorSectionTitle
import ui.components.RuleEditorSwitchCard
import ui.components.RuleEditorTextField
import ui.components.StringListEditor
import ui.components.WarningConfirmDialog
import ui.components.animateDraggedCardLift
import ui.components.draggedCardLift
import ui.components.localizedLabel
import ui.components.rememberReorderPreview
import ui.components.reorderByIds
import ui.components.longPressReorderDragHandle
import ui.components.managedInboundChoices
import ui.components.rememberAsteriskReorderableLazyGridState
import ui.components.hurgeOptionLabel
import ui.components.hurgeProtocolChoices
import ui.components.verticalReorderScrollThresholdPadding
import ui.layout.pageContentPaddingWithCutout
import ui.layout.pageListPadding
import ui.theme.AsteriskMotion
import ui.theme.AsteriskShapeTokens
import ui.icons.AsteriskIcons as Icons

@Composable
internal fun RoutingManagementPage(
    padding: PaddingValues,
) {
    val appState by LocalAppStateStore.current.collectAppState()
    val updateAppState = LocalUpdateAppState.current
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val tipNotifier = LocalAppServices.current.tipNotifier
    val scope = rememberCoroutineScope()
    val isWideScreen = LocalIsWideScreen.current
    var editingRouteSettings by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<HurgeRouteRuleState?>(null) }
    var pendingEnableRuleId by remember { mutableStateOf<Int?>(null) }
    var savingRouteSettings by remember { mutableStateOf(false) }
    val settingsSaveFailedMessage = stringResource(R.string.routing_settings_save_failed)
    val enableFailedMessage = stringResource(R.string.routing_rule_enable_failed)
    val importEmptyMessage = stringResource(R.string.routing_import_dae_empty)
    val importFailedMessage = stringResource(R.string.routing_import_dae_failed)
    var overflowMenuExpanded by remember { mutableStateOf(false) }
    var importingRules by remember { mutableStateOf(false) }

    fun applyImportedRules(
        operation: String,
        build: (AppState) -> engine.honk.config.DaeRuleImportResult,
    ) {
        if (importingRules) return
        importingRules = true
        scope.launch {
            try {
                val result = build(appState)
                if (result.addedCount <= 0) {
                    tipNotifier.show(importEmptyMessage)
                    return@launch
                }
                val candidateState = appState.copy(routeRules = result.updatedRules)
                withContext(Dispatchers.IO) {
                    validateHurgeConfiguration(context, candidateState)
                }
                var committed = false
                updateAppState { current ->
                    if (current === appState) {
                        committed = true
                        candidateState
                    } else {
                        current
                    }
                }
                if (committed) {
                    tipNotifier.show(
                        resources.getString(R.string.routing_import_dae_success, result.addedCount),
                    )
                } else {
                    tipNotifier.show(importFailedMessage)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                tipNotifier.showError(
                    error,
                    importFailedMessage,
                    FailureLogContext(operation = operation),
                )
            } finally {
                importingRules = false
            }
        }
    }

    val daePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val daeText = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }
            }.getOrNull()
            if (daeText.isNullOrBlank()) {
                tipNotifier.show(importFailedMessage)
            } else {
                applyImportedRules("routing_import_dae") { state ->
                    engine.honk.config.HonkDaeRuleImporter.importFromDae(daeText, state)
                }
            }
        }
    }
    val outboundChoices = managedOutboundChoices(appState)
    val outboundLabels = outboundChoices.associate { choice -> choice.value to choice.label }
    val unavailableLabel = stringResource(R.string.common_unavailable)
    val globalLabel = stringResource(R.string.routing_global)
    val inboundChoices = managedInboundChoices(managedInboundTags(appState))
    val ruleSetChoices = remember(appState.customResourceFiles) {
        appState.managedRuleSetChoices(
            context.hurgeRuleSetFiles(appState.customResourceFiles).map { file -> file.name },
        ).map { choice -> choice.tag to choice.remarks }
    }
    val ruleReferenceLabels = buildMap {
        putAll(outboundLabels)
        putAll(inboundChoices)
        putAll(ruleSetChoices)
        appState.dnsServers.forEach { server -> put(server.tag, server.remarks.ifBlank { server.tag }) }
    }

    fun validateAndCommitEnable(
        ruleId: Int,
        baseState: AppState,
        candidateState: AppState,
    ) {
        if (pendingEnableRuleId != null) return
        pendingEnableRuleId = ruleId
        scope.launch {
            try {
                val tags = candidateState.dnsServers.filter { it.type in DnsConfigurationServerTypes }
                    .mapTo(mutableSetOf()) { it.tag }
                require(candidateState.routeRules.first { it.id == ruleId }.hasValidDnsConfigurationMatchers(tags)) {
                    "Invalid DNS configuration matcher reference"
                }
                withContext(Dispatchers.IO) {
                    validateHurgeConfiguration(context, candidateState)
                }
                var committed = false
                updateAppState { current ->
                    if (current === baseState) {
                        committed = true
                        candidateState
                    } else {
                        current
                    }
                }
                if (!committed) tipNotifier.show(enableFailedMessage)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                reportFailure(
                    context = FailureLogContext(
                        operation = "enable_route_rule",
                        stage = "validate",
                    ),
                    error = error,
                )
                tipNotifier.show(enableFailedMessage)
            } finally {
                if (pendingEnableRuleId == ruleId) pendingEnableRuleId = null
            }
        }
    }

    AsteriskScaffold(
        topBar = {
            AsteriskTopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.routing_title))
                        val countMotion = AsteriskMotion.fastEffects<Float>()
                        AnimatedContent(
                            targetState = appState.routeRules.size,
                            transitionSpec = AsteriskMotion.fadeThrough(countMotion),
                            label = "routing-rule-count",
                        ) { count ->
                            Text(
                                text = pluralStringResource(R.plurals.routing_rule_count, count, count),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = navigator::pop) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            stringResource(R.string.common_back),
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { navigator.push(app.navigation.Route.RouteRuleEdit()) },
                    ) {
                        Icon(Icons.Rounded.Add, stringResource(R.string.routing_add_rule))
                    }
                    Box {
                        IconButton(
                            onClick = { overflowMenuExpanded = true },
                            enabled = !importingRules,
                        ) {
                            Icon(Icons.Rounded.MoreVert, stringResource(R.string.common_more))
                        }
                        DropdownMenu(
                            expanded = overflowMenuExpanded,
                            onDismissRequest = { overflowMenuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.routing_seed_honk_presets)) },
                                onClick = {
                                    overflowMenuExpanded = false
                                    applyImportedRules("routing_seed_presets") { state ->
                                        engine.honk.config.HonkDaeRuleImporter.seedDefaultRules(state)
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.routing_import_dae)) },
                                onClick = {
                                    overflowMenuExpanded = false
                                    daePickerLauncher.launch(arrayOf("*/*"))
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        val contentPadding = pageContentPaddingWithCutout(
            innerPadding = innerPadding,
            outerPadding = padding,
            isWideScreen = isWideScreen,
        )
        AsteriskPinnedConfigApplyLayout(
            visible = appState.pendingConfigRestart,
            contentPadding = contentPadding,
        ) { adjustedContentPadding ->
            RoutingRuleGrid(
                rules = appState.routeRules,
                pendingEnableRuleId = pendingEnableRuleId,
                contentPadding = pageListPadding(adjustedContentPadding, bottomExtra = 24.dp),
                finalOutbound = appState.routeFinal.ifBlank { APP_GLOBAL_SELECTOR },
                outboundChoices = outboundChoices,
                referenceLabels = ruleReferenceLabels,
                unavailableLabel = unavailableLabel,
                globalLabel = globalLabel,
                onOpenRouteSettings = { editingRouteSettings = true },
                onFinalOutboundChange = { outbound ->
                    updateAppState { state -> state.copy(routeFinal = outbound) }
                },
                onReorder = { orderedIds ->
                    updateAppState { state ->
                        state.copy(routeRules = state.routeRules.reorderByIds(orderedIds, HurgeRouteRuleState::id))
                    }
                },
                onEnabledChange = { rule, enabled ->
                    if (enabled) {
                        val baseState = appState
                        validateAndCommitEnable(
                            ruleId = rule.id,
                            baseState = baseState,
                            candidateState = baseState.withRouteRuleEnabled(rule.id, enabled = true),
                        )
                    } else {
                        updateAppState { state ->
                            state.withRouteRuleEnabled(rule.id, enabled = false)
                        }
                    }
                },
                onEdit = { rule ->
                    navigator.push(app.navigation.Route.RouteRuleEdit(ruleId = rule.id))
                },
                onDelete = { pendingDelete = it },
            )
        }

        RoutingSettingsSheet(
            show = editingRouteSettings,
            initialDraft = appState.toRoutingSettingsDraft(),
            saving = savingRouteSettings,
            onDismiss = { editingRouteSettings = false },
            onSave = { saved ->
                if (!savingRouteSettings) {
                    val baseState = appState
                    val candidateState = baseState.withRoutingSettings(saved)
                    savingRouteSettings = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                validateHurgeConfiguration(context, candidateState)
                            }
                            var committed = false
                            updateAppState { current ->
                                if (current === baseState) {
                                    committed = true
                                    candidateState
                                } else {
                                    current
                                }
                            }
                            if (committed) {
                                editingRouteSettings = false
                            } else {
                                tipNotifier.show(settingsSaveFailedMessage)
                            }
                        } catch (error: Throwable) {
                            if (error is CancellationException) throw error
                            reportFailure(
                                context = FailureLogContext(
                                    operation = "save_route_settings",
                                    stage = "validate",
                                ),
                                error = error,
                            )
                            tipNotifier.show(settingsSaveFailedMessage)
                        } finally {
                            savingRouteSettings = false
                        }
                    }
                }
            },
        )
    }

    WarningConfirmDialog(
        show = pendingDelete != null,
        title = stringResource(R.string.routing_delete_title),
        summary = stringResource(
            R.string.routing_delete_message,
            pendingDelete?.remarks?.takeIf(String::isNotBlank)
                ?: stringResource(R.string.routing_unnamed_rule),
        ),
        dismissText = stringResource(R.string.common_cancel),
        confirmText = stringResource(R.string.common_delete),
        onDismissRequest = { pendingDelete = null },
        onConfirm = {
            val ruleId = pendingDelete?.id
            if (ruleId != null) {
                updateAppState { state ->
                    state.copy(routeRules = state.routeRules.filterNot { rule -> rule.id == ruleId })
                }
            }
            pendingDelete = null
        },
    )
}

@Composable
internal fun managedOutboundChoices(appState: AppState): List<RuleEditorChoice> {
    return selectableManagedOutbounds(appState)
        .map { choice ->
            RuleEditorChoice(
                value = choice.tag,
                label = choice.localizedLabel(),
            )
        }
        .distinctBy(RuleEditorChoice::value)
}

@Composable
private fun RoutingRuleGrid(
    rules: List<HurgeRouteRuleState>,
    pendingEnableRuleId: Int?,
    contentPadding: PaddingValues,
    finalOutbound: String,
    outboundChoices: List<RuleEditorChoice>,
    referenceLabels: Map<String, String>,
    unavailableLabel: String,
    globalLabel: String,
    onOpenRouteSettings: () -> Unit,
    onFinalOutboundChange: (String) -> Unit,
    onReorder: (List<Int>) -> Unit,
    onEnabledChange: (HurgeRouteRuleState, Boolean) -> Unit,
    onEdit: (HurgeRouteRuleState) -> Unit,
    onDelete: (HurgeRouteRuleState) -> Unit,
) {
    val preview = rememberReorderPreview(rules, HurgeRouteRuleState::id) { ids ->
        onReorder(ids)
        true
    }
    val gridState = rememberLazyGridState()
    val reorderableState = rememberAsteriskReorderableLazyGridState(
        lazyGridState = gridState,
        itemCount = rules.size,
        indexOffset = 2,
        scrollThresholdPadding = verticalReorderScrollThresholdPadding(contentPadding),
        onMove = preview.onMove,
    )
    BoxWithConstraints(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(rememberRuleGridColumns(maxWidth, contentPadding)),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "route-settings", span = { GridItemSpan(maxLineSpan) }) {
                RoutingSettingsEntryCard(onClick = onOpenRouteSettings)
            }
            item(key = "final-outbound", span = { GridItemSpan(maxLineSpan) }) {
                RuleEditorChoiceCard(
                    title = stringResource(R.string.routing_default_outbound),
                    summary = stringResource(R.string.routing_default_outbound_summary),
                    choices = outboundChoices,
                    selectedValue = finalOutbound,
                    missingLabel = { value ->
                        app.visibleManagedReference(
                            value = value,
                            labels = outboundChoices.associate { choice ->
                                choice.value to choice.label
                            },
                            unavailableLabel = unavailableLabel,
                        )
                    },
                    onSelected = onFinalOutboundChange,
                )
            }
            if (rules.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    RoutingEmptyState()
                }
            } else {
                items(
                    items = preview.items,
                    key = HurgeRouteRuleState::id,
                    contentType = { "route-rule" },
                ) { rule ->
                    ReorderableItem(
                        state = reorderableState.reorderableState,
                        key = rule.id,
                        modifier = Modifier.fillMaxWidth(),
                        animateItemModifier = Modifier.animateItem(),
                    ) { isDragging ->
                        RouteRuleCard(
                            rule = rule,
                            displayedEnabled = rule.enabled || pendingEnableRuleId == rule.id,
                            enablePending = pendingEnableRuleId == rule.id,
                            referenceLabels = referenceLabels,
                            unavailableLabel = unavailableLabel,
                            globalLabel = globalLabel,
                            isDragging = isDragging,
                            onEnabledChange = { enabled -> onEnabledChange(rule, enabled) },
                            onEdit = { onEdit(rule) },
                            onDelete = { onDelete(rule) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .longPressReorderDragHandle(
                                    scope = this,
                                    enabled = rules.size > 1,
                                    state = reorderableState,
                                    onDragStarted = preview.onDragStarted,
                                    onDragStopped = preview.onDragStopped,
                                ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RoutingEmptyState() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 240.dp)
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.AltRoute,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        Text(
            text = stringResource(R.string.routing_empty),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            text = stringResource(R.string.routing_empty_summary),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun RouteRuleCard(
    rule: HurgeRouteRuleState,
    displayedEnabled: Boolean,
    enablePending: Boolean,
    referenceLabels: Map<String, String>,
    unavailableLabel: String,
    globalLabel: String,
    isDragging: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val containerColor by animateColorAsState(
        targetValue = if (isDragging) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = AsteriskMotion.effects(),
        label = "routing-card-color",
    )
    val lift = animateDraggedCardLift(isDragging, label = "routing-card")
    Card(
        onClick = onEdit,
        modifier = modifier
            .heightIn(min = 120.dp)
            .draggedCardLift(lift, cornerRadius = AsteriskShapeTokens.ListCardRadius)
            .alpha(if (displayedEnabled) 1f else 0.68f),
        shape = AsteriskShapeTokens.ListCard,
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 120.dp)
                .padding(start = 18.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = rule.remarks.takeIf(String::isNotBlank)
                        ?: stringResource(R.string.routing_unnamed_rule),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (rule.action == HurgeRouteRuleActionReject) {
                        stringResource(R.string.routing_action_reject)
                    } else {
                        routeRuleOutboundLabel(
                            rule = rule,
                            labels = referenceLabels,
                            unavailableLabel = unavailableLabel,
                            globalLabel = globalLabel,
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    rule.routeRuleCardMatches().forEach { match ->
                        AsteriskInfoChip(
                            text = routeRuleMatchChipLabel(
                                match = match,
                                referenceLabels = referenceLabels,
                                unavailableLabel = unavailableLabel,
                            ),
                            emphasized = rule.invert,
                        )
                    }
                }
            }
            Switch(
                checked = displayedEnabled,
                onCheckedChange = if (enablePending) null else onEnabledChange,
            )
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Rounded.MoreVert, stringResource(R.string.common_more))
                }
                EditDeleteDropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    onEdit = onEdit,
                    onDelete = onDelete,
                )
            }
        }
    }
}

@Composable
internal fun RouteRuleEditorScaffold(
    outerPadding: PaddingValues,
    isWideScreen: Boolean,
    rule: HurgeRouteRuleState,
    outboundChoices: List<RuleEditorChoice>,
    inboundChoices: List<Pair<String, String>>,
    ruleSetChoices: List<Pair<String, String>>,
    saving: Boolean = false,
    onDismiss: () -> Unit,
    onSave: (HurgeRouteRuleState) -> Unit,
    onEditChild: (HurgeRouteRuleState, HurgeRouteRuleState) -> Unit,
    nested: Boolean = false,
    editorPane: EditorPagePane? = null,
) {
    var draft by remember(rule.id) {
        mutableStateOf<HurgeRouteRuleState?>(rule.withoutInactiveFields())
    }
    var typeGeneration by remember(rule.id) { mutableIntStateOf(0) }
    val activePendingDnsMatchers = remember(rule.id, draft?.type, typeGeneration) {
        mutableStateMapOf<String, Boolean>()
    }
    val appState by LocalAppStateStore.current.collectAppState()
    val preferredByChoices = selectablePreferredByRouteEndpoints(appState).map { it.tag to it.remarks }
    val invalidMatcherMessage = stringResource(R.string.settings_dns_rule_value_invalid)
    val configurationTags = appState.dnsServers.filter { it.type in DnsConfigurationServerTypes }
        .mapTo(mutableSetOf()) { it.tag }
    var pendingChildDelete by remember { mutableStateOf<HurgeRouteRuleState?>(null) }
    LaunchedEffect(rule) {
        draft = rule.withoutInactiveFields()
        pendingChildDelete = null
    }
    val fieldEffectsMotion = AsteriskMotion.effects<Float>()
    val fieldSizeMotion = AsteriskMotion.contentSize()
    val unavailableLabel = stringResource(R.string.common_unavailable)
    val outboundLabels = outboundChoices.associate { choice -> choice.value to choice.label }
    EditorPageScaffold(
        outerPadding = outerPadding,
        isWideScreen = isWideScreen,
        topExtra = 0.dp,
        title = {
            Text(
                stringResource(
                    when {
                        nested && draft?.remarks?.isNotBlank() == true -> {
                            R.string.routing_edit_condition
                        }
                        nested -> R.string.routing_new_condition
                        draft?.remarks?.isNotBlank() == true -> R.string.routing_edit_rule
                        else -> R.string.routing_new_rule
                    },
                ),
            )
        },
        saving = saving,
        saveEnabled = draft != null &&
            draft?.hasValidDnsConfigurationMatchers(configurationTags) == true &&
            draft?.hasValidAdditionalRouteMatchers(preferredByChoices.map { it.first }.toSet()) == true &&
            (draft?.type == HurgeRouteRuleTypeLogical || activePendingDnsMatchers.values.none { it }),
        onBack = onDismiss,
        onSave = { draft?.let(onSave) },
        editorPane = editorPane?.copy(selectionEnabled = editorPane.selectionEnabled && draft == rule.withoutInactiveFields() && activePendingDnsMatchers.values.none { it }),
        formMaxWidth = 800.dp,
    ) { contentPadding ->
        draft?.let { current ->
            AnimatedContent(
                targetState = current.type to typeGeneration,
                modifier = Modifier.fillMaxWidth(),
                transitionSpec = AsteriskMotion.fadeThrough(
                    effectsSpec = fieldEffectsMotion,
                    sizeSpec = fieldSizeMotion,
                ),
                contentAlignment = Alignment.TopStart,
                label = "routing-rule-type-fields",
            ) { (visibleType, visibleGeneration) ->
                val pendingDnsMatchers =
                    if (visibleType == current.type && visibleGeneration == typeGeneration) {
                        activePendingDnsMatchers
                    } else {
                        // Keep outgoing animation callbacks separate from active save validation.
                        remember(visibleType, visibleGeneration) { mutableStateMapOf() }
                    }
                SectionedLazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = contentPadding,
                    itemSpacing = 14.dp,
                ) {
                sectionTitleItem(key = "basic-title") {
                    RuleEditorSectionTitle(stringResource(R.string.rule_section_basic), topPadding = 0.dp)
                }
                item(key = "name") {
                    RuleEditorTextField(
                        value = current.remarks,
                        onValueChange = { draft = current.copy(remarks = it) },
                        label = stringResource(
                            if (nested) {
                                R.string.routing_condition_name
                            } else {
                                R.string.routing_rule_remarks
                            },
                        ),
                        errorText = null,
                    )
                }
                item(key = "type") {
                    RuleEditorChoiceCard(
                        title = stringResource(R.string.routing_rule_type),
                        summary = "",
                        choices = listOf(
                            RuleEditorChoice(
                                HurgeRouteRuleTypeDefault,
                                hurgeOptionLabel(
                                    stringResource(R.string.routing_rule_type_default),
                                    HurgeRouteRuleTypeDefault,
                                ),
                            ),
                            RuleEditorChoice(
                                HurgeRouteRuleTypeLogical,
                                hurgeOptionLabel(
                                    stringResource(R.string.routing_rule_type_logical),
                                    HurgeRouteRuleTypeLogical,
                                ),
                            ),
                        ),
                        selectedValue = current.type,
                        onSelected = { value ->
                            // A rapid round trip must not reuse an outgoing editor's pending input.
                            if (value != current.type) typeGeneration += 1
                            draft = current.copy(type = value).withoutInactiveFields()
                        },
                    )
                }
                if (!nested) {
                    item(key = "action") {
                        RuleEditorChoiceCard(
                            title = stringResource(R.string.routing_action),
                            summary = "",
                            choices = listOf(
                                RuleEditorChoice(
                                    HurgeRouteRuleActionRoute,
                                    hurgeOptionLabel(
                                        stringResource(R.string.routing_action_route),
                                        HurgeRouteRuleActionRoute,
                                    ),
                                ),
                                RuleEditorChoice(
                                    HurgeRouteRuleActionReject,
                                    hurgeOptionLabel(
                                        stringResource(R.string.routing_action_reject),
                                        HurgeRouteRuleActionReject,
                                    ),
                                ),
                            ),
                            selectedValue = current.action,
                            onSelected = { value ->
                                draft = current.copy(action = value).withoutInactiveFields()
                            },
                        )
                    }
                    item(key = "action-fields") {
                        AnimatedContent(
                            targetState = current.action,
                            modifier = Modifier.fillMaxWidth(),
                            transitionSpec = AsteriskMotion.fadeThrough(
                                effectsSpec = fieldEffectsMotion,
                                sizeSpec = fieldSizeMotion,
                            ),
                            contentAlignment = Alignment.TopStart,
                            label = "routing-action-fields",
                        ) { visibleAction ->
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                if (visibleAction == HurgeRouteRuleActionRoute) {
                                    RuleEditorChoiceCard(
                                        title = stringResource(R.string.routing_outbound),
                                        summary = "",
                                        choices = outboundChoices,
                                        selectedValue = current.outbound.ifBlank {
                                            APP_GLOBAL_SELECTOR
                                        },
                                        onSelected = { value ->
                                            draft = current.copy(outbound = value)
                                        },
                                        missingLabel = { value ->
                                            app.visibleManagedReference(
                                                value = value,
                                                labels = outboundLabels,
                                                unavailableLabel = unavailableLabel,
                                            )
                                        },
                                    )
                                } else {
                                    RuleEditorChoiceCard(
                                        title = stringResource(R.string.routing_reject_method),
                                        summary = "",
                                        choices = listOf(
                                            RuleEditorChoice(
                                                "default",
                                                hurgeOptionLabel(
                                                    stringResource(R.string.common_default),
                                                    "default",
                                                ),
                                            ),
                                            RuleEditorChoice(
                                                "drop",
                                                hurgeOptionLabel(
                                                    stringResource(R.string.routing_reject_drop),
                                                    "drop",
                                                ),
                                            ),
                                            RuleEditorChoice(
                                                "reply",
                                                hurgeOptionLabel(
                                                    stringResource(R.string.routing_reject_reply),
                                                    "reply",
                                                ),
                                            ),
                                        ),
                                        selectedValue = current.rejectMethod,
                                        onSelected = { value ->
                                            draft = current.copy(
                                                rejectMethod = value,
                                                rejectNoDrop =
                                                    current.rejectNoDrop && value != "drop",
                                            )
                                        },
                                    )
                                    AnimatedVisibility(
                                        visible = current.rejectMethod != "drop",
                                        enter = AsteriskMotion.contentEnter(),
                                        exit = AsteriskMotion.contentExit(),
                                    ) {
                                        RuleEditorSwitchCard(
                                            title = stringResource(
                                                R.string.routing_reject_no_drop,
                                            ),
                                            checked = current.rejectNoDrop,
                                            onCheckedChange = { checked ->
                                                draft = current.copy(rejectNoDrop = checked)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                item(key = "invert") {
                    RuleEditorSwitchCard(
                        title = stringResource(R.string.routing_invert),
                        checked = current.invert,
                        onCheckedChange = { checked -> draft = current.copy(invert = checked) },
                    )
                }
                if (visibleType == HurgeRouteRuleTypeLogical) {
                    sectionTitleItem(key = "logic-title") {
                        RuleEditorSectionTitle(stringResource(R.string.rule_section_logic), topPadding = 0.dp)
                    }
                    item(key = "logic-mode") {
                        val modes = listOf(
                            HurgeRouteRuleLogicalModeAnd,
                            HurgeRouteRuleLogicalModeOr,
                        )
                        SettingsDropdownRow(
                            title = stringResource(R.string.routing_logical_mode),
                            horizontalPadding = 0.dp,
                            icon = Icons.Rounded.AccountTree,
                            items = listOf(
                                hurgeOptionLabel(
                                    stringResource(R.string.routing_logical_mode_and),
                                    HurgeRouteRuleLogicalModeAnd,
                                ),
                                hurgeOptionLabel(
                                    stringResource(R.string.routing_logical_mode_or),
                                    HurgeRouteRuleLogicalModeOr,
                                ),
                            ),
                            selectedIndex = modes.indexOf(current.logicalMode).coerceAtLeast(0),
                            onSelectedIndexChange = { index ->
                                draft = current.copy(logicalMode = modes[index])
                            },
                        )
                    }
                    item(key = "logic-conditions") {
                        RouteLogicalChildrenCard(
                            rules = current.logicalRules,
                            onAdd = {
                                onEditChild(
                                    current,
                                    HurgeRouteRuleState(
                                        id = current.nextLogicalRouteRuleId(),
                                    ),
                                )
                            },
                            onEdit = { child ->
                                onEditChild(current, child)
                            },
                            onEnabledChange = { child, enabled ->
                                draft = current.copy(
                                    logicalRules = current.logicalRules.map { candidate ->
                                        if (candidate.id == child.id) {
                                            candidate.copy(enabled = enabled)
                                        } else {
                                            candidate
                                        }
                                    },
                                )
                            },
                            onDelete = { child -> pendingChildDelete = child },
                        )
                    }
                } else {
                    sectionTitleItem(key = "network-title") {
                    RuleEditorSectionTitle(stringResource(R.string.rule_section_network), topPadding = 0.dp)
                }
                item(key = "ip-version") {
                    val versions = listOf(0, 4, 6)
                    SettingsDropdownRow(
                        title = routeRuleMatcherLabel("ip_version"),
                        horizontalPadding = 0.dp,
                        icon = Icons.Rounded.Language,
                        items = listOf(
                            stringResource(R.string.routing_ip_version_any),
                            hurgeOptionLabel(
                                stringResource(R.string.common_ipv4),
                                "4",
                            ),
                            hurgeOptionLabel(
                                stringResource(R.string.common_ipv6),
                                "6",
                            ),
                        ),
                        selectedIndex = versions.indexOf(current.ipVersion).coerceAtLeast(0),
                        onSelectedIndexChange = { index ->
                            draft = current.copy(ipVersion = versions[index])
                        },
                    )
                }
                item(key = "network") {
                    RuleEditorChipGroupCard(
                        title = routeRuleMatcherLabel("network"),
                        choices = listOf(
                            "tcp" to hurgeOptionLabel(
                                stringResource(R.string.common_tcp),
                                "tcp",
                            ),
                            "udp" to hurgeOptionLabel(
                                stringResource(R.string.common_udp),
                                "udp",
                            ),
                            "icmp" to hurgeOptionLabel(
                                stringResource(R.string.routing_network_icmp),
                                "icmp",
                            ),
                        ),
                        selected = current.network.toSet(),
                        onToggle = { value ->
                            draft = current.copy(network = current.network.toggle(value))
                        },
                    )
                }
                item(key = "inbound") {
                    ReferenceSelectionCard(
                        title = routeRuleMatcherLabel("inbound"),
                        emptyText = stringResource(R.string.managed_inbound_empty),
                        choices = inboundChoices,
                        selected = current.inbound.toSet(),
                        onToggle = { value ->
                            draft = current.copy(inbound = current.inbound.toggle(value))
                        },
                    )
                }
                item(key = "protocol") {
                    ReferenceSelectionCard(
                        title = routeRuleMatcherLabel("protocol"),
                        emptyText = stringResource(R.string.common_not_specified),
                        choices = hurgeProtocolChoices(),
                        selected = current.protocol.toSet(),
                        onToggle = { value ->
                            draft = current.copy(protocol = current.protocol.toggle(value))
                        },
                    )
                }
                item(key = "auth_user") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("auth_user"),
                        values = current.authUser,
                        onChange = { draft = current.copy(authUser = it) },
                        validate = { value -> hurgeRuleMatcherValueError("auth_user", value, invalidMatcherMessage) },
                        onPendingChange = { pendingDnsMatchers["auth_user"] = it },
                    )
                }
                item(key = "client") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("client"),
                        values = current.client,
                        onChange = { draft = current.copy(client = it) },
                        validate = { value -> hurgeRuleMatcherValueError("client", value, invalidMatcherMessage) },
                        onPendingChange = { pendingDnsMatchers["client"] = it },
                    )
                }
                sectionTitleItem(key = "destination-title") {
                    RuleEditorSectionTitle(stringResource(R.string.rule_section_destination), topPadding = 0.dp)
                }
                item(key = "ip-private") {
                    RuleEditorSwitchCard(
                        title = routeRuleMatcherLabel("ip_is_private"),
                        checked = current.ipIsPrivate,
                        onCheckedChange = { checked -> draft = current.copy(ipIsPrivate = checked) },
                    )
                }
                item(key = "rule-sets") {
                    RouteRuleSetCard(
                        choices = ruleSetChoices,
                        selected = current.ruleSet.toSet(),
                        onToggle = { value ->
                            draft = current.copy(ruleSet = current.ruleSet.toggle(value))
                        },
                    )
                }
                item(key = "preferred-by") {
                    ReferenceSelectionCard(
                        title = routeRuleMatcherLabel("preferred_by"),
                        emptyText = stringResource(R.string.managed_preferred_by_empty),
                        choices = preferredByChoices,
                        selected = current.preferredBy.toSet(),
                        onToggle = { draft = current.copy(preferredBy = current.preferredBy.toggle(it)) },
                    )
                }
                item(key = "domain") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("domain"),
                        values = current.domain,
                        onChange = { draft = current.copy(domain = it) },
                    )
                }
                item(key = "domain-suffix") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("domain_suffix"),
                        values = current.domainSuffix,
                        onChange = { draft = current.copy(domainSuffix = it) },
                    )
                }
                item(key = "domain-keyword") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("domain_keyword"),
                        values = current.domainKeyword,
                        onChange = { draft = current.copy(domainKeyword = it) },
                    )
                }
                item(key = "domain-regex") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("domain_regex"),
                        values = current.domainRegex,
                        onChange = { draft = current.copy(domainRegex = it) },
                    )
                }
                item(key = "ip-cidr") {
                    val invalidMessage = stringResource(R.string.routing_cidr_invalid)
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("ip_cidr"),
                        values = current.ipCidr,
                        onChange = { draft = current.copy(ipCidr = it) },
                        validate = { value -> if (isCidrAddress(value)) null else invalidMessage },
                    )
                }
                item(key = "port") {
                    val invalidMessage = stringResource(R.string.routing_port_invalid)
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("port"),
                        values = current.port,
                        onChange = { draft = current.copy(port = it) },
                        validate = { value -> if (isRoutePort(value)) null else invalidMessage },
                    )
                }
                item(key = "port-range") {
                    val invalidMessage = stringResource(R.string.routing_port_range_invalid)
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("port_range"),
                        values = current.portRange,
                        onChange = { draft = current.copy(portRange = it) },
                        validate = { value -> if (isRoutePortRange(value)) null else invalidMessage },
                    )
                }
                sectionTitleItem(key = "source-title") {
                    RuleEditorSectionTitle(stringResource(R.string.rule_section_source), topPadding = 0.dp)
                }
                item(key = "source-ip-private") {
                    RuleEditorSwitchCard(
                        title = routeRuleMatcherLabel("source_ip_is_private"),
                        checked = current.sourceIpIsPrivate,
                        onCheckedChange = { checked ->
                            draft = current.copy(sourceIpIsPrivate = checked)
                        },
                    )
                }
                item(key = "source-ip-cidr") {
                    val invalidMessage = stringResource(R.string.routing_cidr_invalid)
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("source_ip_cidr"),
                        values = current.sourceIpCidr,
                        onChange = { draft = current.copy(sourceIpCidr = it) },
                        validate = { value -> if (isCidrAddress(value)) null else invalidMessage },
                    )
                }
                item(key = "source-port") {
                    val invalidMessage = stringResource(R.string.routing_port_invalid)
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("source_port"),
                        values = current.sourcePort,
                        onChange = { draft = current.copy(sourcePort = it) },
                        validate = { value -> if (isRoutePort(value)) null else invalidMessage },
                    )
                }
                item(key = "source-port-range") {
                    val invalidMessage = stringResource(R.string.routing_port_range_invalid)
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("source_port_range"),
                        values = current.sourcePortRange,
                        onChange = { draft = current.copy(sourcePortRange = it) },
                        validate = { value -> if (isRoutePortRange(value)) null else invalidMessage },
                    )
                }
                item(key = "source_mac_address") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("source_mac_address"),
                        values = current.sourceMacAddress,
                        onChange = { draft = current.copy(sourceMacAddress = it) },
                        validate = { value -> hurgeRuleMatcherValueError("source_mac_address", value, invalidMatcherMessage) },
                        onPendingChange = { pendingDnsMatchers["source_mac_address"] = it },
                    )
                }
                item(key = "source_hostname") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("source_hostname"),
                        values = current.sourceHostname,
                        onChange = { draft = current.copy(sourceHostname = it) },
                        validate = { value -> hurgeRuleMatcherValueError("source_hostname", value, invalidMatcherMessage) },
                        onPendingChange = { pendingDnsMatchers["source_hostname"] = it },
                    )
                }
                sectionTitleItem(key = "dns-title") {
                    RuleEditorSectionTitle(stringResource(R.string.rule_section_dns), topPadding = 0.dp)
                }
                items(DnsConfigurationMatchFields.toList(), key = { it }) { field ->
                    DnsConfigurationMatchEditor(
                        editorKey = current.id,
                        field = field,
                        title = routeRuleMatcherLabel(field),
                        dnsServers = appState.dnsServers,
                        values = if (field == "dns_server_address") current.dnsServerAddress else current.dnsSearchDomain,
                        onValuesChange = { values ->
                            draft = if (field == "dns_server_address") current.copy(dnsServerAddress = values)
                            else current.copy(dnsSearchDomain = values)
                        },
                        onPendingChange = { pendingDnsMatchers[field] = it },
                    )
                }
                sectionTitleItem(key = "process-title") {
                    RuleEditorSectionTitle(stringResource(R.string.rule_section_process), topPadding = 0.dp)
                }
                item(key = "process_name") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("process_name"),
                        values = current.processName,
                        onChange = { draft = current.copy(processName = it) },
                        validate = { value -> hurgeRuleMatcherValueError("process_name", value, invalidMatcherMessage) },
                        onPendingChange = { pendingDnsMatchers["process_name"] = it },
                    )
                }
                item(key = "process_path") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("process_path"),
                        values = current.processPath,
                        onChange = { draft = current.copy(processPath = it) },
                        validate = { value -> hurgeRuleMatcherValueError("process_path", value, invalidMatcherMessage) },
                        onPendingChange = { pendingDnsMatchers["process_path"] = it },
                    )
                }
                item(key = "process_path_regex") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("process_path_regex"),
                        values = current.processPathRegex,
                        onChange = { draft = current.copy(processPathRegex = it) },
                        validate = { value -> hurgeRuleMatcherValueError("process_path_regex", value, invalidMatcherMessage) },
                        onPendingChange = { pendingDnsMatchers["process_path_regex"] = it },
                    )
                }
                item(key = "user") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("user"),
                        values = current.user,
                        onChange = { draft = current.copy(user = it) },
                        validate = { value -> hurgeRuleMatcherValueError("user", value, invalidMatcherMessage) },
                        onPendingChange = { pendingDnsMatchers["user"] = it },
                    )
                }
                item(key = "user_id") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("user_id"),
                        values = current.userId,
                        onChange = { draft = current.copy(userId = it) },
                        validate = { value -> hurgeRuleMatcherValueError("user_id", value, invalidMatcherMessage) },
                        onPendingChange = { pendingDnsMatchers["user_id"] = it },
                    )
                }
                item(key = "package-name") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("package_name"),
                        values = current.packageName,
                        onChange = { draft = current.copy(packageName = it) },
                        headerActions = {
                            AppPackagePickerAction(
                                values = current.packageName,
                                excludeSelf = true,
                                onValuesChange = { draft = current.copy(packageName = it) },
                            )
                        },
                    )
                }
                item(key = "package_name_regex") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("package_name_regex"),
                        values = current.packageNameRegex,
                        onChange = { draft = current.copy(packageNameRegex = it) },
                        validate = { value -> hurgeRuleMatcherValueError("package_name_regex", value, invalidMatcherMessage) },
                        onPendingChange = { pendingDnsMatchers["package_name_regex"] = it },
                    )
                }
                sectionTitleItem(key = "environment-title") {
                    RuleEditorSectionTitle(stringResource(R.string.rule_section_environment), topPadding = 0.dp)
                }
                item(key = "network_is_expensive") {
                    RuleEditorSwitchCard(
                        title = routeRuleMatcherLabel("network_is_expensive"),
                        checked = current.networkIsExpensive,
                        onCheckedChange = { draft = current.copy(networkIsExpensive = it) },
                    )
                }
                item(key = "network-type") {
                    RuleEditorChipGroupCard(
                        title = routeRuleMatcherLabel("network_type"),
                        choices = listOf(
                            "wifi" to hurgeOptionLabel(
                                stringResource(R.string.routing_network_type_wifi),
                                "wifi",
                            ),
                            "cellular" to hurgeOptionLabel(
                                stringResource(R.string.routing_network_type_cellular),
                                "cellular",
                            ),
                            "ethernet" to hurgeOptionLabel(
                                stringResource(R.string.routing_network_type_ethernet),
                                "ethernet",
                            ),
                            "other" to hurgeOptionLabel(
                                stringResource(R.string.routing_network_type_other),
                                "other",
                            ),
                        ),
                        selected = current.networkType.toSet(),
                        onToggle = { value ->
                            draft = current.copy(networkType = current.networkType.toggle(value))
                        },
                    )
                }
                item(key = "network_interface_address") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("network_interface_address"),
                        description = stringResource(R.string.settings_dns_rule_map_values_summary),
                        values = current.networkInterfaceAddress,
                        onChange = { draft = current.copy(networkInterfaceAddress = it) },
                        validate = { value -> hurgeRuleMatcherValueError("network_interface_address", value, invalidMatcherMessage) },
                        onPendingChange = { pendingDnsMatchers["network_interface_address"] = it },
                    )
                }
                item(key = "wifi-ssid") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("wifi_ssid"),
                        values = current.wifiSsid,
                        onChange = { draft = current.copy(wifiSsid = it) },
                    )
                }
                item(key = "wifi-bssid") {
                    RouteStringList(
                        key = current.id,
                        title = routeRuleMatcherLabel("wifi_bssid"),
                        values = current.wifiBssid,
                        onChange = { draft = current.copy(wifiBssid = it) },
                    )
                }
                }
            }
        }
    }
    }

    WarningConfirmDialog(
        show = pendingChildDelete != null,
        title = stringResource(R.string.routing_delete_condition_title),
        summary = stringResource(
            R.string.routing_delete_condition_message,
            pendingChildDelete?.remarks?.takeIf(String::isNotBlank)
                ?: stringResource(R.string.routing_unnamed_condition),
        ),
        dismissText = stringResource(R.string.common_cancel),
        confirmText = stringResource(R.string.common_delete),
        onDismissRequest = { pendingChildDelete = null },
        onConfirm = {
            val childId = pendingChildDelete?.id
            if (childId != null) {
                draft = draft?.copy(
                    logicalRules = draft?.logicalRules.orEmpty().filterNot { child ->
                        child.id == childId
                    },
                )
            }
            pendingChildDelete = null
        },
    )
}

@Composable
private fun RouteLogicalChildrenCard(
    rules: List<HurgeRouteRuleState>,
    onAdd: () -> Unit,
    onEdit: (HurgeRouteRuleState) -> Unit,
    onEnabledChange: (HurgeRouteRuleState, Boolean) -> Unit,
    onDelete: (HurgeRouteRuleState) -> Unit,
) {
    LogicalRuleConditionsCard(
        rules = rules,
        stableId = HurgeRouteRuleState::id,
        animationLabel = "routing-logical-conditions",
        isEnabled = HurgeRouteRuleState::enabled,
        isLogical = { rule -> rule.type == HurgeRouteRuleTypeLogical },
        remarks = HurgeRouteRuleState::remarks,
        summary = { rule -> routeRuleMatchSummary(rule) },
        onAdd = onAdd,
        onEdit = onEdit,
        onEnabledChange = onEnabledChange,
        onDelete = onDelete,
    )
}

@Composable
private fun RouteRuleSetCard(
    choices: List<Pair<String, String>>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
) {
    ReferenceSelectionCard(
        title = routeRuleMatcherLabel("rule_set"),
        emptyText = stringResource(R.string.routing_rule_sets_empty),
        choices = choices,
        selected = selected,
        onToggle = onToggle,
    )
}

@Composable
private fun RouteStringList(
    key: Int,
    title: String,
    values: List<String>,
    onChange: (List<String>) -> Unit,
    validate: (String) -> String? = { null },
    onPendingChange: ((Boolean) -> Unit)? = null,
    description: String? = null,
    headerActions: @Composable RowScope.() -> Unit = {},
) {
    StringListEditor(
        editorKey = key,
        title = title,
        values = values,
        description = description,
        onValuesChange = onChange,
        emptyText = stringResource(R.string.routing_list_empty),
        validateInput = validate,
        onPendingChange = onPendingChange,
        horizontalPadding = 0.dp,
        headerActions = headerActions,
    )
}

@Composable
private fun routeRuleMatcherLabel(field: String): String {
    val labelResource = RouteRuleMatcherLabelResources[field] ?: R.string.common_unknown
    return hurgeOptionLabel(stringResource(labelResource), field)
}

@Composable
private fun routeRuleMatchChipLabel(
    match: RouteRuleCardMatch,
    referenceLabels: Map<String, String>,
    unavailableLabel: String,
): String {
    if (match.field == "all") {
        return stringResource(R.string.routing_match_all)
    }
    if (match.field == "logical") {
        val modeLabel = stringResource(
            if (match.values.firstOrNull() == HurgeRouteRuleLogicalModeOr) {
                R.string.routing_logical_mode_or_short
            } else {
                R.string.routing_logical_mode_and_short
            },
        )
        val count = match.values.getOrNull(1)?.toIntOrNull() ?: 0
        val conditionCount = pluralStringResource(
            R.plurals.routing_condition_count,
            count,
            count,
        )
        return stringResource(R.string.routing_logical_summary, modeLabel, conditionCount)
    }

    val label = match.officialFieldName?.let { field ->
        routeRuleMatcherLabel(field)
    } ?: stringResource(R.string.common_unknown)
    val values = match.values.take(2).map { value ->
        routeRuleMatchValueLabel(
            field = match.field,
            value = value,
            referenceLabels = referenceLabels,
            unavailableLabel = unavailableLabel,
        )
    }
    return if (values.isEmpty()) {
        label
    } else {
        stringResource(R.string.routing_match_summary, label, values.joinToString(", "))
    }
}

@Composable
private fun routeRuleMatchValueLabel(
    field: String,
    value: String,
    referenceLabels: Map<String, String>,
    unavailableLabel: String,
): String = when (field) {
    in DnsConfigurationMatchFields -> mapDnsConfigurationTags(listOf(value)) { tag ->
        app.visibleManagedReference(tag, referenceLabels, unavailableLabel)
    }.single()
    "inbound",
    "rule_set",
    "preferred_by",
    -> app.visibleManagedReference(value, referenceLabels, unavailableLabel)
    "protocol" -> hurgeProtocolChoices().toMap()[value] ?: value
    "ip_version" -> hurgeOptionLabel(
        stringResource(
            if (value == "4") R.string.common_ipv4 else R.string.common_ipv6,
        ),
        value,
    )
    "network" -> hurgeOptionLabel(
        stringResource(
            when (value) {
                "tcp" -> R.string.common_tcp
                "udp" -> R.string.common_udp
                else -> R.string.routing_network_icmp
            },
        ),
        value,
    )
    "network_type" -> hurgeOptionLabel(
        stringResource(
            when (value) {
                "wifi" -> R.string.routing_network_type_wifi
                "cellular" -> R.string.routing_network_type_cellular
                "ethernet" -> R.string.routing_network_type_ethernet
                else -> R.string.routing_network_type_other
            },
        ),
        value,
    )
    else -> value
}

@Composable
private fun routeRuleMatchSummary(rule: HurgeRouteRuleState): String {
    if (rule.type == HurgeRouteRuleTypeLogical) {
        val modeLabel = stringResource(
            if (rule.logicalMode == HurgeRouteRuleLogicalModeOr) {
                R.string.routing_logical_mode_or_short
            } else {
                R.string.routing_logical_mode_and_short
            },
        )
        val conditionCount = pluralStringResource(
            R.plurals.routing_condition_count,
            rule.logicalRules.size,
            rule.logicalRules.size,
        )
        return stringResource(R.string.routing_logical_summary, modeLabel, conditionCount)
    }
    val count = rule.matcherCount()
    return if (count == 0) {
        stringResource(R.string.routing_match_all)
    } else {
        pluralStringResource(R.plurals.routing_match_count, count, count)
    }
}

private fun HurgeRouteRuleState.matcherCount(): Int =
    routeRuleCardMatches().count { it.field != "all" && it.field != "logical" }

private fun <T> List<T>.toggle(value: T): List<T> =
    if (value in this) filterNot { item -> item == value } else this + value
