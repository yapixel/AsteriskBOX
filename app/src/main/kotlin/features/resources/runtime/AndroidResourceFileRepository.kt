// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.resources.runtime

import android.content.Context
import android.net.Uri
import app.AppState
import app.CustomResourceFileState
import app.R
import app.ResourceFileKind
import app.ResourceFileUpdateSource
import app.ResourceFilesStatus
import app.urlFor
import engine.atpd.AtpdRuntimePaths
import engine.honk.config.validateHurgeConfiguration
import engine.honk.runtime.HonkRuntimeRepository
import features.resources.InvalidSingBoxJsonRuleSetException
import features.resources.ResourceFileUpdateOptions
import features.resources.ResourceTextEditorSnapshot
import features.resources.ResourceTextFileOrigin
import features.resources.isDirectCidrResource
import features.resources.isEditableResource
import features.resources.isHostsResource
import features.resources.isSingBoxJsonRuleSet
import features.resources.requireValidCidrResource
import features.resources.requireValidHostsResource
import features.resources.requireValidJsonRuleSetStructure
import features.resources.resourceTextEditorSnapshot
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import system.AndroidRootShellGateway
import system.RootShellGateway
import system.ShellExecOptions
import utils.shellQuote
import features.resources.runtime.writeResourceAtomically as writeAtomically

internal class AndroidResourceFileRepository(
    context: Context,
    private val currentAppState: () -> AppState,
    private val rootShell: RootShellGateway = AndroidRootShellGateway(),
    private val honkRuntime: () -> HonkRuntimeRepository? = { null },
) {
    private val appContext = context.applicationContext
    private val store = AndroidResourceFileStore(appContext)
    private val downloader = AndroidResourceFileDownloader()
    private val customResourceMutationLock = Any()

    suspend fun status(customResourceFiles: List<CustomResourceFileState> = emptyList()): ResourceFilesStatus =
        withContext(Dispatchers.IO) {
            store.status(customResourceFiles)
        }

    suspend fun readCidrText(kind: ResourceFileKind): String = withContext(Dispatchers.IO) {
        require(kind.isDirectCidrResource())
        store.file(kind).readText()
    }

    suspend fun saveCidrText(kind: ResourceFileKind, original: String, content: String) =
        withContext(Dispatchers.IO) {
            requireValidCidrResource(kind, content)
            val target = store.file(kind)
            writeAtomically(target) { output ->
                if (!target.isFile || target.readText() != original) {
                    throw ResourceFileChangedException(target.name)
                }
                output.write(content.toByteArray())
            }
        }

    suspend fun restoreBundledDefaults(resourceFileSource: Int): ResourceFilesStatus = withContext(Dispatchers.IO) {
        store.restoreBundledDefaults(resourceFileSource)
        syncAllGeodataToHurgeDataDir()
        synchronized(customResourceMutationLock) {
            store.restoreBundledCustomRuleSets(currentAppState().customResourceFiles)
        }
        store.currentStatus(currentAppState().customResourceFiles)
    }

    suspend fun deleteCustom(
        customFile: CustomResourceFileState,
        customResourceFiles: List<CustomResourceFileState>,
    ): ResourceFilesStatus = withContext(Dispatchers.IO) {
        synchronized(customResourceMutationLock) {
            store.deleteCustom(customFile)
        }
        store.currentStatus(customResourceFiles)
    }

    suspend fun renameCustom(
        previousFile: CustomResourceFileState,
        customFile: CustomResourceFileState,
        customResourceFiles: List<CustomResourceFileState>,
    ): ResourceFilesStatus = withContext(Dispatchers.IO) {
        synchronized(customResourceMutationLock) {
            val source = store.file(previousFile)
            val target = store.file(customFile)
            if (source.absolutePath != target.absolutePath) {
                val candidate = store.stageCustomCandidate(customFile, source)
                publishCustomCandidate(
                    customFile = customFile,
                    candidate = candidate,
                    requireCurrentMetadata = false,
                    expectedLiveFile = previousFile,
                )
                try {
                    requireCurrentCustomFile(previousFile, currentAppState())
                    store.deleteCustom(previousFile)
                } catch (error: Throwable) {
                    val _ = runCatching { store.deleteCustom(customFile) }
                    throw error
                }
            }
        }
        store.currentStatus(customResourceFiles)
    }

    suspend fun update(
        source: ResourceFileUpdateSource,
        options: ResourceFileUpdateOptions,
        customResourceFiles: List<CustomResourceFileState> = emptyList(),
    ): ResourceFilesStatus = withContext(Dispatchers.IO) {
        val status = updateTargets(
            downloads = ResourceFileKind.entries.mapNotNull { kind -> kind.toDownloadTargetOrNull(source) } +
                customResourceFiles.mapNotNull { customFile -> customFile.toDownloadTargetOrNull() },
            options = options,
            customResourceFiles = customResourceFiles,
        )
        triggerHonkGeodataRefreshIfRunning()
        status
    }

    suspend fun update(
        kind: ResourceFileKind,
        source: ResourceFileUpdateSource,
        options: ResourceFileUpdateOptions,
        customResourceFiles: List<CustomResourceFileState> = emptyList(),
    ): ResourceFilesStatus = withContext(Dispatchers.IO) {
        val status = updateTargets(
            downloads = listOfNotNull(kind.toDownloadTargetOrNull(source)),
            options = options,
            customResourceFiles = customResourceFiles,
        )
        if (kind.isGeodataKind()) {
            triggerHonkGeodataRefreshIfRunning()
        }
        status
    }

    suspend fun updateCustom(
        customFile: CustomResourceFileState,
        options: ResourceFileUpdateOptions,
        customResourceFiles: List<CustomResourceFileState> = emptyList(),
    ): ResourceFilesStatus = withContext(Dispatchers.IO) {
        updateTargets(
            downloads = listOfNotNull(customFile.toDownloadTargetOrNull()),
            options = options,
            customResourceFiles = customResourceFiles,
        )
    }

    suspend fun updateCustomBatch(
        customFiles: List<CustomResourceFileState>,
        options: ResourceFileUpdateOptions,
        allCustomResourceFiles: List<CustomResourceFileState> = emptyList(),
    ): ResourceFilesStatus = withContext(Dispatchers.IO) {
        updateTargets(
            downloads = customFiles.mapNotNull { customFile -> customFile.toDownloadTargetOrNull() },
            options = options,
            customResourceFiles = allCustomResourceFiles,
            continueAfterFailure = true,
        )
    }

    private suspend fun updateTargets(
        downloads: List<ResourceFileDownloadTarget>,
        options: ResourceFileUpdateOptions,
        customResourceFiles: List<CustomResourceFileState>,
        continueAfterFailure: Boolean = false,
    ): ResourceFilesStatus {
        if (downloads.isEmpty()) {
            return store.currentStatus(customResourceFiles)
        }
        store.dataDir.mkdirs()
        AndroidResourceFileDownloadCancellation.begin()
        currentCoroutineContext().ensureActive()
        val notifier = AndroidResourceFileDownloadNotifier(appContext)
        val downloadProxy = options.toHttpProxy()
        if (downloadProxy != null) {
            AndroidResourceFileLogger.info(
                "Resource file update will use local proxy ${downloadProxy.host}:${downloadProxy.port}",
            )
        }
        suspend fun downloadOnly(indexed: IndexedValue<ResourceFileDownloadTarget>) {
            val index = indexed.index
            val download = indexed.value
            val workingFile = download.candidateFactory?.invoke() ?: download.targetFile
            try {
                notifier.showProgress(download.displayName, progress = null, force = true)
                downloader.download(download.url, workingFile, downloadProxy) { downloadedBytes, totalBytes ->
                    notifier.showProgress(
                        fileName = download.displayName,
                        progress = overallProgress(
                            fileIndex = index,
                            fileCount = downloads.size,
                            downloadedBytes = downloadedBytes,
                            totalBytes = totalBytes,
                        ),
                    )
                }
                download.publishCandidate?.invoke(workingFile) ?: download.afterSaved?.invoke()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                if (error is AndroidResourceFileDownloadCancelledException) throw error
                throw ResourceFileDownloadFailedException(download.displayName, error)
            } finally {
                if (download.candidateFactory != null) workingFile.delete()
            }
        }
        val indexedDownloads = downloads.withIndex().toList()
        val result = runCatching {
            if (continueAfterFailure) {
                val batchResult = runResourceFileBatch(indexedDownloads) { indexed ->
                    kotlinx.coroutines.runBlocking { downloadOnly(indexed) }
                }
                if (batchResult.failures.isNotEmpty()) {
                    throw ResourceFileBatchDownloadFailedException(
                        succeededFileNames = batchResult.succeeded.map { indexed -> indexed.value.displayName },
                        failures = batchResult.failures.map { failure ->
                            ResourceFileBatchDownloadFailure(
                                fileName = failure.target.value.displayName,
                                error = failure.error,
                            )
                        },
                    )
                }
            } else {
                indexedDownloads.forEach { indexed -> downloadOnly(indexed) }
            }
            store.currentStatus(customResourceFiles)
        }
        result.onSuccess {
            val _ = runCatching { notifier.dismiss() }
        }.onFailure { error ->
            when (error) {
                is CancellationException -> throw error
                is AndroidResourceFileDownloadCancelledException -> {
                    AndroidResourceFileLogger.info("Resource file update cancelled")
                    val _ = runCatching { notifier.dismiss() }
                }
                else -> {
                    AndroidResourceFileLogger.error("Failed to update resource files", error)
                    val _ = runCatching { notifier.showFailed(error.message ?: error::class.simpleName.orEmpty()) }
                }
            }
        }
        return result.getOrElse { error ->
            if (error is CancellationException) throw error
            if (error is AndroidResourceFileDownloadCancelledException) {
                throw AndroidResourceFileDownloadCancelledException(
                    appContext.getString(R.string.resource_file_download_notification_cancelled),
                )
            }
            throw error
        }
    }

    private fun CustomResourceFileState.toDownloadTargetOrNull(): ResourceFileDownloadTarget? {
        val target = store.file(this)
        if (ResourceFileKind.entries.any { kind -> kind.fileName == target.name }) return null
        val updateUrl = url.trim()
        if (updateUrl.isBlank()) return null
        if (!name.isEditableResource()) {
            return ResourceFileDownloadTarget(
                displayName = name,
                url = updateUrl,
                targetFile = target,
            )
        }
        val expectedTargetRevision = target.resourceFileRevision()
        return ResourceFileDownloadTarget(
            displayName = name,
            url = updateUrl,
            targetFile = target,
            candidateFactory = { store.createCustomDownloadCandidate(this) },
            publishCandidate = { candidate ->
                publishCustomCandidate(
                    customFile = this,
                    candidate = candidate,
                    expectedTargetRevision = expectedTargetRevision,
                )
            },
        )
    }

    private fun ResourceFileKind.toDownloadTargetOrNull(source: ResourceFileUpdateSource): ResourceFileDownloadTarget? {
        val updateUrl = source.urlFor(this)?.trim().orEmpty()
        if (updateUrl.isBlank()) return null
        val targetFile = store.file(this)
        return ResourceFileDownloadTarget(
            displayName = displayName,
            url = updateUrl,
            targetFile = targetFile,
            afterSaved = {
                if (isGeodataKind() && targetFile.isFile && targetFile.length() > 0L) {
                    syncGeodataFileToHurgeDataDir(fileName, targetFile)
                }
            },
        )
    }

    suspend fun replaceCustom(
        customFile: CustomResourceFileState,
        uri: Uri,
        customResourceFiles: List<CustomResourceFileState> = emptyList(),
    ): ResourceFilesStatus = withContext(Dispatchers.IO) {
        if (customFile.name.isEditableResource()) {
            val expectedTargetRevision = store.file(customFile).resourceFileRevision()
            publishCustomCandidate(
                customFile = customFile,
                candidate = store.stageCustomCandidate(customFile, uri),
                expectedTargetRevision = expectedTargetRevision,
            )
        } else {
            store.replaceCustom(customFile, uri)
        }
        store.currentStatus(customResourceFiles)
    }

    suspend fun readCustomText(
        customFile: CustomResourceFileState,
    ): ResourceTextEditorSnapshot = withContext(Dispatchers.IO) {
        require(customFile.name.isEditableResource()) { "${customFile.name} is not an editable resource" }
        resourceTextEditorSnapshot(store.readCustomTextOrNull(customFile), customFile.name)
    }

    suspend fun saveCustomText(
        customFile: CustomResourceFileState,
        content: String,
        expectedOrigin: ResourceTextFileOrigin,
    ): ResourceFilesStatus = withContext(Dispatchers.IO) {
        require(customFile.name.isEditableResource()) { "${customFile.name} is not an editable resource" }
        val liveFiles = currentAppState().customResourceFiles
        publishCustomCandidate(
            customFile = customFile,
            candidate = store.stageCustomCandidate(customFile, content),
            expectedTargetRevision = expectedOrigin.expectedResourceFileRevision(),
        )
        store.currentStatus(liveFiles)
    }

    suspend fun replace(
        kind: ResourceFileKind,
        uri: Uri,
        customResourceFiles: List<CustomResourceFileState> = emptyList(),
    ): ResourceFilesStatus = withContext(Dispatchers.IO) {
        store.replace(kind, uri)
        if (kind.isGeodataKind()) {
            syncGeodataFileToHurgeDataDir(kind.fileName, store.file(kind))
            triggerHonkGeodataRefreshIfRunning()
        }
        store.currentStatus(customResourceFiles)
    }

    suspend fun restoreBundled(
        kind: ResourceFileKind,
        customResourceFiles: List<CustomResourceFileState> = emptyList(),
    ): ResourceFilesStatus = withContext(Dispatchers.IO) {
        store.restoreBundled(kind)
        if (kind.isGeodataKind()) {
            syncGeodataFileToHurgeDataDir(kind.fileName, store.file(kind))
            triggerHonkGeodataRefreshIfRunning()
        }
        store.currentStatus(customResourceFiles)
    }

    private suspend fun syncAllGeodataToHurgeDataDir() {
        for (kind in listOf(ResourceFileKind.GeositeDat, ResourceFileKind.GeoipDat)) {
            val file = store.file(kind)
            if (file.isFile && file.length() > 0L) {
                syncGeodataFileToHurgeDataDir(kind.fileName, file)
            }
        }
    }

    private suspend fun syncGeodataFileToHurgeDataDir(fileName: String, sourceFile: File) {
        if (!sourceFile.isFile || !rootShell.hasRootAccess()) return
        val destPath = "${AtpdRuntimePaths.DATA_DIR}/$fileName"
        val tmpPath = "$destPath.tmp"
        val script = buildString {
            appendLine("(")
            appendLine("set -eu")
            appendLine("mkdir -p ${AtpdRuntimePaths.DATA_DIR.shellQuote()}")
            appendLine("chmod 0755 ${AtpdRuntimePaths.DATA_DIR.shellQuote()}")
            appendLine("cp -f ${sourceFile.absolutePath.shellQuote()} ${tmpPath.shellQuote()}")
            appendLine("chmod 0644 ${tmpPath.shellQuote()}")
            appendLine("mv -f ${tmpPath.shellQuote()} ${destPath.shellQuote()}")
            appendLine(")")
        }.trimEnd()
        runCatching {
            rootShell.exec(script, ShellExecOptions(logFailure = false))
        }.onFailure { error ->
            AndroidResourceFileLogger.warn("Failed to sync $fileName to ${AtpdRuntimePaths.DATA_DIR}", error)
        }
    }

    private suspend fun triggerHonkGeodataRefreshIfRunning() {
        if (!currentAppState().proxyRunning) return
        val client = honkRuntime()?.currentClient() ?: return
        runCatching {
            client.updateGeodata()
        }.onFailure { error ->
            if (error is CancellationException) throw error
            AndroidResourceFileLogger.warn("Failed to notify honk geodata update", error)
        }
    }

    private fun ResourceFileKind.isGeodataKind(): Boolean =
        this == ResourceFileKind.GeositeDat || this == ResourceFileKind.GeoipDat

    private fun publishCustomCandidate(
        customFile: CustomResourceFileState,
        candidate: File,
        requireCurrentMetadata: Boolean = true,
        expectedTargetRevision: ResourceFileRevision? = null,
        expectedLiveFile: CustomResourceFileState? = if (requireCurrentMetadata) customFile else null,
    ) {
        synchronized(customResourceMutationLock) {
            val target = store.file(customFile)
            publishValidatedResourceCandidate(
                candidate = candidate,
                target = target,
                mode = expectedTargetRevision.publicationMode(),
                allowEmpty = customFile.name.isHostsResource(),
            ) { stagedFile ->
                expectedLiveFile?.let { expected ->
                    requireCurrentCustomFile(expected, currentAppState())
                }
                val validationState = if (requireCurrentMetadata) {
                    currentAppState()
                } else {
                    val expected = checkNotNull(expectedLiveFile)
                    val liveState = currentAppState()
                    requireCurrentCustomFile(expected, liveState)
                    liveState.copy(
                        customResourceFiles = liveState.customResourceFiles.map { liveFile ->
                            if (liveFile.id == expected.id) customFile else liveFile
                        },
                    )
                }
                expectedTargetRevision?.let { expected ->
                    requireResourceFileRevisionUnchanged(target, expected)
                }
                if (customFile.name.isSingBoxJsonRuleSet()) {
                    requireValidJsonRuleSetStructure(stagedFile.readText())
                }
                if (customFile.name.isHostsResource()) {
                    requireValidHostsResource(stagedFile.readText())
                }
                try {
                    validateHurgeConfiguration(
                        context = appContext,
                        state = validationState,
                    )
                } catch (error: Throwable) {
                    if (!customFile.name.isSingBoxJsonRuleSet()) throw error
                    throw InvalidSingBoxJsonRuleSetException(error)
                }
                expectedLiveFile?.let { expected ->
                    requireCurrentCustomFile(expected, currentAppState())
                }
            }
        }
    }

    private fun requireCurrentCustomFile(
        customFile: CustomResourceFileState,
        state: AppState,
    ) {
        check(state.customResourceFiles.any { liveFile -> liveFile == customFile }) {
            "${customFile.name} is no longer the current resource file"
        }
    }
}

private fun ResourceFileRevision?.publicationMode(): ResourceFilePublicationMode {
    return if (this?.exists == false) {
        ResourceFilePublicationMode.CreateNew
    } else {
        ResourceFilePublicationMode.Replace
    }
}

private data class ResourceFileDownloadTarget(
    val displayName: String,
    val url: String,
    val targetFile: File,
    val afterSaved: (suspend () -> Unit)? = null,
    val candidateFactory: (() -> File)? = null,
    val publishCandidate: ((File) -> Unit)? = null,
)

private class ResourceFileDownloadFailedException(
    fileName: String,
    cause: Throwable,
) : RuntimeException("$fileName: ${cause.message ?: cause::class.simpleName.orEmpty()}", cause)
