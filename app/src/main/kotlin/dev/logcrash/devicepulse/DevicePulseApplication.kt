package dev.logcrash.devicepulse

import android.app.Application

class DevicePulseApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        CrashReporter.collectPreviousExits(this)
    }
}
