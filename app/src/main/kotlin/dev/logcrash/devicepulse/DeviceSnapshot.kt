package dev.logcrash.devicepulse

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.text.format.Formatter
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.File
import java.util.Locale
import java.util.TimeZone

data class TemperatureReading(
    val label: String,
    val celsius: Float,
    val sensorName: String,
)

data class PhoneDetail(val label: String, val value: String)

data class RunningAppInfo(
    val label: String,
    val packageName: String,
    val pid: Int,
    val memoryMb: Float?,
    val state: String,
)

data class CpuAppInfo(val label: String, val percent: Float)

data class InstalledApp(val label: String, val packageName: String)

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
    val details: List<PhoneDetail>,
    val backgroundApps: List<RunningAppInfo>,
    val cpuApps: List<CpuAppInfo>,
    val installedApps: List<InstalledApp>,
) {
    companion object {
        fun read(
            context: Context,
            privilegedThermalInfo: String? = null,
            privilegedCpuInfo: String? = null,
        ): DeviceSnapshot {
            val appContext = context.applicationContext
            val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memory = ActivityManager.MemoryInfo().also { info ->
                activityManager.getMemoryInfo(info)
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

            val displayMetrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            val display = (appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
            display.getMetrics(displayMetrics)
            val refreshRate = runCatching {
                @Suppress("DEPRECATION")
                display.refreshRate
            }.getOrDefault(0f)

            val abis = Build.SUPPORTED_ABIS.joinToString(", ").ifBlank { "-" }
            val architecture = if (abis.contains("64")) "64-bit" else "32-bit"
            val health = batteryIntent?.getIntExtra("health", -1)?.let(::batteryHealthName) ?: "Unknown"
            val technology = batteryIntent?.getStringExtra("technology")?.takeIf(String::isNotBlank) ?: "-"
            val voltage = batteryIntent?.getIntExtra("voltage", -1)
                ?.takeIf { it > 0 }?.let { "$it mV" } ?: "-"
            val uptimeSeconds = SystemClock.elapsedRealtime() / 1000
            val uptimeText = "${uptimeSeconds / 3600}j ${(uptimeSeconds % 3600) / 60}m ${uptimeSeconds % 60}d"
            val modelName = listOf(Build.MANUFACTURER, Build.MODEL)
                .filter(String::isNotBlank)
                .joinToString(" ")

            @Suppress("DEPRECATION")
            val runningProcesses = runCatching { activityManager.runningAppProcesses }
                .getOrDefault(emptyList())
            val packageManager = appContext.packageManager
            val backgroundApps = runningProcesses
                .filter { it.importance >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE }
                .sortedBy { it.importance }
                .take(12)
                .map { info ->
                    val pkg = info.pkgList.firstOrNull().orEmpty()
                    val label = runCatching {
                        if (pkg.isNotBlank()) {
                            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
                        } else info.processName
                    }.getOrDefault(info.processName)
                    val memoryMb = runCatching {
                        activityManager.getProcessMemoryInfo(intArrayOf(info.pid))
                            .firstOrNull()?.totalPss?.div(1024f)
                    }.getOrNull()
                    RunningAppInfo(
                        label = label,
                        packageName = pkg.ifBlank { info.processName },
                        pid = info.pid,
                        memoryMb = memoryMb,
                        state = importanceName(info.importance),
                    )
                }

            val cpuApps = parseCpuApps(privilegedCpuInfo, packageManager)
            val installedApps = runCatching {
                packageManager.getInstalledApplications(0)
                    .filter { app ->
                        runCatching { packageManager.getLaunchIntentForPackage(app.packageName) != null }
                            .getOrDefault(false)
                    }
                    .map { app ->
                        InstalledApp(
                            label = packageManager.getApplicationLabel(app).toString(),
                            packageName = app.packageName,
                        )
                    }
                    .sortedBy { it.label.lowercase(Locale.ROOT) }
            }.getOrDefault(emptyList())

            val details = buildList {
                add(PhoneDetail("Pabrikan", Build.MANUFACTURER.ifBlank { "-" }))
                add(PhoneDetail("Brand", Build.BRAND.ifBlank { "-" }))
                add(PhoneDetail("Model", modelName))
                add(PhoneDetail("Nama perangkat", Build.DEVICE.ifBlank { "-" }))
                add(PhoneDetail("Produk", Build.PRODUCT.ifBlank { "-" }))
                add(PhoneDetail("Board", Build.BOARD.ifBlank { "-" }))
                add(PhoneDetail("Hardware", Build.HARDWARE.ifBlank { "-" }))
                add(PhoneDetail("Android", "${Build.VERSION.RELEASE ?: "Unknown"}  ·  API ${Build.VERSION.SDK_INT}"))
                add(PhoneDetail("Build ID", Build.ID.ifBlank { "-" }))
                add(PhoneDetail("Build type", Build.TYPE.ifBlank { "-" }))
                add(PhoneDetail("Build tags", Build.TAGS.ifBlank { "-" }))
                add(PhoneDetail("Incremental", Build.VERSION.INCREMENTAL.ifBlank { "-" }))
                add(PhoneDetail("Security patch", Build.VERSION.SECURITY_PATCH.ifBlank { "-" }))
                add(PhoneDetail("Bootloader", Build.BOOTLOADER.ifBlank { "-" }))
                add(PhoneDetail("Radio", Build.RADIO.ifBlank { "-" }))
                add(PhoneDetail("Fingerprint", Build.FINGERPRINT.ifBlank { "-" }))
                add(PhoneDetail("Arsitektur", architecture))
                add(PhoneDetail("ABI", abis))
                add(PhoneDetail("Layar", "${displayMetrics.widthPixels} x ${displayMetrics.heightPixels} px"))
                add(PhoneDetail("Kepadatan", "${displayMetrics.densityDpi} dpi  ·  ${displayMetrics.density}x"))
                add(PhoneDetail("Refresh rate", if (refreshRate > 0f) String.format(Locale.US, "%.1f Hz", refreshRate) else "-"))
                add(PhoneDetail("Bahasa", Locale.getDefault().toString()))
                add(PhoneDetail("Zona waktu", TimeZone.getDefault().id))
                add(PhoneDetail("Baterai", level?.let { "$it%" } ?: "-"))
                add(PhoneDetail("Suhu baterai", batteryTemp?.let { String.format(Locale.US, "%.1f°C", it) } ?: "-"))
                add(PhoneDetail("Kesehatan baterai", health))
                add(PhoneDetail("Teknologi baterai", technology))
                add(PhoneDetail("Tegangan baterai", voltage))
                add(PhoneDetail("Kondisi termal", thermalStatus))
                add(PhoneDetail("Thermal headroom", headroom?.let { String.format(Locale.US, "%.2f", it) } ?: "-"))
                add(PhoneDetail("RAM total", formatBytes(appContext, memory.totalMem)))
                add(PhoneDetail("RAM tersedia", formatBytes(appContext, memory.availMem)))
                add(PhoneDetail("Penyimpanan total", formatBytes(appContext, blockSize * stat.blockCountLong)))
                add(PhoneDetail("Penyimpanan bebas", formatBytes(appContext, blockSize * stat.availableBlocksLong)))
                add(PhoneDetail("Waktu aktif", uptimeText))
            }

            return DeviceSnapshot(
                model = modelName,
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
                details = details,
                backgroundApps = backgroundApps,
                cpuApps = cpuApps,
                installedApps = installedApps,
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

        private fun importanceName(value: Int): String = when {
            value >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_BACKGROUND -> "Background"
            value == ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE -> "Service"
            value == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "Visible"
            value == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "Foreground"
            else -> "Cached"
        }

        private fun parseCpuApps(output: String?, packageManager: PackageManager): List<CpuAppInfo> {
            if (output.isNullOrBlank()) return emptyList()
            // Format dumpsys cpuinfo: "  6.8% 1547/com.android.systemui: 5% user + ..."
            val pattern = Regex("""^\s*([0-9]+(?:\.[0-9]+)?)%\s+(\d+)[:/](\S+)""")
            val totals = mutableMapOf<String, Float>()
            output.lineSequence().forEach { line ->
                val match = pattern.find(line) ?: return@forEach
                val percent = match.groupValues[1].toFloatOrNull() ?: return@forEach
                val processName = match.groupValues[3]
                    .substringBefore(':')
                    .substringAfterLast('/')
                if (processName.isBlank()) return@forEach
                totals[processName] = (totals[processName] ?: 0f) + percent
            }
            return totals.entries
                .sortedByDescending { it.value }
                .take(6)
                .map { (processName, percent) ->
                    val label = runCatching {
                        packageManager.getApplicationLabel(packageManager.getApplicationInfo(processName, 0)).toString()
                    }.getOrDefault(processName)
                    CpuAppInfo(label, percent)
                }
        }

        private fun batteryHealthName(value: Int): String = when (value) {
            2 -> "Good"
            3 -> "Overheat"
            4 -> "Dead"
            5 -> "Over voltage"
            6 -> "Unspecified failure"
            7 -> "Cold"
            else -> "Unknown"
        }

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
