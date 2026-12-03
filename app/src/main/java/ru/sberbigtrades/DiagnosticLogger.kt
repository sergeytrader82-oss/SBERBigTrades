package ru.sberbigtrades

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DiagnosticLogger {
    private const val FILE_NAME = "bigtrades_diagnostics.log"
    private const val MAX_BYTES = 1_500_000
    @Volatile private var installed = false
    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    @Synchronized fun log(context: Context, tag: String, message: String, throwable: Throwable? = null) {
        try {
            val target = file(context)
            if (target.length() > MAX_BYTES) {
                val backup = File(context.filesDir, FILE_NAME + ".old")
                if (backup.exists()) backup.delete()
                target.renameTo(backup)
            }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val details = throwable?.let {
                val writer = StringWriter()
                it.printStackTrace(PrintWriter(writer))
                "\n" + writer.toString()
            } ?: ""
            target.appendText("$stamp [$tag] $message$details\n", Charsets.UTF_8)
        } catch (_: Exception) { }
    }
    fun read(context: Context): String = try { file(context).readText(Charsets.UTF_8) } catch (_: Exception) { "" }
    fun clear(context: Context) { try { file(context).writeText("", Charsets.UTF_8) } catch (_: Exception) { } }

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        log(app, "APP", "Diagnostic logger installed; Android " + Build.VERSION.SDK_INT + "; device=" + Build.MODEL)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            log(app, "CRASH", "Uncaught exception on thread " + thread.name, error)
            previous?.uncaughtException(thread, error)
        }
    }
}
