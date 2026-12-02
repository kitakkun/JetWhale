package com.kitakkun.jetwhale.host.settings

import com.kitakkun.jetwhale.host.architecture.PresenterContext
import com.kitakkun.jetwhale.host.architecture.ScreenContext
import com.kitakkun.jetwhale.host.model.ActivateSslCertificateMutationKey
import com.kitakkun.jetwhale.host.model.AdbAutoPortMappingMutationKey
import com.kitakkun.jetwhale.host.model.AppColorSchemeMutationKey
import com.kitakkun.jetwhale.host.model.AppLanguageMutationKey
import com.kitakkun.jetwhale.host.model.AppQaShownInSidebarMutationKey
import com.kitakkun.jetwhale.host.model.AppQaShownInSidebarSubscriptionKey
import com.kitakkun.jetwhale.host.model.AppearanceSettingsSubscriptionKey
import com.kitakkun.jetwhale.host.model.CancelHostUpdateDownloadMutationKey
import com.kitakkun.jetwhale.host.model.CancelPluginInstallMutationKey
import com.kitakkun.jetwhale.host.model.CheckForHostUpdateMutationKey
import com.kitakkun.jetwhale.host.model.CheckForUpdatesOnStartupMutationKey
import com.kitakkun.jetwhale.host.model.DebugServerSettingsMutationKey
import com.kitakkun.jetwhale.host.model.DeleteSslCertificateMutationKey
import com.kitakkun.jetwhale.host.model.DiagnosticsQueryKey
import com.kitakkun.jetwhale.host.model.DismissPluginInstallMutationKey
import com.kitakkun.jetwhale.host.model.DownloadHostUpdateMutationKey
import com.kitakkun.jetwhale.host.model.FailedPluginJarPathsSubscriptionKey
import com.kitakkun.jetwhale.host.model.FollowAiOperationMutationKey
import com.kitakkun.jetwhale.host.model.GenerateSslCertificateMutationKey
import com.kitakkun.jetwhale.host.model.HostUpdateStateSubscriptionKey
import com.kitakkun.jetwhale.host.model.HostVersionInfo
import com.kitakkun.jetwhale.host.model.LoadedPluginsMetaDataSubscriptionKey
import com.kitakkun.jetwhale.host.model.LogCaptureService
import com.kitakkun.jetwhale.host.model.McpHostGroupPermissionMutationKey
import com.kitakkun.jetwhale.host.model.McpPermissionsSnapshotSubscriptionKey
import com.kitakkun.jetwhale.host.model.McpPluginInspectPermissionMutationKey
import com.kitakkun.jetwhale.host.model.McpPluginInteractPermissionMutationKey
import com.kitakkun.jetwhale.host.model.McpPluginToolPermissionMutationKey
import com.kitakkun.jetwhale.host.model.McpServerPortMutationKey
import com.kitakkun.jetwhale.host.model.McpServerStatusSubscriptionKey
import com.kitakkun.jetwhale.host.model.PluginInstallJobsSubscriptionKey
import com.kitakkun.jetwhale.host.model.PluginInstallMutationKey
import com.kitakkun.jetwhale.host.model.RestartToUpdateMutationKey
import com.kitakkun.jetwhale.host.model.ServerStatusSubscriptionKey
import com.kitakkun.jetwhale.host.model.SettingsSubscriptionKey
import com.kitakkun.jetwhale.host.model.SignPluginTrustRegistryMutationKey
import com.kitakkun.jetwhale.host.model.SignPluginTrustRegistrySubscriptionKey
import com.kitakkun.jetwhale.host.model.SslCertificatesSubscriptionKey
import com.kitakkun.jetwhale.host.model.StartPluginInstallMutationKey
import com.kitakkun.jetwhale.host.model.TrustPluginMutationKey
import com.kitakkun.jetwhale.host.model.TryHostVersionAgainMutationKey
import com.kitakkun.jetwhale.host.model.UntrustedPluginJarPathsSubscriptionKey
import dev.zacsweers.metro.Inject

/**
 * Presenter-role context shared by the settings sub-presenters. Settings is a single screen
 * with a segmented menu, so the presenter dependencies (mutations and the log capture
 * service) are aggregated here rather than per sub-presenter.
 */
@Inject
class SettingsPresenterContext(
    val appLanguageMutationKey: AppLanguageMutationKey,
    val appColorSchemeMutationKey: AppColorSchemeMutationKey,
    val adbAutoPortMappingMutationKey: AdbAutoPortMappingMutationKey,
    val debugServerSettingsMutationKey: DebugServerSettingsMutationKey,
    val mcpServerPortMutationKey: McpServerPortMutationKey,
    val mcpHostGroupPermissionMutationKey: McpHostGroupPermissionMutationKey,
    val mcpPluginInspectPermissionMutationKey: McpPluginInspectPermissionMutationKey,
    val mcpPluginInteractPermissionMutationKey: McpPluginInteractPermissionMutationKey,
    val mcpPluginToolPermissionMutationKey: McpPluginToolPermissionMutationKey,
    val pluginInstallMutationKey: PluginInstallMutationKey,
    val startPluginInstallMutationKey: StartPluginInstallMutationKey,
    val cancelPluginInstallMutationKey: CancelPluginInstallMutationKey,
    val dismissPluginInstallMutationKey: DismissPluginInstallMutationKey,
    val trustPluginMutationKey: TrustPluginMutationKey,
    val signPluginTrustRegistryMutationKey: SignPluginTrustRegistryMutationKey,
    val followAiOperationMutationKey: FollowAiOperationMutationKey,
    val appQaShownInSidebarMutationKey: AppQaShownInSidebarMutationKey,
    val checkForUpdatesOnStartupMutationKey: CheckForUpdatesOnStartupMutationKey,
    val checkForHostUpdateMutationKey: CheckForHostUpdateMutationKey,
    val downloadHostUpdateMutationKey: DownloadHostUpdateMutationKey,
    val cancelHostUpdateDownloadMutationKey: CancelHostUpdateDownloadMutationKey,
    val restartToUpdateMutationKey: RestartToUpdateMutationKey,
    val tryHostVersionAgainMutationKey: TryHostVersionAgainMutationKey,
    val hostVersionInfo: HostVersionInfo,
    val generateSslCertificateMutationKey: GenerateSslCertificateMutationKey,
    val activateSslCertificateMutationKey: ActivateSslCertificateMutationKey,
    val deleteSslCertificateMutationKey: DeleteSslCertificateMutationKey,
    val logCaptureService: LogCaptureService,
) : PresenterContext

/**
 * Screen-role context: the subscription/query keys consumed by the sub-Roots, plus the
 * presenter context held by composition (has-a).
 */
@Inject
class SettingsScreenContext(
    val settingsSubscriptionKey: SettingsSubscriptionKey,
    val mcpPermissionsSnapshotSubscriptionKey: McpPermissionsSnapshotSubscriptionKey,
    val appearanceSettingsSubscriptionKey: AppearanceSettingsSubscriptionKey,
    val diagnosticsQueryKey: DiagnosticsQueryKey,
    val loadedPluginsMetaDataSubscriptionKey: LoadedPluginsMetaDataSubscriptionKey,
    val failedPluginJarPathsSubscriptionKey: FailedPluginJarPathsSubscriptionKey,
    val untrustedPluginJarPathsSubscriptionKey: UntrustedPluginJarPathsSubscriptionKey,
    val signPluginTrustRegistrySubscriptionKey: SignPluginTrustRegistrySubscriptionKey,
    val pluginInstallJobsSubscriptionKey: PluginInstallJobsSubscriptionKey,
    val serverStatusSubscriptionKey: ServerStatusSubscriptionKey,
    val mcpServerStatusSubscriptionKey: McpServerStatusSubscriptionKey,
    val sslCertificatesSubscriptionKey: SslCertificatesSubscriptionKey,
    val hostUpdateStateSubscriptionKey: HostUpdateStateSubscriptionKey,
    val appQaShownInSidebarSubscriptionKey: AppQaShownInSidebarSubscriptionKey,
    val presenterContext: SettingsPresenterContext,
) : ScreenContext
