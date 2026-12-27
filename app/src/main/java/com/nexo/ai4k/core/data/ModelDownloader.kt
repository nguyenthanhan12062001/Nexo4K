package com.nexo.ai4k.core.data

import android.content.Context
import android.os.StatFs
import com.nexo.ai4k.core.model.ModelFileSource
import com.nexo.ai4k.core.model.ModelPack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

data class ModelDownloadProgress(
    val packId: String,
    val fileName: String,
    val fileIndex: Int,
    val fileCount: Int,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val isResolving: Boolean = false,
    val completedResult: ModelImportResult? = null,
    val errorMessage: String? = null,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else -1f
}

/**
 * Downloads real model weight files directly over HTTPS into app-private `filesDir/models/<packId>/`
 * using built-in HttpURLConnection (zero extra dependencies). Supports Hugging Face LFS/Xet redirects,
 * live file listing via the public Hugging Face model API, StatFs space checks, cooperative coroutine
 * cancellation, canonical-path validation, atomic `.tmp` rename, and real SHA-256 `manifest.json`.
 */
class ModelDownloader(
    private val context: Context,
) {
    private val modelsRootDir: File
        get() = File(context.filesDir, "models")

    fun downloadPack(pack: ModelPack): Flow<ModelDownloadProgress> = flow {
        val safePackId = pack.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val packDir = File(modelsRootDir, safePackId).apply { mkdirs() }
        val packCanonical = packDir.canonicalPath

        emit(
            ModelDownloadProgress(
                packId = pack.id,
                fileName = "",
                fileIndex = 0,
                fileCount = 0,
                bytesDownloaded = 0L,
                totalBytes = -1L,
                isResolving = true,
            ),
        )

        val fileSources = try {
            if (pack.directFiles.isNotEmpty()) {
                pack.directFiles
            } else if (pack.huggingFaceRepoId.isNotBlank()) {
                fetchHuggingFaceFiles(pack.huggingFaceRepoId)
            } else {
                emptyList()
            }
        } catch (t: Throwable) {
            emit(
                ModelDownloadProgress(
                    packId = pack.id,
                    fileName = "",
                    fileIndex = 0,
                    fileCount = 0,
                    bytesDownloaded = 0L,
                    totalBytes = -1L,
                    errorMessage = t.message ?: "Failed to resolve download list",
                ),
            )
            return@flow
        }

        if (fileSources.isEmpty()) {
            emit(
                ModelDownloadProgress(
                    packId = pack.id,
                    fileName = "",
                    fileIndex = 0,
                    fileCount = 0,
                    bytesDownloaded = 0L,
                    totalBytes = -1L,
                    errorMessage = "No downloadable files found for ${pack.name}",
                ),
            )
            return@flow
        }

        val manifestEntries = mutableListOf<Triple<String, Long, String>>()
        var cumulativeBytes = 0L

        for ((idx, source) in fileSources.withIndex()) {
            currentCoroutineContext().ensureActive()
            val safeFileName = File(source.fileName).name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val dest = File(packDir, safeFileName)
            if (!dest.canonicalPath.startsWith(packCanonical + File.separator)) {
                emit(
                    ModelDownloadProgress(
                        packId = pack.id,
                        fileName = safeFileName,
                        fileIndex = idx + 1,
                        fileCount = fileSources.size,
                        bytesDownloaded = 0L,
                        totalBytes = -1L,
                        errorMessage = "Unsafe target filename: $safeFileName",
                    ),
                )
                return@flow
            }

            val tmp = File(packDir, "$safeFileName.tmp")
            var conn: HttpURLConnection? = null
            try {
                conn = openFollowingRedirects(source.downloadUrl)
                val code = conn.responseCode
                if (code !in 200..299) {
                    error("HTTP $code for $safeFileName")
                }
                val contentLength = conn.contentLengthLong
                val freeBytes = availableInternalBytes()
                if (contentLength > 0L && contentLength + MIN_FREE_MARGIN_BYTES > freeBytes) {
                    error("Not enough free space (${ModelFileManager.formatBytes(freeBytes)} free)")
                }

                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(BUFFER_BYTES)
                var downloaded = 0L
                var lastEmitTime = 0L

                emit(
                    ModelDownloadProgress(
                        packId = pack.id,
                        fileName = safeFileName,
                        fileIndex = idx + 1,
                        fileCount = fileSources.size,
                        bytesDownloaded = 0L,
                        totalBytes = contentLength,
                    ),
                )

                conn.inputStream.buffered().use { input ->
                    FileOutputStream(tmp).use { out ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            digest.update(buffer, 0, read)
                            out.write(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastEmitTime >= EMIT_INTERVAL_MS) {
                                lastEmitTime = now
                                emit(
                                    ModelDownloadProgress(
                                        packId = pack.id,
                                        fileName = safeFileName,
                                        fileIndex = idx + 1,
                                        fileCount = fileSources.size,
                                        bytesDownloaded = downloaded,
                                        totalBytes = contentLength,
                                    ),
                                )
                            }
                        }
                        out.flush()
                    }
                }

                if (dest.exists()) dest.delete()
                check(tmp.renameTo(dest)) { "Failed to save $safeFileName" }

                val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
                manifestEntries.add(Triple(safeFileName, downloaded, sha256))
                cumulativeBytes += downloaded

                emit(
                    ModelDownloadProgress(
                        packId = pack.id,
                        fileName = safeFileName,
                        fileIndex = idx + 1,
                        fileCount = fileSources.size,
                        bytesDownloaded = downloaded,
                        totalBytes = if (contentLength > 0L) contentLength else downloaded,
                    ),
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                runCatching { tmp.delete() }
                throw ce
            } catch (t: Throwable) {
                runCatching { tmp.delete() }
                emit(
                    ModelDownloadProgress(
                        packId = pack.id,
                        fileName = safeFileName,
                        fileIndex = idx + 1,
                        fileCount = fileSources.size,
                        bytesDownloaded = 0L,
                        totalBytes = -1L,
                        errorMessage = t.message ?: "Download failed",
                    ),
                )
                return@flow
            } finally {
                conn?.disconnect()
            }
        }

        writeManifest(File(packDir, "manifest.json"), safePackId, manifestEntries)
        val firstHash = manifestEntries.firstOrNull()?.third?.take(12).orEmpty()
        emit(
            ModelDownloadProgress(
                packId = pack.id,
                fileName = "",
                fileIndex = fileSources.size,
                fileCount = fileSources.size,
                bytesDownloaded = cumulativeBytes,
                totalBytes = cumulativeBytes,
                completedResult = ModelImportResult(
                    packId = safePackId,
                    importedFileCount = manifestEntries.size,
                    totalBytes = cumulativeBytes,
                    sha256Preview = firstHash,
                ),
            ),
        )
    }.flowOn(Dispatchers.IO)

    private fun fetchHuggingFaceFiles(repoId: String): List<ModelFileSource> {
        val apiUrl = "https://huggingface.co/api/models/$repoId"
        val conn = openFollowingRedirects(apiUrl)
        try {
            val code = conn.responseCode
            if (code !in 200..299) error("Hugging Face API HTTP $code")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val siblings = json.optJSONArray("siblings") ?: return emptyList()
            val results = mutableListOf<ModelFileSource>()
            for (i in 0 until siblings.length()) {
                val obj = siblings.optJSONObject(i) ?: continue
                val rfilename = obj.optString("rfilename")
                if (rfilename.isBlank()) continue
                val lower = rfilename.lowercase(Locale.ROOT)
                val wanted = SUPPORTED_REMOTE_EXTENSIONS.any { lower.endsWith(it) }
                if (!wanted || lower.contains("readme")) continue
                val encodedPath = rfilename.split("/").joinToString("/") {
                    URLEncoder.encode(it, "UTF-8").replace("+", "%20")
                }
                results.add(
                    ModelFileSource(
                        fileName = File(rfilename).name,
                        downloadUrl = "https://huggingface.co/$repoId/resolve/main/$encodedPath",
                    ),
                )
            }
            return results
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowingRedirects(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        repeat(MAX_REDIRECTS) {
            val parsed = URL(currentUrl)
            require(parsed.protocol.equals("https", ignoreCase = true)) {
                "Only HTTPS model downloads are allowed"
            }
            val conn = (parsed.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Nexo4K-Android/1.0")
            }
            val code = conn.responseCode
            if (code in REDIRECT_CODES) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) error("Redirect without Location header")
                currentUrl = URL(parsed, location).toString()
            } else {
                return conn
            }
        }
        error("Too many HTTP redirects")
    }

    private fun writeManifest(
        manifestFile: File,
        packId: String,
        entries: List<Triple<String, Long, String>>,
    ) {
        val now = System.currentTimeMillis()
        val filesJson = entries.joinToString(",\n") { (name, size, sha) ->
            """    {"name":"${escapeJson(name)}","sizeBytes":$size,"sha256":"$sha"}"""
        }
        val json = "{\n  \"packId\":\"${escapeJson(packId)}\",\n  \"updatedAt\":$now,\n  \"files\":[\n$filesJson\n  ]\n}\n"
        manifestFile.writeText(json)
    }

    private fun availableInternalBytes(): Long = runCatching {
        val stat = StatFs(context.filesDir.absolutePath)
        stat.availableBlocksLong * stat.blockSizeLong
    }.getOrDefault(Long.MAX_VALUE)

    private fun escapeJson(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    companion object {
        private const val BUFFER_BYTES = 64 * 1024
        private const val MIN_FREE_MARGIN_BYTES = 64L * 1024L * 1024L
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 45_000
        private const val MAX_REDIRECTS = 8
        private const val EMIT_INTERVAL_MS = 120L
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val SUPPORTED_REMOTE_EXTENSIONS = listOf(
            ".gguf", ".safetensors", ".ckpt", ".mnn", ".weight", ".mtok", ".onnx", ".param", ".bin", ".txt", ".json",
        )
    }
}
