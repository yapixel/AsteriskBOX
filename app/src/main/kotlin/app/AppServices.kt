// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app

import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import data.backup.AppBackupUseCase
import engine.atpd.AtpdPublisher
import engine.atpd.AtpdSupervisorController
import engine.honk.runtime.HonkRuntimeRepository
import engine.proxy.AndroidProxyEngine
import engine.proxy.ProxyServiceUseCase
import features.home.HomeServiceOperationState
import features.logs.CoreLogRepository
import features.monitoring.MonitoringRepository
import features.monitoring.overlay.ConnectionMonitorOverlay
import features.outbound.OutboundListProjectionCache
import features.outbound.OutboundPingRuntimeRepository
import features.outbound.OutboundRepository
import features.resources.ResourceFileUpdateCoordinator
import features.resources.ResourceFileUseCase
import features.subscription.usecase.OutboundSubscriptionUpdater
import features.subscription.usecase.SubscriptionInstallConfigUseCase
import kotlinx.coroutines.CoroutineScope
import system.AndroidPackageProvider
import system.AndroidRootShellGateway
import system.AndroidUserSpaceProvider
import ui.feedback.AndroidToastTipNotifier

internal data class AppServices(
    val appScope: CoroutineScope,
    val homeServiceOperationState: HomeServiceOperationState,
    val atpdPublisher: AtpdPublisher,
    val atpdSupervisor: AtpdSupervisorController,
    val honkRuntime: HonkRuntimeRepository,
    val proxyEngine: AndroidProxyEngine,
    val rootAccess: AndroidRootShellGateway,
    val userSpaces: AndroidUserSpaceProvider,
    val packageCatalog: AndroidPackageProvider,
    val resourceFileUseCase: ResourceFileUseCase,
    val resourceFileUpdateCoordinator: ResourceFileUpdateCoordinator,
    val appBackupUseCase: AppBackupUseCase,
    val outboundSubscriptionUpdater: OutboundSubscriptionUpdater,
    val subscriptionInstallConfig: SubscriptionInstallConfigUseCase,
    val qrCodeScanner: suspend () -> String?,
    val importFilePicker: suspend () -> Uri?,
    val outboundPingRuntime: OutboundPingRuntimeRepository,
    val outboundRepository: OutboundRepository,
    val outboundListProjectionCache: OutboundListProjectionCache,
    val monitoring: MonitoringRepository,
    val connectionMonitorOverlay: ConnectionMonitorOverlay,
    val proxyServiceUseCase: ProxyServiceUseCase,
    val requestConnectionOverlayPermission: () -> Boolean,
    val tipNotifier: AndroidToastTipNotifier,
    val logFileCreator: suspend (String) -> Uri?,
    /** Creates the text document a group's share links are exported to. */
    val outboundShareFileCreator: suspend (String) -> Uri?,
    val coreLogRepository: CoreLogRepository,
    val logcatRepository: CoreLogRepository,
)

internal val LocalAppServices = staticCompositionLocalOf<AppServices> {
    error("LocalAppServices is not provided")
}
