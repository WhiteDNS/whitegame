package com.whitegame.app.log

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LogLevel { INFO, WARN, ERROR }

data class LogEntry(val at: Long, val level: LogLevel, val text: String)

/**
 * Recent connection events (connect, drop, failover, DNS changes) for the in-app log.
 * Memory only and bounded: it resets with the app, and callers never pass configs or keys.
 */
object EventLog {
    private const val LIMIT = 300

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun info(text: String) = add(LogLevel.INFO, text)
    fun warn(text: String) = add(LogLevel.WARN, text)
    fun error(text: String) = add(LogLevel.ERROR, text)

    @Synchronized
    fun add(level: LogLevel, text: String, at: Long = System.currentTimeMillis()) {
        // Collapse a message repeated back to back, so a flapping state cannot flood the log.
        val latest = _entries.value.firstOrNull()
        if (latest != null && latest.level == level && latest.text == text) return
        _entries.value = (listOf(LogEntry(at, level, text)) + _entries.value).take(LIMIT)
    }

    @Synchronized
    fun clear() {
        _entries.value = emptyList()
    }

    fun time(at: Long): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(at))

    /** Oldest first, one line each, for copying into a bug report. */
    fun export(): String = _entries.value.asReversed().joinToString("\n") { "${time(it.at)} ${it.level} ${it.text}" }
}
