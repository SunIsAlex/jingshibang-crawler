package com.jingshibang.crawler.util

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel(val priority: Int, val tag: String) {
    DEBUG(10, "DEBUG"),
    INFO(20, "INFO"),
    WARN(30, "WARN"),
    ERROR(40, "ERROR"),
}

data class LogEntry(
    val timestampMs: Long,
    val level: LogLevel,
    val event: String,
    val message: String,
) {
    fun formatLine(): String {
        val timeStr = synchronized(TIME_FORMAT) { TIME_FORMAT.format(Date(timestampMs)) }
        return "$timeStr [${level.tag}] [$event] $message"
    }

    companion object {
        private val TIME_FORMAT = SimpleDateFormat("HH:mm:ss", Locale.US)
    }
}

object Redactor {
    private val querySecretRegex =
        Regex("""([?&](?:token|access_token|session|authorization|wechat_flag)=)[^&\s]+""", RegexOption.IGNORE_CASE)
    private val bearerRegex =
        Regex("""Bearer\s+[A-Za-z0-9._~+/=-]+""", RegexOption.IGNORE_CASE)
    private val skKeyRegex = Regex("""sk-[A-Za-z0-9_-]{12,}""")
    private val phoneRegex = Regex("""1[3-9]\d{9}""")
    private val secretKeyRegex =
        Regex("""cookie|authorization|token|session|api[_-]?key|phone|mobile|openid|\buid\b|user[_-]?id|wechat[_-]?flag""", RegexOption.IGNORE_CASE)

    fun redactText(input: String): String {
        return input
            .replace(querySecretRegex, "$1[REDACTED]")
            .replace(bearerRegex, "Bearer [REDACTED]")
            .replace(skKeyRegex, "[REDACTED_API_KEY]")
            .replace(phoneRegex, "[REDACTED_PHONE]")
    }

    fun redactValue(value: Any?): Any? {
        return when (value) {
            null -> null
            is String -> redactText(value)
            is List<*> -> value.map { redactValue(it) }
            is Array<*> -> value.map { redactValue(it) }
            is Map<*, *> -> value.entries.associate { (k, v) ->
                val key = k?.toString().orEmpty()
                key to if (secretKeyRegex.containsMatchIn(key)) "[REDACTED]" else redactValue(v)
            }
            else -> value
        }
    }

    fun redactMetaToJson(meta: Map<String, Any?>): String {
        if (meta.isEmpty()) return ""
        val obj = JSONObject()
        for ((k, v) in meta) {
            val safe = if (secretKeyRegex.containsMatchIn(k)) "[REDACTED]" else toJsonCompatible(redactValue(v))
            obj.put(k, safe)
        }
        return obj.toString()
    }

    private fun toJsonCompatible(value: Any?): Any {
        return when (value) {
            null -> JSONObject.NULL
            is List<*> -> JSONArray().apply { value.forEach { put(toJsonCompatible(it)) } }
            is Map<*, *> -> JSONObject().apply {
                value.forEach { (k, v) -> put(k?.toString().orEmpty(), toJsonCompatible(v)) }
            }
            else -> value
        }
    }
}

object AppLogger {
    private const val ANDROID_TAG = "JingshibangCrawler"
    private const val MAX_ENTRIES = 500
    private val lock = Any()
    private val buffer = ArrayDeque<LogEntry>(MAX_ENTRIES)
    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    @Volatile
    var minLevel: LogLevel = LogLevel.INFO

    fun log(level: LogLevel, event: String, meta: Map<String, Any?> = emptyMap()) {
        if (level.priority < minLevel.priority) return
        val suffix = Redactor.redactMetaToJson(meta)
        val line = if (suffix.isEmpty()) "" else suffix
        val entry = LogEntry(System.currentTimeMillis(), level, event, line)

        synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
            _logs.value = buffer.toList()
        }

        val logLine = "[$event]${if (line.isEmpty()) "" else " $line"}"
        try {
            when (level) {
                LogLevel.DEBUG -> Log.d(ANDROID_TAG, logLine)
                LogLevel.INFO -> Log.i(ANDROID_TAG, logLine)
                LogLevel.WARN -> Log.w(ANDROID_TAG, logLine)
                LogLevel.ERROR -> Log.e(ANDROID_TAG, logLine)
            }
        } catch (_: Throwable) {
            // Safe no-op in pure JVM unit tests
        }
    }

    fun debug(event: String, meta: Map<String, Any?> = emptyMap()) = log(LogLevel.DEBUG, event, meta)
    fun info(event: String, meta: Map<String, Any?> = emptyMap()) = log(LogLevel.INFO, event, meta)
    fun warn(event: String, meta: Map<String, Any?> = emptyMap()) = log(LogLevel.WARN, event, meta)
    fun error(event: String, meta: Map<String, Any?> = emptyMap()) = log(LogLevel.ERROR, event, meta)

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _logs.value = emptyList()
        }
    }
}
