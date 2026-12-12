package dev.logcrash.devicepulse

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import androidx.activity.ComponentActivity
import rikka.shizuku.Shizuku

class ShizukuThermalBridge(
    private val activity: ComponentActivity,
    private val onState: (status: String, connected: Boolean) -> Unit,
) {
    @Volatile private var reader: IPrivilegedThermalReader? = null
    private var isBound = false
    private val requestCode = 4517
    private val args = Shizuku.UserServiceArgs(
        ComponentName(activity, ThermalUserService::class.java),
    ).processNameSuffix("thermal_reader")
        .tag("device-pulse-thermal-reader")
        .version(1)
        .daemon(false)

    private fun setState(status: String, connected: Boolean = false) {
        onState(status, connected)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            reader = IPrivilegedThermalReader.Stub.asInterface(service)
            val identity = runCatching { Shizuku.getUid() }.getOrNull()
            setState("Shizuku aktif${identity?.let { " (UID $it)" } ?: ""}", true)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            reader = null
            isBound = false
            setState("Koneksi Shizuku terputus")
        }
    }

    private val permissionListener = object : Shizuku.OnRequestPermissionResultListener {
        override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
            if (requestCode != this@ShizukuThermalBridge.requestCode) return
            if (grantResult == PackageManager.PERMISSION_GRANTED) bindReader()
            else setState("Izin Shizuku ditolak")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        // Sambung otomatis begitu Shizuku tersedia (termasuk saat aplikasi dibuka),
        // supaya suhu CPU/GPU muncul tanpa perlu menekan tombol berulang kali.
        activity.runOnUiThread { connect() }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        reader = null
        isBound = false
        setState("Shizuku tidak aktif")
    }

    fun start() {
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        // Listener sticky di atas yang memanggil connect() otomatis saat Shizuku sudah aktif.
        if (!Shizuku.pingBinder()) setState("Shizuku belum aktif; jalankan Shizuku untuk sensor lanjutan")
    }

    /**
     * Dipanggil otomatis saat Shizuku terdeteksi. Kalau izin sudah pernah diberikan,
     * pembacaan sensor langsung berjalan tanpa klik. Izin baru hanya perlu disetujui
     * sekali lewat dialog Shizuku saat pertama kali aplikasi dipakai.
     */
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
                bindReader()
            } else {
                setState("Meminta izin Shizuku…")
                Shizuku.requestPermission(requestCode)
            }
        } catch (error: Throwable) {
            setState("Gagal menghubungkan Shizuku: ${error.message ?: "error"}")
        }
    }

    fun readTemperatures(): String? = runCatching { reader?.readTemperatures() }.getOrNull()

    fun close() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        if (isBound) runCatching { Shizuku.unbindUserService(args, serviceConnection, true) }
        isBound = false
        reader = null
    }

    private fun bindReader() {
        if (isBound) return
        try {
            Shizuku.bindUserService(args, serviceConnection)
            isBound = true
            setState("Memulai pembaca sensor Shizuku…")
        } catch (error: Throwable) {
            setState("Gagal menyambungkan Shizuku: ${error.message ?: "error"}")
        }
    }
}
