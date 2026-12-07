package dev.logcrash.devicepulse

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import androidx.activity.ComponentActivity
import rikka.shizuku.Shizuku

class ShizukuThermalBridge(
    private val activity: ComponentActivity,
    private val onStatus: (String) -> Unit,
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

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            reader = IPrivilegedThermalReader.Stub.asInterface(service)
            val identity = runCatching { Shizuku.getUid() }.getOrNull()
            onStatus("Shizuku aktif${identity?.let { " (UID $it)" } ?: ""}")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            reader = null
            onStatus("Koneksi Shizuku terputus")
        }
    }

    private val permissionListener = object : Shizuku.OnRequestPermissionResultListener {
        override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
            if (requestCode != this@ShizukuThermalBridge.requestCode) return
            if (grantResult == PackageManager.PERMISSION_GRANTED) bindReader()
            else onStatus("Izin Shizuku ditolak")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        onStatus("Shizuku terdeteksi; tekan Sambungkan")
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        reader = null
        onStatus("Shizuku tidak aktif")
    }

    fun start() {
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        if (!Shizuku.pingBinder()) onStatus("Shizuku belum aktif (opsional)")
    }

    fun connect() {
        if (!Shizuku.pingBinder()) {
            onStatus("Jalankan Shizuku, lalu tekan Sambungkan")
            return
        }
        if (Shizuku.isPreV11()) {
            onStatus("Perbarui Shizuku ke versi 11 atau lebih baru")
            return
        }
        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) bindReader()
            else Shizuku.requestPermission(requestCode)
        } catch (error: Throwable) {
            onStatus("Gagal meminta akses Shizuku: ${error.message ?: "error"}")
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
            onStatus("Memulai pembaca sensor Shizuku…")
        } catch (error: Throwable) {
            onStatus("Gagal menyambungkan Shizuku: ${error.message ?: "error"}")
        }
    }
}
