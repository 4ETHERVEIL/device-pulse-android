package dev.logcrash.devicepulse

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashReporter {
    private const val FOLDER_NAME = "Log Crash Dev"
    private const val PREFS = "crash_reporter"
    private const val LAST_EXIT_TIME = "last_saved_exit_time"
    private var installed = false

    @Synchronized
    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val report = buildString {
                    appendLine("Device Pulse crash report")
                    appendLine("Time: ${Date()}")
                    appendLine("Thread: ${thread.name}")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    appendLine()
                    appendLine("Stack trace:")
                    appendLine(throwable.stackTraceToString())
                }
                writeAndExport(appContext, report, "crash")
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    fun collectPreviousExits(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val lastSaved = prefs.getLong(LAST_EXIT_TIME, 0L)
            val crashReasons = setOf(
                ApplicationExitReasons.CRASH,
                ApplicationExitReasons.CRASH_NATIVE,
                ApplicationExitReasons.ANR,
            )
            val exits = manager.getHistoricalProcessExitReasons(context.packageName, 0, 12)
                .orEmpty()
                .filter { it.timestamp > lastSaved && it.reason in crashReasons }
                .sortedBy { it.timestamp }

            exits.forEach { exit ->
                val trace = exit.traceInputStream?.use(::readLimitedTrace).orEmpty()
                val report = buildString {
                    appendLine("Device Pulse process exit report")
                    appendLine("Time: ${Date(exit.timestamp)}")
                    appendLine("Reason: ${reasonName(exit.reason)} (${exit.reason})")
                    appendLine("Description: ${exit.description ?: "(none)"}")
                    appendLine("Status: ${exit.status}")
                    appendLine("Process: ${exit.processName ?: context.packageName}")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    if (trace.isNotBlank()) {
                        appendLine()
                        appendLine("System trace:")
                        appendLine(trace)
                    }
                }
                writeAndExport(context, report, "exit", exit.timestamp)
                prefs.edit().putLong(LAST_EXIT_TIME, exit.timestamp).commit()
            }
        }
    }

    private fun writeAndExport(
        context: Context,
        contents: String,
        prefix: String,
        timestamp: Long = System.currentTimeMillis(),
    ) {
        val fileName = "${prefix}_${timestampLabel(timestamp)}.txt"
        val pendingDir = File(context.filesDir, "pending_crash_logs")
        pendingDir.mkdirs()
        val pendingFile = File(pendingDir, fileName)
        pendingFile.writeText(contents)
        if (exportToDownloads(context, pendingFile, fileName)) {
            pendingFile.delete()
        }
    }

    private fun exportToDownloads(context: Context, source: File, fileName: String): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            exportWithMediaStore(context, source, fileName)
        } else {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: context.filesDir
            val destinationDir = File(base, FOLDER_NAME)
            if (!destinationDir.exists() && !destinationDir.mkdirs()) return false
            runCatching { source.copyTo(File(destinationDir, fileName), overwrite = true) }
                .isSuccess
        }
    }

    private fun exportWithMediaStore(context: Context, source: File, fileName: String): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER_NAME",
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return false
        val copied = runCatching {
            resolver.openOutputStream(uri, "w")?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: error("Could not open crash log output stream")
        }.isSuccess
        if (copied) {
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null,
            )
        } else {
            resolver.delete(uri, null, null)
        }
        return copied
    }

    private fun readLimitedTrace(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        val limit = 512 * 1024
        while (output.size() < limit) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size()))
            if (count <= 0) break
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitReasons.CRASH -> "Java/Kotlin crash"
        ApplicationExitReasons.CRASH_NATIVE -> "Native crash"
        ApplicationExitReasons.ANR -> "ANR"
        else -> "Other"
    }

    private fun timestampLabel(timestamp: Long): String =
        SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(timestamp))

    private object ApplicationExitReasons {
        const val CRASH = 4
        const val CRASH_NATIVE = 5
        const val ANR = 6
    }
}
