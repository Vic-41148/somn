package dev.vic41148.somn.core.data.diagnostics

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * App-private JSONL diagnostic log store for v0.2.9 shadow sensing metrics
 * (`filesDir/sensing-diagnostics`). Keeps Room strictly on schema v16 while
 * giving release-signed `.nightly` builds a user-initiated export path.
 *
 * Privacy contract: callers MUST pass numeric/enum/device metadata only —
 * never audio samples, clip paths, personal notes, moods, or recovery keys.
 */
object SensingDiagnosticLogStore {

    internal const val DIR_NAME = "sensing-diagnostics"
    internal const val MAX_FILES = 14
    internal const val MAX_BYTES_PER_FILE = 512L * 1024L

    private val lock = Any()
    private val dateFormatter = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC)

    fun append(
        context: Context,
        sessionId: Long?,
        eventType: String,
        fields: Map<String, Any?> = emptyMap()
    ) {
        appendToDir(
            dir = File(context.filesDir, DIR_NAME),
            sessionId = sessionId,
            eventType = eventType,
            fields = fields
        )
    }

    fun hasLogs(context: Context): Boolean = hasLogsInDir(File(context.filesDir, DIR_NAME))

    fun readAll(context: Context): String? = readAllFromDir(File(context.filesDir, DIR_NAME))

    fun deleteAll(context: Context): Boolean = deleteAllInDir(File(context.filesDir, DIR_NAME))

    internal fun appendToDir(
        dir: File,
        sessionId: Long?,
        eventType: String,
        fields: Map<String, Any?> = emptyMap(),
        nowMillis: Long = System.currentTimeMillis()
    ): File = synchronized(lock) {
        dir.mkdirs()
        val day = dateFormatter.format(Instant.ofEpochMilli(nowMillis))
        val target = File(dir, "diag-$day.jsonl")
        if (target.exists() && target.length() >= MAX_BYTES_PER_FILE) {
            pruneOldFiles(dir, keepCount = MAX_FILES - 1)
            val rotated = File(dir, "diag-$day-${nowMillis}.jsonl")
            rotated.appendText(formatLine(nowMillis, sessionId, eventType, fields) + "\n")
            return rotated
        }
        if (!target.exists()) {
            pruneOldFiles(dir, keepCount = MAX_FILES - 1)
        }
        target.appendText(formatLine(nowMillis, sessionId, eventType, fields) + "\n")
        return target
    }

    internal fun hasLogsInDir(dir: File): Boolean = synchronized(lock) {
        dir.isDirectory && (dir.listFiles()?.any { it.isFile && it.name.endsWith(".jsonl") && it.length() > 0 } == true)
    }

    internal fun readAllFromDir(dir: File): String? = synchronized(lock) {
        if (!dir.isDirectory) return null
        val files = dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".jsonl") }
            ?.sortedBy { it.name }
            ?: return null
        if (files.isEmpty()) return null
        val content = buildString {
            files.forEach { file ->
                append(file.readText())
                if (isNotEmpty() && last() != '\n') append('\n')
            }
        }
        content.takeIf { it.isNotBlank() }
    }

    internal fun deleteAllInDir(dir: File): Boolean = synchronized(lock) {
        if (!dir.exists()) return true
        var ok = true
        dir.listFiles()?.forEach { file ->
            if (!file.delete()) ok = false
        }
        ok
    }

    private fun pruneOldFiles(dir: File, keepCount: Int) {
        val files = dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".jsonl") }
            ?.sortedByDescending { it.name }
            ?: return
        files.drop(keepCount.coerceAtLeast(0)).forEach { it.delete() }
    }

    internal fun formatLine(
        timestampMillis: Long,
        sessionId: Long?,
        eventType: String,
        fields: Map<String, Any?>
    ): String {
        val sb = StringBuilder(128)
        sb.append('{')
        sb.append("\"ts\":").append(timestampMillis)
        sb.append(",\"session_id\":").append(sessionId ?: "null")
        sb.append(",\"event\":").append(jsonValue(eventType))
        for ((key, value) in fields) {
            sb.append(',').append(jsonValue(key)).append(':').append(jsonValue(value))
        }
        sb.append('}')
        return sb.toString()
    }

    private fun jsonValue(value: Any?): String = when (value) {
        null -> "null"
        is Boolean -> if (value) "true" else "false"
        is Int, is Long -> value.toString()
        is Float -> if (value.isFinite()) value.toString() else "null"
        is Double -> if (value.isFinite()) value.toString() else "null"
        is Number -> {
            val d = value.toDouble()
            if (d.isFinite()) value.toString() else "null"
        }
        is Map<*, *> -> buildString {
            append('{')
            value.entries.forEachIndexed { idx, (k, v) ->
                if (idx > 0) append(',')
                append(jsonValue(k.toString())).append(':').append(jsonValue(v))
            }
            append('}')
        }
        is Iterable<*> -> buildString {
            append('[')
            value.forEachIndexed { idx, item ->
                if (idx > 0) append(',')
                append(jsonValue(item))
            }
            append(']')
        }
        else -> {
            val raw = CrashLogStore.redact(value.toString())
            buildString {
                append('"')
                for (ch in raw) {
                    when (ch) {
                        '\\' -> append("\\\\")
                        '"' -> append("\\\"")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\t' -> append("\\t")
                        else -> if (ch.code < 0x20) {
                            append("\\u%04x".format(ch.code))
                        } else {
                            append(ch)
                        }
                    }
                }
                append('"')
            }
        }
    }
}
