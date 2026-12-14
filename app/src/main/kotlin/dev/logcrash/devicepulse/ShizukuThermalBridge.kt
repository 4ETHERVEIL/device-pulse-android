package dev.logcrash.devicepulse

import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import rikka.shizuku.Shizuku

data class ThermalActionResult(val success: Boolean, val message: String)

data class OemPerfResult(val accepted: List<String>, val message: String)

class ShizukuThermalBridge(
    private val activity: ComponentActivity,
    private val onState: (status: String, connected: Boolean) -> Unit,
) {
    private val requestCode = 4517

    private fun setState(status: String, connected: Boolean = false) {
        onState(status, connected)
    }

    private fun activeStatus(): String {
        val uid = runCatching { Shizuku.getUid() }.getOrNull()
        return "Shizuku aktif${uid?.let { " (UID $it)" } ?: ""}"
    }

    private val permissionListener: Shizuku.OnRequestPermissionResultListener =
        object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode != this@ShizukuThermalBridge.requestCode) return
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    setState(activeStatus(), true)
                } else {
                    setState("Izin Shizuku ditolak")
                }
            }
        }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        activity.runOnUiThread { connect() }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        setState("Shizuku tidak aktif")
    }

    fun start() {
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        if (!Shizuku.pingBinder()) setState("Shizuku belum aktif; jalankan Shizuku untuk sensor lanjutan")
    }

    /** Izin cukup disetujui sekali; setelah itu sambung otomatis tiap aplikasi dibuka. */
    fun connect() {
        if (!Shizuku.pingBinder()) {
            setState("Jalankan Shizuku, lalu buka ulang aplikasi")
            return
        }
        if (Shizuku.isPreV11()) {
            setState("Perbarui Shizuku ke versi 11 atau lebih baru")
            return
        }
        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                setState(activeStatus(), true)
            } else {
                setState("Meminta izin Shizuku…")
                Shizuku.requestPermission(requestCode)
            }
        } catch (error: Throwable) {
            setState("Gagal menghubungkan Shizuku: ${error.message ?: "error"}")
        }
    }

    /**
     * Jalankan dumpsys lewat proses jarak jauh Shizuku. Tidak memakai UserService,
     * yang pada beberapa perangkat bind-nya menggantung tanpa onServiceConnected.
     */
    fun readTemperatures(): String? {
        val dump = runShell("/system/bin/dumpsys hardware_properties") ?: return null
        return runCatching { ThermalUserService().readFromDump(dump) }.getOrNull()
    }

    fun readCpuInfo(): String? = runShell("/system/bin/dumpsys cpuinfo")

    private fun runShell(command: String): String? {
        if (!Shizuku.pingBinder()) return null
        return runCatching {
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return null
            // newProcess disembunyikan oleh API Shizuku, dipanggil lewat reflection.
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
            ).apply { isAccessible = true }
            val process = method.invoke(
                null,
                arrayOf("/system/bin/sh", "-c", command),
                null,
                null,
            ) as Process
            process.inputStream.bufferedReader().use { it.readText() }
        }.getOrNull()
    }

    /** Best-effort: tulis mode thermal_zone. Butuh root; mode ADB biasanya ditolak. */
    fun setThermalControl(disable: Boolean): ThermalActionResult {
        val value = if (disable) "disabled" else "enabled"
        val command = """
            if command -v su >/dev/null 2>&1; then
              su -c 'for z in /sys/class/thermal/thermal_zone*/mode; do echo $value > ${'$'}z 2>/dev/null; done' >/dev/null 2>&1 && echo ROOT_OK || echo ROOT_FAIL
            elif [ -w /sys/class/thermal/thermal_zone0/mode ]; then
              for z in /sys/class/thermal/thermal_zone*/mode; do echo $value > ${'$'}z 2>/dev/null; done
              echo SHELL_OK
            else
              echo NO_PERMISSION
            fi
        """.trimIndent()
        val output = runShell(command)
            ?: return ThermalActionResult(false, "Gagal menjalankan perintah. Pastikan Shizuku aktif.")
        val ok = output.contains("ROOT_OK") || output.contains("SHELL_OK")
        val message = when {
            ok && output.contains("ROOT_OK") ->
                if (disable) "Thermal berhasil dinonaktifkan (akses root)." else "Thermal berhasil diaktifkan kembali (akses root)."
            ok ->
                if (disable) "Thermal berhasil dinonaktifkan (akses shell)." else "Thermal berhasil diaktifkan kembali (akses shell)."
            output.contains("NO_PERMISSION") || output.contains("ROOT_FAIL") ->
                "Gagal: mode ADB tidak punya izin menulis sysfs thermal. Perlu Shizuku root/Sui."
            else -> "Hasil: ${output.take(120).ifBlank { "tanpa output" }}"
        }
        return ThermalActionResult(ok, message)
    }

    /**
     * Coba kunci performa umum milik vendor lewat `settings put global`.
     * Tidak butuh root; hasil dibaca balik supaya jelas kunci mana yang diterima.
     */
    fun setOemPerformance(enable: Boolean): OemPerfResult {
        val value = if (enable) "1" else "0"
        val keys = listOf(
            "performance_mode",
            "perf_mode",
            "game_mode",
            "gaming_mode",
            "device_performance_mode",
            "sys_perf_mode",
            "boost_mode",
            "high_performance_mode",
        )
        val command = buildString {
            keys.forEach { key ->
                append("settings put global $key $value >/dev/null 2>&1; ")
                append("echo '$key|\$(settings get global $key 2>/dev/null)'; ")
            }
        }
        val output = runShell(command)
            ?: return OemPerfResult(emptyList(), "Gagal menjalankan perintah. Pastikan Shizuku aktif.")
        val accepted = output.lineSequence().mapNotNull { line ->
            val parts = line.split("|", limit = 2)
            if (parts.size == 2 && parts[1].trim() == value) parts[0] else null
        }.toList()
        val message = if (accepted.isEmpty()) {
            "Tidak ada kunci performa OEM yang merespons di perangkat ini."
        } else {
            "Kunci diterima: ${accepted.joinToString(", ")}"
        }
        return OemPerfResult(accepted, message)
    }

    fun close() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionListener)
    }
}
