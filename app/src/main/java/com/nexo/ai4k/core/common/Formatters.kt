package com.nexo.ai4k.core.common

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object Formatters {
    fun formatEta(seconds: Int?): String {
        if (seconds == null || seconds < 0) return "--:--:--"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    fun formatDuration(seconds: Int): String {
        val m = seconds / 60
        val s = seconds % 60
        return String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun formatStorageGb(value: Float): String =
        String.format(Locale.US, "%.1f GB", value)

    sealed class DateBucket {
        data class Today(val time: String) : DateBucket()
        data class Yesterday(val time: String) : DateBucket()
        data class DateOnly(val formatted: String) : DateBucket()
    }

    fun classifyTimestamp(timestampMillis: Long, nowMillis: Long = System.currentTimeMillis()): DateBucket {
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val dateFmt = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        val calNow = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val calTarget = Calendar.getInstance().apply { timeInMillis = timestampMillis }
        val sameYear = calNow.get(Calendar.YEAR) == calTarget.get(Calendar.YEAR)
        val dayDiff = calNow.get(Calendar.DAY_OF_YEAR) - calTarget.get(Calendar.DAY_OF_YEAR)
        return when {
            sameYear && dayDiff == 0 -> DateBucket.Today(timeFmt.format(Date(timestampMillis)))
            sameYear && dayDiff == 1 -> DateBucket.Yesterday(timeFmt.format(Date(timestampMillis)))
            else -> DateBucket.DateOnly(dateFmt.format(Date(timestampMillis)))
        }
    }
}
