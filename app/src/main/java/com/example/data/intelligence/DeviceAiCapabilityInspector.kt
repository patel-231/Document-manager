package com.example.data.intelligence

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import com.example.domain.model.DeviceAiCapabilityReport
import com.example.domain.model.ModelCompatibilityOption

/**
 * Inspects real device hardware specs (RAM, free internal storage, Android API level)
 * to report honest on-device AI model compatibility without bundling giant mandatory weights.
 */
class DeviceAiCapabilityInspector(private val context: Context) {

    fun inspect(): DeviceAiCapabilityReport {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalRamGb = if (memInfo.totalMem > 0L) {
            memInfo.totalMem.toFloat() / (1024f * 1024f * 1024f)
        } else 0f

        val freeStorageMb = runCatching {
            StatFs(context.filesDir.absolutePath).availableBytes / (1024L * 1024L)
        }.getOrDefault(0L)

        val api = Build.VERSION.SDK_INT

        val options = listOf(
            ModelCompatibilityOption(
                id = "builtin_local",
                name = "DocVault Local Rule AI",
                downloadSizeLabel = "0 MB (built-in)",
                minRamGb = 2,
                minAndroidApi = 24,
                languageSupport = "English + Gujarati cues",
                statusLabel = "Active default",
                isCompatible = true,
                isActiveDefault = true,
                note = "Always works offline on every Android 7.0+ phone with instant analysis and zero battery spike."
            ),
            ModelCompatibilityOption(
                id = "gemini_nano",
                name = "Gemini Nano (AICore)",
                downloadSizeLabel = "System managed",
                minRamGb = 8,
                minAndroidApi = 34,
                languageSupport = "Primarily English",
                statusLabel = if (api >= 34 && totalRamGb >= 7.5f) {
                    "Hardware eligible (requires AICore check)"
                } else {
                    "Requires Android 14+ & 8 GB RAM"
                },
                isCompatible = api >= 34 && totalRamGb >= 7.5f,
                note = "Optional future plugin via ML Kit GenAI APIs. Must be checked on physical AICore hardware before enabling."
            ),
            ModelCompatibilityOption(
                id = "gemma_3_1b_litert",
                name = "Gemma 3 1B IT (LiteRT-LM, 4-bit)",
                downloadSizeLabel = "~600 MB download",
                minRamGb = 6,
                minAndroidApi = 29,
                languageSupport = "English + basic multilingual",
                statusLabel = if (api >= 29 && totalRamGb >= 5.5f && freeStorageMb >= 1024L) {
                    "Eligible (not downloaded)"
                } else {
                    "Needs 6 GB RAM & 1 GB free"
                },
                isCompatible = api >= 29 && totalRamGb >= 5.5f && freeStorageMb >= 1024L,
                note = "Optional future on-device download for richer summaries and free-form invoices. Benchmark speed on target phone first."
            ),
            ModelCompatibilityOption(
                id = "multilingual_1_5b_litert",
                name = "Gemma 3n E2B / Qwen2.5 1.5B (4-bit)",
                downloadSizeLabel = "~1.3 GB download",
                minRamGb = 8,
                minAndroidApi = 30,
                languageSupport = "Stronger English + Gujarati",
                statusLabel = if (api >= 30 && totalRamGb >= 7.5f && freeStorageMb >= 2048L) {
                    "Eligible (not downloaded)"
                } else {
                    "Needs 8 GB RAM & 2 GB free"
                },
                isCompatible = api >= 30 && totalRamGb >= 7.5f && freeStorageMb >= 2048L,
                note = "Best candidate for future offline Gujarati/mixed document reasoning on higher-RAM phones."
            )
        )

        return DeviceAiCapabilityReport(
            totalRamGb = totalRamGb,
            availableStorageMb = freeStorageMb,
            androidApiLevel = api,
            options = options
        )
    }
}
