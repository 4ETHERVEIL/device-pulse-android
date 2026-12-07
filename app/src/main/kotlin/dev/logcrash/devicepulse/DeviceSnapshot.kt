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
        fun read(context: Context, privilegedThermalInfo: String? = null): DeviceSnapshot {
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
            val rawTemperatures = readThermalSensors() + parsePrivilegedSensors(privilegedThermalInfo)
            val cpu = parsePrivilegedTemperature(privilegedThermalInfo, "CPU")
                ?: rawTemperatures.firstOrNull { it.label == "CPU" }?.celsius
            val gpu = parsePrivilegedTemperature(privilegedThermalInfo, "GPU")
                ?: rawTemperatures.firstOrNull { it.label == "GPU" }?.celsius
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

        private fun parsePrivilegedTemperature(output: String?, key: String): Float? =
            output?.lineSequence()
                ?.firstOrNull { it.startsWith("$key=") }
                ?.substringAfter('=')
                ?.toFloatOrNull()
                ?.takeIf { it.isFinite() && it in 1f..150f }

        private fun parsePrivilegedSensors(output: String?): List<TemperatureReading> =
            output?.lineSequence()
                ?.filter { it.startsWith("SENSOR=") }
                ?.mapNotNull { line ->
                    val fields = line.removePrefix("SENSOR=").split('|', limit = 2)
                    val name = fields.getOrNull(0)?.trim().orEmpty()
                    val value = fields.getOrNull(1)?.trim()?.toFloatOrNull() ?: return@mapNotNull null
                    if (name.isBlank()) null else toReading(name, value)
                }
                ?.toList()
                .orEmpty()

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
         * Best-effort only: thermal-zone and hwmon files are vendor interfaces, not a
         * public Android API. Read several common Linux/Android locations and naming
         * schemes; never invent a CPU/GPU value if the OS denies access to the sensor.
         */
        private fun readThermalSensors(): List<TemperatureReading> {
            val readings = mutableListOf<TemperatureReading>()
            listOf("/sys/class/thermal", "/sys/devices/virtual/thermal").forEach { path ->
                val root = File(path)
                runCatching { root.listFiles().orEmpty() }
                    .getOrDefault(emptyArray())
                    .filter { it.name.startsWith("thermal_zone") }
                    .forEach { zone ->
                        runCatching {
                            val type = File(zone, "type").readText().trim().ifBlank { zone.name }
                            File(zone, "temp").readText().trim().toFloatOrNull()?.let { raw ->
                                toReading(type, raw)?.let(readings::add)
                            }
                        }
                    }
            }

            val hwmonRoot = File("/sys/class/hwmon")
            runCatching { hwmonRoot.listFiles().orEmpty() }
                .getOrDefault(emptyArray())
                .forEach { hwmon ->
                    val hwmonName = runCatching { File(hwmon, "name").readText().trim() }
                        .getOrNull().orEmpty()
                    runCatching { hwmon.listFiles().orEmpty() }
                        .getOrDefault(emptyArray())
                        .filter { it.name.matches(Regex("temp\\d+_input")) }
                        .forEach { input ->
                            runCatching {
                                val index = input.name.removePrefix("temp").removeSuffix("_input")
                                val label = runCatching {
                                    File(hwmon, "temp${index}_label").readText().trim()
                                }.getOrNull().orEmpty()
                                val sensorName = listOf(hwmonName, label).filter(String::isNotBlank)
                                    .joinToString(" ").ifBlank { input.name }
                                input.readText().trim().toFloatOrNull()?.let { raw ->
                                    toReading(sensorName, raw)?.let(readings::add)
                                }
                            }
                        }
                }

            return readings.distinctBy { "${it.label}:${it.sensorName}:${it.celsius}" }
        }

        private fun toReading(sensorName: String, raw: Float): TemperatureReading? {
            val celsius = when {
                raw >= 10_000f || raw <= -10_000f -> raw / 1_000f
                raw >= 200f || raw <= -200f -> raw / 10f
                else -> raw
            }
            if (!celsius.isFinite() || celsius !in -30f..150f) return null

            val lower = sensorName.lowercase(Locale.ROOT)
            val label = when {
                listOf("gpu", "mali", "adreno", "gpuss", "g3d", "graphics").any { lower.contains(it) } -> "GPU"
                listOf("cpu", "soc", "ap_ntc", "ap-ntc", "ap_therm", "ap-therm", "mtktsap", "cluster").any { lower.contains(it) } -> "CPU"
                listOf("battery", "batt", "mtktsbts").any { lower.contains(it) } -> "Baterai"
                listOf("skin", "shell", "case").any { lower.contains(it) } -> "Permukaan"
                else -> sensorName
            }
            return TemperatureReading(label, celsius, sensorName)
        }
    }
}
