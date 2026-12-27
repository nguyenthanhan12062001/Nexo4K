package com.nexo.ai4k.core.data

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.nexo.ai4k.core.engine.impl.NativePhotoBridge
import com.nexo.ai4k.core.model.ModelPack
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

data class ModelStorageSnapshot(
    val packs: List<ModelPack>,
    val usedBytes: Long,
    val cacheBytes: Long,
)

data class ModelImportResult(
    val packId: String,
    val importedFileCount: Int,
    val totalBytes: Long,
    val sha256Preview: String,
)

/**
 * Manages real on-device AI model files inside app-private storage (`filesDir/models/<packId>/`)
 * and shader/GPU cache (`cacheDir/nexo_gpu_cache/`).
 * Directory inspection delegates to C++20 (`NativePhotoBridge.inspectModelPack`),
 * while Android SAF I/O, StatFs quota checks, Zip-Slip protection, and SHA-256 hashing run here.
 */
class ModelFileManager(
    private val context: Context,
) {
    val modelsRootDir: File
        get() = File(context.filesDir, "models")

    val gpuCacheDir: File
        get() = File(context.cacheDir, "nexo_gpu_cache")

    fun scanCatalog(catalog: List<ModelPack>): ModelStorageSnapshot {
        val rootPath = modelsRootDir.absolutePath
        var totalUsedBytes = 0L
        val updatedPacks = catalog.map { pack ->
            val stats = NativePhotoBridge.inspectModelPack(rootPath, pack.id)
                ?: fallbackInspectPack(File(modelsRootDir, pack.id), pack.id)
            totalUsedBytes += stats.totalBytes
            pack.copy(
                isInstalled = stats.hasRequiredFiles,
                installedBytes = stats.totalBytes,
                fileCount = stats.fileCount,
                hasRequiredFiles = stats.hasRequiredFiles,
            )
        }
        return ModelStorageSnapshot(
            packs = updatedPacks,
            usedBytes = totalUsedBytes,
            cacheBytes = dirSizeBytes(gpuCacheDir),
        )
    }

    fun importPackFileOrZip(uri: Uri, packId: String): Result<ModelImportResult> = runCatching {
        val safePackId = packId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        require(safePackId.isNotBlank()) { "Invalid pack id" }

        val displayName = resolveDisplayName(uri) ?: "model.bin"
        val declaredSize = resolveFileSize(uri)
        val freeBytes = availableInternalBytes()
        if (declaredSize > 0L && declaredSize + MIN_FREE_MARGIN_BYTES > freeBytes) {
            error("Not enough free storage (${formatBytes(freeBytes)} available)")
        }

        val packDir = File(modelsRootDir, safePackId).apply { mkdirs() }
        val packCanonical = packDir.canonicalPath
        val lowerName = displayName.lowercase(Locale.ROOT)
        val importedEntries = mutableListOf<ImportedFileMeta>()

        val stream = context.contentResolver.openInputStream(uri)
            ?: error("Cannot open selected model file")

        stream.use { input ->
            if (lowerName.endsWith(".zip")) {
                var totalExtracted = 0L
                ZipInputStream(input.buffered()).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        if (entry.isDirectory) {
                            zis.closeEntry()
                            continue
                        }
                        val leafName = File(entry.name).name
                        val extOk = isSupportedModelFile(leafName)
                        if (!extOk || leafName.startsWith(".")) {
                            zis.closeEntry()
                            continue
                        }
                        val dest = File(packDir, leafName)
                        val destCanonical = dest.canonicalPath
                        // Zip-Slip guard: refuse any path escaping pack directory
                        require(destCanonical.startsWith(packCanonical + File.separator)) {
                            "Blocked unsafe archive path: ${entry.name}"
                        }
                        val meta = copyAndHash(zis, dest) { bytesSoFar ->
                            totalExtracted += bytesSoFar
                            check(totalExtracted <= MAX_IMPORT_BYTES) {
                                "Archive exceeds maximum allowed size"
                            }
                        }
                        importedEntries.add(meta)
                        zis.closeEntry()
                    }
                }
                require(importedEntries.isNotEmpty()) {
                    "ZIP contains no supported files (.gguf, .safetensors, .ckpt, .mnn, .mtok, .onnx, .param, .bin)"
                }
            } else {
                val safeName = sanitizeFilename(displayName)
                require(isSupportedModelFile(safeName)) {
                    "Unsupported file type. Use .gguf, .safetensors, .ckpt, .mnn, .mtok, .onnx, .param, .bin, or .zip"
                }
                val dest = File(packDir, safeName)
                require(dest.canonicalPath.startsWith(packCanonical + File.separator)) {
                    "Invalid destination path"
                }
                var totalWritten = 0L
                val meta = copyAndHash(input, dest) { bytesSoFar ->
                    totalWritten += bytesSoFar
                    check(totalWritten <= MAX_IMPORT_BYTES) {
                        "File exceeds maximum allowed size"
                    }
                }
                importedEntries.add(meta)
            }
        }

        val manifestFile = File(packDir, "manifest.json")
        writeManifest(manifestFile, safePackId, importedEntries)

        val totalBytes = importedEntries.sumOf { it.sizeBytes }
        val firstHash = importedEntries.firstOrNull()?.sha256?.take(12).orEmpty()
        ModelImportResult(
            packId = safePackId,
            importedFileCount = importedEntries.size,
            totalBytes = totalBytes,
            sha256Preview = firstHash,
        )
    }

    fun deletePack(packId: String): Result<Long> = runCatching {
        NativePhotoBridge.releaseModelCache()
        val safePackId = packId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val dir = File(modelsRootDir, safePackId)
        if (!dir.exists()) return@runCatching 0L
        val freed = dirSizeBytes(dir)
        dir.deleteRecursively()
        freed
    }

    fun deleteAllModels(): Result<Long> = runCatching {
        NativePhotoBridge.releaseModelCache()
        val dir = modelsRootDir
        if (!dir.exists()) return@runCatching 0L
        val freed = dirSizeBytes(dir)
        dir.deleteRecursively()
        freed
    }

    fun clearGpuCache(): Result<Long> = runCatching {
        NativePhotoBridge.releaseModelCache()
        val dir = gpuCacheDir
        if (!dir.exists()) return@runCatching 0L
        val freed = dirSizeBytes(dir)
        dir.deleteRecursively()
        freed
    }

    private data class ImportedFileMeta(
        val name: String,
        val sizeBytes: Long,
        val sha256: String,
    )

    private fun copyAndHash(
        input: java.io.InputStream,
        dest: File,
        onChunkBytes: (Long) -> Unit,
    ): ImportedFileMeta {
        val tmp = File(dest.parentFile, "${dest.name}.tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_BYTES)
        var total = 0L
        try {
            FileOutputStream(tmp).use { out ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                    total += read
                    onChunkBytes(read.toLong())
                }
                out.flush()
            }
            if (dest.exists()) dest.delete()
            check(tmp.renameTo(dest)) { "Failed to finalize imported file" }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        return ImportedFileMeta(name = dest.name, sizeBytes = total, sha256 = hex)
    }

    private fun writeManifest(
        manifestFile: File,
        packId: String,
        newEntries: List<ImportedFileMeta>,
    ) {
        val now = System.currentTimeMillis()
        val filesJson = newEntries.joinToString(",\n") { meta ->
            """    {"name":"${escapeJson(meta.name)}","sizeBytes":${meta.sizeBytes},"sha256":"${meta.sha256}"}"""
        }
        val json = buildString {
            append("{\n")
            append("""  "packId":"${escapeJson(packId)}",\n""")
            append("""  "updatedAt":$now,\n""")
            append("  \"files\":[\n")
            append(filesJson)
            append("\n  ]\n}\n")
        }
        manifestFile.writeText(json)
    }

    private fun fallbackInspectPack(packDir: File, packId: String): NativePhotoBridge.ModelPackDiskStats {
        if (!packDir.exists() || !packDir.isDirectory) {
            return NativePhotoBridge.ModelPackDiskStats(0, 0L, false)
        }
        var count = 0
        var bytes = 0L
        var hasModel = false
        var hasSdCheckpoint = false
        val lowerNames = mutableSetOf<String>()
        packDir.walkTopDown()
            .filter {
                it.isFile &&
                    it.name.lowercase(Locale.ROOT) != "manifest.json" &&
                    !it.name.lowercase(Locale.ROOT).endsWith(".tmp") &&
                    !it.name.lowercase(Locale.ROOT).endsWith(".part")
            }
            .forEach { f ->
                val lower = f.name.lowercase(Locale.ROOT)
                count++
                bytes += f.length()
                lowerNames.add(lower)
                if (isSupportedModelFile(lower)) hasModel = true
                if (lower.endsWith(".gguf") || lower.endsWith(".safetensors") || lower.endsWith(".ckpt")) {
                    hasSdCheckpoint = true
                }
            }
        val requiredOk = when {
            count == 0 || !hasModel -> false
            packId == "dreamshaper_sd15" -> hasSdCheckpoint
            packId == "core_sr" ->
                (lowerNames.contains("realesrgan-x4plus.param") && lowerNames.contains("realesrgan-x4plus.bin")) ||
                    (lowerNames.contains("realesr-animevideov3-x4.param") && lowerNames.contains("realesr-animevideov3-x4.bin"))
            else -> hasModel
        }
        return NativePhotoBridge.ModelPackDiskStats(count, bytes, requiredOk)
    }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    private fun resolveFileSize(uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
    }.getOrDefault(-1L)

    private fun availableInternalBytes(): Long = runCatching {
        val stat = StatFs(context.filesDir.absolutePath)
        stat.availableBlocksLong * stat.blockSizeLong
    }.getOrDefault(Long.MAX_VALUE)

    private fun dirSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter(File::isFile).sumOf { it.length() }
    }

    private fun isSupportedModelFile(filename: String): Boolean {
        val lower = filename.lowercase(Locale.ROOT)
        return SUPPORTED_EXTENSIONS.any { lower.endsWith(it) }
    }

    private fun sanitizeFilename(raw: String): String =
        File(raw).name.replace(Regex("[^a-zA-Z0-9._-]"), "_")

    private fun escapeJson(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    companion object {
        private const val DEFAULT_BUFFER_BYTES = 64 * 1024
        private const val MIN_FREE_MARGIN_BYTES = 64L * 1024L * 1024L
        private const val MAX_IMPORT_BYTES = 4L * 1024L * 1024L * 1024L
        private val SUPPORTED_EXTENSIONS = listOf(
            ".gguf", ".safetensors", ".ckpt", ".mnn", ".mtok", ".onnx", ".param", ".bin",
        )

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 MB"
            val gb = bytes / (1024.0 * 1024.0 * 1024.0)
            return if (gb >= 1.0) {
                String.format(Locale.US, "%.2f GB", gb)
            } else {
                val mb = bytes / (1024.0 * 1024.0)
                if (mb >= 0.1) String.format(Locale.US, "%.1f MB", mb)
                else String.format(Locale.US, "%d KB", (bytes / 1024L).coerceAtLeast(1L))
            }
        }
    }
}
