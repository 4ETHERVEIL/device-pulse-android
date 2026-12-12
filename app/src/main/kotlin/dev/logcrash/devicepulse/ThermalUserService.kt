package dev.logcrash.devicepulse

import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Runs inside Shizuku's shell/root user-service process. */
class ThermalUserService : IPrivilegedThermalReader.Stub() {
    override fun readTemperatures(): String = readFromDump(dumpsysHardwareProperties())

    /** Dipakai juga dari proses aplikasi lewat Shizuku.newProcess(). */
    fun readFromDump(hardwareDump: String): String {
        val zones = readThermalZones()
        val cpu = temperatureFromDump(hardwareDump, "CPU temperatures")
            ?: zones.filter { it.label == "CPU" }.maxOfOrNull { it.celsius }
        val gpu = temperatureFromDump(hardwareDump, "GPU temperatures")
            ?: zones.filter { it.label == "GPU" }.maxOfOrNull { it.celsius }
        return buildString {
            appendLine("CPU=${cpu ?: ""}")
            appendLine("GPU=${gpu ?: ""}")
            zones.forEach { sensor ->
                val safeName = sensor.sensorName.replace('|', '_').replace('\n', ' ')
                appendLine("SENSOR=$safeName|${sensor.celsius}")
            }
        }
    }

    private fun dumpsysHardwareProperties(): String = runCatching {
        val process = Runtime.getRuntime().exec(arrayOf("/system/bin/dumpsys", "hardware_properties"))
        if (!process.waitFor(2500, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            ""
        } else {
            process.inputStream.bufferedReader().use { it.readText() }
        }
    }.getOrDefault("")

    private fun temperatureFromDump(output: String, heading: String): Float? {
        val line = output.lineSequence().firstOrNull { it.contains(heading, ignoreCase = true) } ?: return null
        return Regex("[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][-+]?\\d+)?")
            .findAll(line.substringAfter(':', ""))
            .mapNotNull { it.value.toFloatOrNull() }
            .filter { it.isFinite() && it in 1f..150f }
            .maxOrNull()
    }

    private fun readThermalZones(): List<TemperatureReading> {
        val result = mutableListOf<TemperatureReading>()
        listOf("/sys/class/thermal", "/sys/devices/virtual/thermal").forEach { path ->
            runCatching { File(path).listFiles().orEmpty() }
                .getOrDefault(emptyArray())
                .filter { it.name.startsWith("thermal_zone") }
                .forEach { zone ->
                    runCatching {
                        val name = File(zone, "type").readText().trim().lowercase(Locale.ROOT)
                        val raw = File(zone, "temp").readText().trim().toFloatOrNull() ?: return@runCatching
                            toReading(name.ifBlank { zone.name }, raw)?.let(result::add)
                    }
                }
        }

        runCatching { File("/sys/class/hwmon").listFiles().orEmpty() }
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
                            val name = listOf(hwmonName, label).filter(String::isNotBlank)
                                .joinToString(" ").ifBlank { input.name }
                            input.readText().trim().toFloatOrNull()?.let { raw ->
                                toReading(name, raw)?.let(result::add)
                            }
                        }
                    }
            }
        return result
    }

    private fun toReading(name: String, raw: Float): TemperatureReading? {
        val value = when {
            raw >= 10_000f || raw <= -10_000f -> raw / 1_000f
            raw >= 200f || raw <= -200f -> raw / 10f
            else -> raw
        }
        if (!value.isFinite() || value !in 1f..150f) return null
        val lower = name.lowercase(Locale.ROOT)
        val label = when {
            listOf("gpu", "mali", "adreno", "gpuss", "g3d", "graphics").any { lower.contains(it) } -> "GPU"
            listOf("cpu", "soc", "ap_ntc", "ap-ntc", "ap_therm", "ap-therm", "mtktsap", "cluster").any { lower.contains(it) } -> "CPU"
            listOf("battery", "batt").any { lower.contains(it) } -> "Baterai"
            listOf("skin", "shell", "case").any { lower.contains(it) } -> "Permukaan"
            else -> name
        }
        return TemperatureReading(label, value, name)
    }
}
