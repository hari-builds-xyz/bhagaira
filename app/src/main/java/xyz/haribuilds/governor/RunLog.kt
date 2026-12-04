package xyz.haribuilds.governor

import android.content.Context
import android.os.SystemClock
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Append-only CSV logs for one session, written off the caller's thread.
 *
 * Files land in the app's external files dir so they can be pulled without root:
 *   adb pull /sdcard/Android/data/xyz.haribuilds.governor/files/sessions
 *
 * Every row starts with SystemClock.elapsedRealtimeNanos(), which keeps counting
 * while the phone sleeps, so streams on different clocks can be aligned later.
 */
class RunLog(context: Context) {
    val dir: File
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "runlog") }
    private val files = mutableMapOf<String, BufferedWriter>()

    init {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        dir = File(context.getExternalFilesDir(null), "sessions/$stamp").apply { mkdirs() }
    }

    /** Write one row to `<stream>.csv`. The header is written on first use. */
    fun row(stream: String, header: String, vararg fields: Any?) {
        val t = SystemClock.elapsedRealtimeNanos()
        val wall = System.currentTimeMillis()
        val line = buildString {
            append(t).append(',').append(wall)
            for (f in fields) append(',').append(f?.toString()?.replace(',', ';') ?: "")
        }
        writer.execute {
            val w = files.getOrPut(stream) {
                File(dir, "$stream.csv").bufferedWriter().also {
                    it.write("elapsed_ns,wall_ms,$header\n")
                }
            }
            w.write(line)
            w.write("\n")
        }
    }

    fun event(source: String, message: String) {
        Status.post("$source: $message")
        row("events", "source,message", source, message)
    }

    /** Flush periodically so a killed process loses at most a few seconds. */
    fun flush() = writer.execute { files.values.forEach { it.flush() } }

    fun close() {
        writer.execute { files.values.forEach { it.flush(); it.close() }; files.clear() }
        writer.shutdown()
    }
}

/** Last few status lines, polled by the activity. Process-local and best-effort. */
object Status {
    private val lines = ArrayDeque<String>()
    @Volatile var running = false

    @Synchronized fun post(line: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        lines.addLast("$ts  $line")
        while (lines.size > 40) lines.removeFirst()
    }

    @Synchronized fun snapshot(): String = lines.reversed().joinToString("\n")
}
