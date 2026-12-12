package dev.logcrash.devicepulse

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.activity.ComponentActivity
import rikka.shizuku.Shizuku

class ShizukuThermalBridge(
    private val activity: ComponentActivity,
    private val onState: (status: String, connected: Boolean) -> Unit,
) {
    @Volatile private var reader: IPrivilegedThermalReader? = null
    private var isBound = false
    private var retryCount = 0
    private val mainHandler = Handler(Looper.getMainLooper())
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

    /**
     * Kalau bindUserService tidak menghasilkan onServiceConnected (misalnya
     * Shizuku baru restart atau koneksi lama menggantung), lepas dan coba lagi.
     */
    private val retryRunnable: Runnable = object : Runnable {
        override fun run() {
            if (reader != null || !isBound || !Shizuku.pingBinder()) return
            if (retryCount >= 3) {
                setState("Shizuku tidak merespons; buka Shizuku, lalu tekan Sambungkan")
                isBound = false
                return
            }
            retryCount++
            runCatching { Shizuku.unbindUserService(args, serviceConnection, false) }
            isBound = false
            bindReader() // bindReader menjadwalkan pengecekan berikutnya.
        }
    }

    private val serviceConnection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            mainHandler.removeCallbacks(retryRunnable)
            retryCount = 0
            reader = IPrivilegedThermalReader.Stub.asInterface(service)
            val identity = runCatching { Shizuku.getUid() }.getOrNull()
            setState("Shizuku aktif${identity?.let { " (UID $it)" } ?: ""}", true)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            reader = null
            isBound = false
            mainHandler.removeCallbacks(retryRunnable)
            setState("Koneksi Shizuku terputus")
        }
    }

    private val permissionListener: Shizuku.OnRequestPermissionResultListener =
        object : Shizuku.OnRequestPermissionResultListener {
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
        mainHandler.removeCallbacks(retryRunnable)
        reader = null
        isBound = false
        retryCount = 0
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
        if (reader != null) {
            setState("Shizuku aktif", true)
            return
        }
        try {
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                setState("Meminta izin Shizuku…")
                Shizuku.requestPermission(requestCode)
                return
            }
            // Koneksi lama yang menggantung dilepas dulu supaya bind baru benar-benar jalan.
            if (isBound) {
                runCatching { Shizuku.unbindUserService(args, serviceConnection, false) }
                isBound = false
            }
            bindReader()
        } catch (error: Throwable) {
            setState("Gagal menghubungkan Shizuku: ${error.message ?: "error"}")
        }
    }

    fun readTemperatures(): String? = runCatching { reader?.readTemperatures() }.getOrNull()

    fun close() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        mainHandler.removeCallbacks(retryRunnable)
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
            mainHandler.removeCallbacks(retryRunnable)
            mainHandler.postDelayed(retryRunnable, 2_000)
        } catch (error: Throwable) {
            setState("Gagal menyambungkan Shizuku: ${error.message ?: "error"}")
        }
    }
}
