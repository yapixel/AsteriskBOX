// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app

import android.net.Uri
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.effects.AppUpdateSynchronizer
import app.effects.ProxyStatusSynchronizer
import app.effects.ResourceFileSynchronizer
import app.effects.RootBootScriptSynchronizer
import app.effects.HurgeRuntimeSynchronizer
import data.backup.AndroidAppBackupDocumentGateway
import data.backup.AppBackupUseCase
import engine.proxy.ProxyServiceUseCase
import features.logs.AndroidCoreLogRepository
import features.logs.AndroidLogcatRepository
import features.resources.ResourceFileUseCase
import features.settings.locale.ProvideAppLanguage
import system.AndroidPackageProvider
import system.AndroidRootShellGateway
import system.AndroidUserSpaceProvider
import system.currentSystemUiSnapshot
import ui.AppTheme
import ui.feedback.AndroidToastTipNotifier
import ui.keyColorFor
import ui.theme.LocalAsteriskSurfaceStyle
import ui.theme.rememberAsteriskSurfaceStyle

@Composable
fun App(
    padding: PaddingValues = PaddingValues(0.dp),
    qrCodeScanner: suspend () -> String?,
    resourceFilePicker: suspend () -> Uri?,
    backupFilePicker: suspend () -> Uri?,
    backupFileCreator: suspend (String) -> Uri?,
    logFileCreator: suspend (String) -> Uri?,
    outboundShareFileCreator: suspend (String) -> Uri?,
    requestConnectionOverlayPermission: () -> Boolean,
) {
    val appContext = LocalContext.current.applicationContext
    val systemUiSnapshot = appContext.currentSystemUiSnapshot()
    val application = appContext as AsteriskApplication
    val appScope = application.appScope
    val rootAccess = remember { AndroidRootShellGateway() }
    val stateStore = remember(application) { application.stateStore }
    val userSpaces = remember(appContext, rootAccess) {
        AndroidUserSpaceProvider(
            context = appContext,
            rootAccess = rootAccess,
        )
    }
    val packageCatalog = remember(appContext, rootAccess, userSpaces) {
        AndroidPackageProvider(
            context = appContext,
            rootAccess = rootAccess,
            userSpaces = userSpaces,
        )
    }
    val honkRuntime = application.honkRuntime
    val resourceFileUseCase = remember(appContext, resourceFilePicker, rootAccess, stateStore, honkRuntime) {
        ResourceFileUseCase(
            context = appContext,
            resourceFilePicker = resourceFilePicker,
            currentAppState = { stateStore.state.value },
            rootShell = rootAccess,
            honkRuntime = { honkRuntime },
        )
    }
    val appBackupUseCase = remember(appContext, backupFilePicker, backupFileCreator) {
        AppBackupUseCase(
            gateway = AndroidAppBackupDocumentGateway(
                context = appContext,
                filePicker = backupFilePicker,
                fileCreator = backupFileCreator,
            ),
        )
    }
    val resourceFileUpdateCoordinator = application.resourceFileUpdateCoordinator
    val outboundSubscriptionUpdater =
        remember(application) { application.outboundSubscriptionUpdater }
    val atpdPublisher = application.atpdPublisher
    val atpdSupervisor = application.atpdSupervisor
    val outboundPingRuntime = remember(application) { application.outboundPingRuntime }
    val outboundRepository = remember(application) { application.outboundRepository }
    val outboundListProjectionCache = remember(application) { application.outboundListProjectionCache }
    val monitoring = application.monitoring
    val proxyEngine = remember(application) { application.proxyEngine }
    val proxyServiceUseCase = remember(proxyEngine) {
        ProxyServiceUseCase(proxyEngine)
    }
    val tipNotifier = remember(appContext) { AndroidToastTipNotifier(appContext) }
    LaunchedEffect(rootAccess, tipNotifier) {
        if (!rootAccess.hasRootAccess()) {
            tipNotifier.show(appContext.getString(R.string.settings_root_required))
        }
    }
    val services = remember(
        appScope,
        atpdPublisher,
        atpdSupervisor,
        honkRuntime,
        proxyEngine,
        rootAccess,
        userSpaces,
        packageCatalog,
        resourceFileUseCase,
        resourceFileUpdateCoordinator,
        appBackupUseCase,
        outboundSubscriptionUpdater,
        qrCodeScanner,
        resourceFilePicker,
        outboundPingRuntime,
        outboundRepository,
        outboundListProjectionCache,
        monitoring,
        proxyServiceUseCase,
        requestConnectionOverlayPermission,
        tipNotifier,
        logFileCreator,
        outboundShareFileCreator,
    ) {
        AppServices(
            appScope = appScope,
            homeServiceOperationState = application.homeServiceOperationState,
            atpdPublisher = atpdPublisher,
            atpdSupervisor = atpdSupervisor,
            honkRuntime = honkRuntime,
            proxyEngine = proxyEngine,
            rootAccess = rootAccess,
            userSpaces = userSpaces,
            packageCatalog = packageCatalog,
            resourceFileUseCase = resourceFileUseCase,
            resourceFileUpdateCoordinator = resourceFileUpdateCoordinator,
            appBackupUseCase = appBackupUseCase,
            outboundSubscriptionUpdater = outboundSubscriptionUpdater,
            subscriptionInstallConfig = application.subscriptionInstallConfig,
            qrCodeScanner = qrCodeScanner,
            importFilePicker = resourceFilePicker,
            outboundPingRuntime = outboundPingRuntime,
            outboundRepository = outboundRepository,
            outboundListProjectionCache = outboundListProjectionCache,
            monitoring = monitoring,
            connectionMonitorOverlay = application.connectionMonitorOverlay,
            proxyServiceUseCase = proxyServiceUseCase,
            requestConnectionOverlayPermission = requestConnectionOverlayPermission,
            tipNotifier = tipNotifier,
            logFileCreator = logFileCreator,
            outboundShareFileCreator = outboundShareFileCreator,
            coreLogRepository = AndroidCoreLogRepository,
            logcatRepository = AndroidLogcatRepository,
        )
    }
    val chromeState by stateStore.collectAppChromeState()
    val updateAppState: ((AppState) -> AppState) -> Unit = remember(stateStore) {
        { transform -> stateStore.update(transform) }
    }
    val keyColor = keyColorFor(chromeState.seedIndex)
    ProxyStatusSynchronizer(
        stateStore = stateStore,
        proxyEngine = proxyEngine,
        updateAppState = updateAppState,
    )
    HurgeRuntimeSynchronizer(
        stateStore = stateStore,
        hurgeRuntimeLifecycle = application.hurgeRuntimeLifecycle,
    )
    ResourceFileSynchronizer(
        resourceFileUseCase = resourceFileUseCase,
        stateStore = stateStore,
    )
    RootBootScriptSynchronizer(
        stateStore = stateStore,
        proxyEngine = proxyEngine,
    )
    AppUpdateSynchronizer(
        stateStore = stateStore,
    )

    ProvideAppLanguage(
        languageMode = chromeState.languageMode,
        systemLocale = systemUiSnapshot.locale,
    ) {
        AppTheme(
            colorMode = chromeState.colorMode,
            keyColor = keyColor,
            systemDark = systemUiSnapshot.isDark,
        ) {
            CompositionLocalProvider(
                LocalAsteriskSurfaceStyle provides rememberAsteriskSurfaceStyle(chromeState.glassEffect),
                LocalAppStateStore provides stateStore,
                LocalAppChromeState provides chromeState,
                LocalUpdateAppState provides updateAppState,
                LocalAppServices provides services,
            ) {
                AppContent(padding = padding)
            }
        }
    }
}
