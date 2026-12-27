package com.nexo.ai4k.core.data

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.nexo.ai4k.core.model.GpuBackend
import com.nexo.ai4k.core.model.SocProfile

object DeviceTelemetryReader {
    fun readUsedRamGb(context: Context): Float {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return 0f
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val usedBytes = (info.totalMem - info.availMem).coerceAtLeast(0L)
        return usedBytes / (1024f * 1024f * 1024f)
    }

    fun readAvailableRamGb(context: Context): Float {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return 2f
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return (info.availMem / (1024f * 1024f * 1024f)).coerceAtLeast(0.2f)
    }

    fun isLowMemory(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.lowMemory || info.availMem < 1_000_000_000L
    }

    fun readTotalRamGb(context: Context): Float {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return 8f
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return (info.totalMem / (1024f * 1024f * 1024f)).coerceAtLeast(1f)
    }

    fun readTemperatureCelsius(context: Context): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 350) ?: 350
        return (tenths / 10f).toInt()
    }

    /**
     * Reads PowerManager thermal status on Android 10+ (API 29+).
     * Values: 0=NONE, 1=LIGHT, 2=MODERATE, 3=SEVERE, 4=CRITICAL, 5=EMERGENCY, 6=SHUTDOWN.
     */
    fun readThermalStatus(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return 0
        return runCatching { pm.currentThermalStatus }.getOrDefault(0)
    }

    fun readGpuLabel(): String {
        val hardware = Build.HARDWARE.orEmpty()
        val board = Build.BOARD.orEmpty()
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.orEmpty()
        } else {
            ""
        }
        return when {
            isSm7325(soc, board, hardware) -> "Adreno 642L"
            soc.contains("SM", ignoreCase = true) || hardware.contains("qcom", ignoreCase = true) -> "Adreno"
            soc.contains("MT", ignoreCase = true) || hardware.contains("mt", ignoreCase = true) -> "Mali"
            else -> Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "CPU" }
        }
    }

    /**
     * Full-throughput worker count across ALL online CPU cores (up to 8 on Snapdragon 778G
     * Kryo 670: 1× A78 Prime + 3× A78 Gold + 4× A55 Silver via dynamic work-stealing).
     */
    fun readMaxWorkerCount(): Int =
        Runtime.getRuntime().availableProcessors().coerceIn(1, 8)

    /**
     * Thermal-aware worker count to sustain steady clocks under MODERATE/SEVERE throttling.
     */
    fun computeAdaptiveWorkerLimit(context: Context): Int {
        val maxCores = readMaxWorkerCount()
        val thermal = readThermalStatus(context)
        val tempC = readTemperatureCelsius(context)
        return when {
            thermal >= 4 || tempC >= 46 -> (maxCores / 2).coerceAtLeast(2) // CRITICAL+
            thermal == 3 || tempC >= 44 -> (maxCores - 2).coerceAtLeast(2) // SEVERE
            thermal == 2 || tempC >= 42 -> (maxCores - 1).coerceAtLeast(3) // MODERATE
            else -> maxCores
        }
    }

    /**
     * Memory-budgeted dynamic tile size to prevent OOM when system availMem drops.
     */
    fun computeAdaptiveTileSize(context: Context, preferredTileSize: Int): Int {
        val availGb = readAvailableRamGb(context)
        val clamped = preferredTileSize.coerceIn(128, 1024)
        if (isLowMemory(context) || availGb < 1.3f) return clamped.coerceAtMost(256)
        if (availGb < 2.2f) return clamped.coerceAtMost(384)
        if (availGb < 3.4f) return clamped.coerceAtMost(512)
        return clamped
    }

    fun isCurrentDeviceSnapdragon778G(): Boolean {
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL.orEmpty() else ""
        return isSm7325(soc, Build.BOARD.orEmpty(), Build.HARDWARE.orEmpty())
    }

    fun detectSocProfile(
        context: Context,
        hasNeon: Boolean,
        hasVulkanLoader: Boolean = false,
        hasNcnnRuntime: Boolean = false,
        hasFaceOnnxRuntime: Boolean = false,
        sdBackendLabel: String = "SD 1.5 CPU NEON",
        lastBackendUsed: String = "",
        bigCoreCount: Int = 4,
        benchmarkMpPerSec: Float = 0f,
    ): SocProfile {
        val socRaw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL.orEmpty() else ""
        val board = Build.BOARD.orEmpty()
        val hardware = Build.HARDWARE.orEmpty()
        val is778g = isSm7325(socRaw, board, hardware)
        val isQcom = is778g ||
            socRaw.contains("SM", ignoreCase = true) ||
            socRaw.contains("QCM", ignoreCase = true) ||
            hardware.contains("qcom", ignoreCase = true) ||
            board.contains("yupik", ignoreCase = true) ||
            board.contains("lahaina", ignoreCase = true)

        val chipLabel = when {
            is778g && socRaw.contains("AE", ignoreCase = true) -> "Snapdragon 778G+ ($socRaw)"
            is778g -> "Snapdragon 778G (${socRaw.ifBlank { "SM7325" }})"
            socRaw.isNotBlank() && !socRaw.equals("unknown", ignoreCase = true) -> socRaw
            hardware.isNotBlank() -> "$hardware ($board)".trim()
            else -> Build.MODEL.orEmpty().ifBlank { "Android" }
        }

        val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "unknown" }
        val totalRam = readTotalRamGb(context)
        val availRam = readAvailableRamGb(context)
        val tempC = readTemperatureCelsius(context)
        val thermalStatus = readThermalStatus(context)
        val isThrottled = thermalStatus >= 2 || tempC >= 42
        val workers = computeAdaptiveWorkerLimit(context)

        val tierLabel = when {
            totalRam >= 10.5f -> "Flagship 12GB+"
            is778g || totalRam >= 7.0f -> "Performance 8GB"
            else -> "Balanced 6GB"
        }

        val baseRecommendedTile = when {
            totalRam >= 10.5f -> 1024
            totalRam >= 7.0f -> 512
            else -> 256
        }
        val recommendedTile = computeAdaptiveTileSize(context, baseRecommendedTile)
        val recommendedBackend = when {
            isQcom && hasVulkanLoader -> GpuBackend.NCNN_VULKAN
            hasVulkanLoader && hasNcnnRuntime -> GpuBackend.NCNN_VULKAN
            hasNeon -> GpuBackend.CPU_FALLBACK
            else -> GpuBackend.CPU_FALLBACK
        }

        return SocProfile(
            chipLabel = chipLabel,
            abiLabel = abi,
            tierLabel = tierLabel,
            isSnapdragon778G = is778g,
            isQualcomm = isQcom,
            hasNeon = hasNeon,
            hasVulkanLoader = hasVulkanLoader,
            hasNcnnRuntime = hasNcnnRuntime,
            hasFaceOnnxRuntime = hasFaceOnnxRuntime,
            sdBackendLabel = sdBackendLabel,
            lastBackendUsed = lastBackendUsed,
            bigCoreCount = bigCoreCount,
            totalRamGb = totalRam,
            availableRamGb = availRam,
            temperatureCelsius = tempC,
            thermalStatusCode = thermalStatus,
            optimalWorkers = workers,
            thermalThrottled = isThrottled,
            recommendedTileSize = recommendedTile,
            recommendedBackend = recommendedBackend,
            preferredVideoEncoder = detectPreferredVideoEncoderName(),
            benchmarkMpPerSec = benchmarkMpPerSec,
        )
    }

    private fun isSm7325(soc: String, board: String, hardware: String): Boolean {
        val combined = "$soc $board $hardware"
        return combined.contains("SM7325", ignoreCase = true) ||
            combined.contains("yupik", ignoreCase = true) ||
            combined.contains("QCM6490", ignoreCase = true) ||
            combined.contains("lahaina", ignoreCase = true) && soc.contains("7325", ignoreCase = true)
    }

    private fun detectPreferredVideoEncoderName(): String {
        val infos = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrNull()
            ?: return "H.264/AVC"
        val hevcEncoders = infos.filter { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true) }
        }
        val qcomHevc = hevcEncoders.firstOrNull { isQualcommCodec(it.name) }
        if (qcomHevc != null) return qcomHevc.name
        if (hevcEncoders.isNotEmpty()) return hevcEncoders.first().name

        val avcEncoders = infos.filter { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
        }
        val qcomAvc = avcEncoders.firstOrNull { isQualcommCodec(it.name) }
        return qcomAvc?.name ?: avcEncoders.firstOrNull()?.name ?: "H.264/AVC"
    }

    fun isQualcommCodec(name: String): Boolean =
        name.startsWith("c2.qti.", ignoreCase = true) ||
            name.startsWith("OMX.qcom.", ignoreCase = true)
}
