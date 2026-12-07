package dev.logcrash.devicepulse

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.text.format.Formatter
import java.io.File
import java.util.Locale

data class TemperatureReading(
    val label: String,
    val celsius: Float,
    val sensorName: String,
)

data class DeviceSnapshot(
    val model: String,
    val androidVersion: String,
    val apiLevel: Int,
    val cpuCelsius: Float?,
    val gpuCelsius: Float?,
    val otherTemperatures: List<TemperatureReading>,
    val batteryCelsius: Float?,
    val batteryPercent: Int?,
    val isCharging: Boolean,
    val thermalStatus: String,
    val thermalHeadroom: Float?,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val totalStorageBytes: Long,
    val availableStorageBytes: Long,
    val sampledAtMillis: Long,
) {
    companion object {
        fun read(context: Context): DeviceSnapshot {
            val appContext = context.applicationContext
            val memory = ActivityManager.MemoryInfo().also { info ->
                (appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
                    .getMemoryInfo(info)
            }
            val stat = StatFs(Environment.getDataDirectory().absolutePath)
            val blockSize = stat.blockSizeLong
            val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
            val batteryIntent = appContext.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            )
            val batteryTemp = batteryIntent
                ?.getIntExtra("temperature", Int.MIN_VALUE)
                ?.takeIf { it != Int.MIN_VALUE && it > 0 }
                ?.div(10f)
            val level = batteryIntent?.let { intent ->
                val current = intent.getIntExtra("level", -1)
                val scale = intent.getIntExtra("scale", -1)
                if (current >= 0 && scale > 0) ((current * 100f) / scale).toInt() else null
            }
            val status = batteryIntent?.getIntExtra("status", -1) ?: -1
            val rawTemperatures = readThermalZones()
            val cpu = rawTemperatures.firstOrNull { it.label == "CPU" }?.celsius
            val gpu = rawTemperatures.firstOrNull { it.label == "GPU" }?.celsius
            val extras = rawTemperatures.filterNot { it.label == "CPU" || it.label == "GPU" }

            val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                thermalStatusName(powerManager.currentThermalStatus)
            } else {
                "Tidak tersedia di Android ini"
            }
            val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { powerManager.getThermalHeadroom(0) }
                    .getOrNull()
                    ?.takeIf { it.isFinite() && it >= 0f }
            } else {
                null
            }

            return DeviceSnapshot(
                model = listOf(Build.MANUFACTURER, Build.MODEL)
                    .filter(String::isNotBlank)
                    .joinToString(" "),
                androidVersion = Build.VERSION.RELEASE ?: "Unknown",
                apiLevel = Build.VERSION.SDK_INT,
                cpuCelsius = cpu,
                gpuCelsius = gpu,
                otherTemperatures = extras,
                batteryCelsius = batteryTemp,
                batteryPercent = level,
                isCharging = status == 2 || status == 5,
                thermalStatus = thermalStatus,
                thermalHeadroom = headroom,
                totalRamBytes = memory.totalMem,
                availableRamBytes = memory.availMem,
                totalStorageBytes = blockSize * stat.blockCountLong,
                availableStorageBytes = blockSize * stat.availableBlocksLong,
                sampledAtMillis = System.currentTimeMillis(),
            )
        }

        fun formatBytes(context: Context, bytes: Long): String =
            Formatter.formatFileSize(context, bytes.coerceAtLeast(0))

        private fun thermalStatusName(value: Int): String = when (value) {
            PowerManager.THERMAL_STATUS_NONE -> "Normal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Hangat ringan"
            PowerManager.THERMAL_STATUS_MODERATE -> "Sedang"
            PowerManager.THERMAL_STATUS_SEVERE -> "Panas tinggi"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Kritis"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "Darurat"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown termal"
            else -> "Tidak diketahui"
        }

        /**
         * Best-effort only: vendor thermal-zone paths are not a public Android API and
         * are commonly hidden from ordinary apps. No root or privileged permissions used.
         */
        private fun readThermalZones(): List<TemperatureReading> {
            val root = File("/sys/class/thermal")
            val zones = runCatching { root.listFiles().orEmpty() }
                .getOrDefault(emptyArray())
                .filter { it.name.startsWith("thermal_zone") }

            return zones.mapNotNull { zone ->
                runCatching {
                    val type = File(zone, "type").readText().trim()
                    val raw = File(zone, "temp").readText().trim().toFloatOrNull()
                        ?: return@runCatching null
                    val celsius = when {
                        raw >= 10_000f -> raw / 1_000f
                        raw >= 200f -> raw / 10f
                        else -> raw
                    }
                    if (celsius !in -30f..150f) return@runCatching null
                    val lower = type.lowercase(Locale.ROOT)
                    val label = when {
                        "gpu" in lower || "mali" in lower || "power_vr" in lower -> "GPU"
                        "cpu" in lower || "soc" in lower || "ap_ntc" in lower -> "CPU"
                        "battery" in lower || "batt" in lower -> "Baterai"
                        "skin" in lower || "shell" in lower -> "Permukaan"
                        else -> type.ifBlank { zone.name }
                    }
                    TemperatureReading(label, celsius, type.ifBlank { zone.name })
                }.getOrNull()
            }.distinctBy { it.label }
        }
    }
}
