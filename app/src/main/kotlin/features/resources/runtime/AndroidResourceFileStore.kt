// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.resources.runtime

import android.content.Context
import android.net.Uri
import app.AppState
import app.CustomResourceFileState
import app.CustomResourceFileStatus
import app.ResourceFileKind
import app.ResourceFileStatus
import app.ResourceFilesStatus
import features.resources.ResourceFileSourceDefault
import features.resources.bundledRuleSetOrNull
import features.resources.hasSingBoxRuleSetExtension
import features.resources.isHostsResource
import features.resources.isSupportedCustomResourceName
import features.resources.isSupportedResourceName
import features.resources.singBoxRuleSetFormatOrNull
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import system.getPackageInfoCompat
import features.resources.runtime.writeResourceAtomically as writeAtomically

internal class AndroidResourceFileStore(
    context: Context,
) {
    private val appContext = context.applicationContext
    val dataDir: File = appContext.singBoxResourceFilesDir()
    private val assetDirectory = ResourceAssetDirectory(dataDir)
    val assetsDir: File = assetDirectory.assetsDir

    fun status(customResourceFiles: List<CustomResourceFileState> = emptyList()): ResourceFilesStatus {
        return currentStatus(customResourceFiles)
    }

    fun currentStatus(customResourceFiles: List<CustomResourceFileState> = emptyList()): ResourceFilesStatus {
        return ResourceFilesStatus(
            resourceFiles = ResourceFileKind.entries.associateWith { kind -> file(kind).toStatus(kind) },
            customResourceFiles = scanCustomResources(customResourceFiles).map { customFile ->
                CustomResourceFileStatus(
                    file = customFile,
                    status = file(customFile).toStatus(),
                )
            },
        )
    }

    fun file(kind: ResourceFileKind): File = assetDirectory.file(kind.fileName)

    fun file(customFile: CustomResourceFileState): File {
        require(isSupportedCustomResourceName(customFile.name)) { "Unsupported resource: ${customFile.name}" }
        require(ResourceFileKind.entries.none { it.fileName == customFile.name }) {
            "Reserved resource name: ${customFile.name}"
        }
        return assetDirectory.file(customFile.name)
    }

    fun migrateRegistered(customResourceFiles: List<CustomResourceFileState>) {
        assetDirectory.migrateRegistered(
            ResourceFileKind.entries.map { it.fileName } +
                customResourceFiles.map { it.name },
            marker = File(appContext.noBackupFilesDir, "resource-assets-migration-v1"),
        )
    }

    fun scanCustomResources(customResourceFiles: List<CustomResourceFileState>): List<CustomResourceFileState> {
        val diskFiles = assetDirectory.scan(::isSupportedResourceName)
        val builtInNames = ResourceFileKind.entries.map { it.fileName }.toSet()
        val registered = customResourceFiles.filter {
            isSupportedCustomResourceName(it.name) && it.name !in builtInNames
        }.distinctBy { it.name }
        val knownNames = registered.map { it.name }.toSet() + ResourceFileKind.entries.map { it.fileName }
        var nextId = (customResourceFiles.maxOfOrNull { it.id } ?: 0) + 1
        return registered + diskFiles.filter { it.name !in knownNames }.map {
            CustomResourceFileState(id = nextId++, name = it.name, url = "")
        }
    }

    fun singBoxRuleSetFiles(customResourceFiles: List<CustomResourceFileState>): List<File> {
        val customFiles = customResourceFiles
            .filter { customFile -> customFile.name.hasSingBoxRuleSetExtension() }
            .map(::file)
        return customFiles
            .filter { resourceFile -> resourceFile.isFile && resourceFile.length() > 0L }
            .distinctBy { resourceFile -> resourceFile.absolutePath }
    }

    fun singBoxHostsFiles(
        customResourceFiles: List<CustomResourceFileState>,
        fileOverrides: Map<Int, File> = emptyMap(),
    ): Map<Int, File> = customResourceFiles
        .filter { it.name.isHostsResource() }
        .mapNotNull { resource ->
            val target = fileOverrides[resource.id] ?: file(resource)
            target.takeIf(File::isFile)?.let { resource.id to it }
        }.toMap()

    fun restoreBundledDefaults(resourceFileSource: Int = ResourceFileSourceDefault) {
        val bundledUpdatedAtMillis = appContext.packageUpdatedAtMillis()
        ResourceFileKind.entries.forEach { kind ->
            val target = file(kind)
            if (!target.needsBundledRestore(kind, resourceFileSource, bundledUpdatedAtMillis)) return@forEach
            if (!hasBundledFile(kind)) return@forEach
            runCatching { restoreBundled(kind) }
                .onFailure { error ->
                    AndroidResourceFileLogger.warn(
                        "Failed to restore bundled resource file: ${kind.fileName}",
                        error,
                    )
                }
        }
    }

    fun restoreBundledCustomRuleSets(customResourceFiles: List<CustomResourceFileState>) {
        val installedAtMillis = appContext.packageUpdatedAtMillis()
        if (installedAtMillis <= 0L) return
        val preferences = appContext.getSharedPreferences("bundled_rule_sets", Context.MODE_PRIVATE)
        if (preferences.getLong("installed_at", 0L) == installedAtMillis) return
        customResourceFiles.forEach { customFile ->
            val bundled = customFile.bundledRuleSetOrNull() ?: return@forEach
            dataDir.mkdirs()
            runCatching {
                appContext.assets.open("sing-box/${bundled.fileName}").use { input ->
                    writeAtomically(file(customFile)) { output -> input.copyTo(output) }
                }
            }
        }
        @Suppress("UseKtx")
        preferences.edit().putLong("installed_at", installedAtMillis).commit()
    }

    private fun hasBundledFile(kind: ResourceFileKind): Boolean {
        return runCatching {
            appContext.assets.open(kind.bundledAssetPath()).use { input -> input.read() >= 0 }
        }.getOrDefault(false)
    }

    private fun ResourceFileKind.bundledAssetPath(): String = "sing-box/$fileName"

    fun restoreBundled(kind: ResourceFileKind) {
        if (!hasBundledFile(kind)) return
        dataDir.mkdirs()
        appContext.assets.open(kind.bundledAssetPath()).use { input ->
            writeAtomically(file(kind)) { output -> input.copyTo(output) }
        }
    }

    fun replace(kind: ResourceFileKind, uri: Uri) {
        dataDir.mkdirs()
        appContext.contentResolver.openInputStream(uri)?.use { input ->
            writeAtomically(file(kind)) { output -> input.copyTo(output) }
        } ?: throw FileNotFoundException(uri.toString())
    }

    fun replaceCustom(customFile: CustomResourceFileState, uri: Uri) {
        val target = file(customFile)
        if (ResourceFileKind.entries.any { kind -> kind.fileName == target.name }) return
        dataDir.mkdirs()
        val replaceTempFile = assetDirectory.createCandidate("replace-")
        appContext.contentResolver.openInputStream(uri)?.use { input ->
            replaceTempFile.outputStream().use { output -> input.copyTo(output) }
        } ?: throw FileNotFoundException(uri.toString())

        replaceFile(replaceTempFile, target)
    }

    fun readCustomTextOrNull(customFile: CustomResourceFileState): String? {
        return file(customFile).readResourceTextOrNull()
    }

    fun stageCustomCandidate(customFile: CustomResourceFileState, uri: Uri): File {
        return appContext.contentResolver.openInputStream(uri)?.use { input ->
            writeCustomCandidate(customFile, input)
        } ?: throw FileNotFoundException(uri.toString())
    }

    fun stageCustomCandidate(customFile: CustomResourceFileState, content: String): File {
        return content.byteInputStream().use { input -> writeCustomCandidate(customFile, input) }
    }

    fun stageCustomCandidate(customFile: CustomResourceFileState, source: File): File {
        return source.inputStream().use { input -> writeCustomCandidate(customFile, input) }
    }

    fun createCustomDownloadCandidate(customFile: CustomResourceFileState): File {
        require(appContext.cacheDir.exists() || appContext.cacheDir.mkdirs())
        val suffix = customFile.name.singBoxRuleSetFormatOrNull()?.fileExtension ?: ".candidate"
        return File.createTempFile("resource-${customFile.id}-", suffix, appContext.cacheDir)
    }

    private fun writeCustomCandidate(
        customFile: CustomResourceFileState,
        input: java.io.InputStream,
    ): File {
        val candidate = createCustomDownloadCandidate(customFile)
        try {
            candidate.outputStream().use { output ->
                input.copyTo(output)
                output.flush()
                output.fd.sync()
            }
            require(customFile.name.isHostsResource() || candidate.length() > 0L) {
                "${customFile.name} candidate is empty"
            }
            return candidate
        } catch (error: Throwable) {
            candidate.delete()
            throw error
        }
    }

    fun deleteCustom(customFile: CustomResourceFileState) {
        val target = file(customFile)
        if (ResourceFileKind.entries.any { kind -> kind.fileName == target.name }) return
        deleteResourceFile(target)
    }
}

internal fun File.readResourceTextOrNull(): String? {
    return when (resourceFilePathKind()) {
        ResourceFilePathKind.Missing -> null
        ResourceFilePathKind.RegularFile -> readText()
        ResourceFilePathKind.Occupied -> error("$name is not a regular file")
    }
}

internal fun deleteResourceFile(target: File) {
    if (target.exists() && !target.delete()) {
        throw IOException("Failed to delete resource file: ${target.absolutePath}")
    }
}

private fun File.needsBundledRestore(
    kind: ResourceFileKind,
    resourceFileSource: Int,
    bundledUpdatedAtMillis: Long,
): Boolean {
    return shouldRestoreBundledResourceFile(
        kind = kind,
        resourceFileSource = resourceFileSource,
        targetExists = exists(),
        targetLength = takeIf { exists() }?.length() ?: 0L,
        targetLastModifiedMillis = takeIf { exists() }?.lastModified() ?: 0L,
        bundledUpdatedAtMillis = bundledUpdatedAtMillis,
    )
}

internal fun shouldRestoreBundledResourceFile(
    @Suppress("UNUSED_PARAMETER") kind: ResourceFileKind,
    resourceFileSource: Int,
    targetExists: Boolean,
    targetLength: Long,
    targetLastModifiedMillis: Long,
    bundledUpdatedAtMillis: Long,
): Boolean {
    if (!targetExists || targetLength <= 0L) return true
    if (resourceFileSource != ResourceFileSourceDefault) {
        return false
    }
    return bundledUpdatedAtMillis > 0 && targetLastModifiedMillis < bundledUpdatedAtMillis
}

internal fun Context.synchronizeResourceAssets(state: AppState): AppState {
    val store = AndroidResourceFileStore(this)
    store.migrateRegistered(state.customResourceFiles)
    return state.withScannedResourceFiles(store.scanCustomResources(state.customResourceFiles))
}

internal fun AppState.withScannedResourceFiles(files: List<CustomResourceFileState>): AppState = copy(
    customResourceFiles = files,
    nextCustomResourceFileId = maxOf(nextCustomResourceFileId, (files.maxOfOrNull { it.id } ?: 0) + 1),
)

internal fun Context.singBoxResourceFilesDir(): File = File(filesDir, HurgeResourceHomeDirName)

internal fun Context.singBoxRuleSetFiles(
    customResourceFiles: List<CustomResourceFileState>,
): List<File> = AndroidResourceFileStore(this).singBoxRuleSetFiles(customResourceFiles)

internal fun Context.singBoxHostsFiles(
    customResourceFiles: List<CustomResourceFileState>,
    fileOverrides: Map<Int, File> = emptyMap(),
): Map<Int, File> = AndroidResourceFileStore(this).singBoxHostsFiles(customResourceFiles, fileOverrides)

private fun Context.packageUpdatedAtMillis(): Long {
    return runCatching {
        packageManager.getPackageInfoCompat(packageName).lastUpdateTime
    }.getOrDefault(0L)
}

private const val HurgeResourceHomeDirName = "sing-box"

internal fun resourceFileExists(
    @Suppress("UNUSED_PARAMETER") kind: ResourceFileKind?,
    targetExists: Boolean,
    targetLength: Long,
    allowEmpty: Boolean = false,
): Boolean = targetExists && (allowEmpty || targetLength > 0L)

private fun File.toStatus(kind: ResourceFileKind? = null): ResourceFileStatus {
    val targetExists = exists()
    val targetLength = takeIf { targetExists }?.length() ?: 0L
    return ResourceFileStatus(
        exists = resourceFileExists(kind, targetExists, targetLength, allowEmpty = name.isHostsResource()),
        sizeBytes = targetLength,
        updatedAtMillis = takeIf { targetExists }?.lastModified() ?: 0,
    )
}

private fun replaceFile(source: File, target: File) {
    if (source.length() <= 0) {
        source.delete()
        error("${target.name} is empty")
    }
    if (target.exists()) {
        target.delete()
    }
    if (!source.renameTo(target)) {
        source.inputStream().use { input ->
            writeAtomically(target) { output -> input.copyTo(output) }
        }
        source.delete()
    }
}
