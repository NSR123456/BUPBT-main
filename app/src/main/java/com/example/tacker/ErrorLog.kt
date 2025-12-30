package com.example.tacker

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Centralized error logging for tracking and uploads.
 * Stores errors in memory and persists recent ones to SharedPreferences.
 */
object ErrorLog {
    
    private const val PREFS_NAME = "error_log_prefs"
    private const val KEY_ERRORS = "errors"
    private const val MAX_ERRORS = 100
    private const val MAX_PERSISTED_ERRORS = 50
    
    data class ErrorEntry(
        val timestamp: Long,
        val tag: String,
        val message: String,
        val details: String? = null
    ) {
        fun format(): String {
            val df = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
            val time = df.format(Date(timestamp))
            val detailStr = if (details != null) "\n    $details" else ""
            return "[$time] $tag: $message$detailStr"
        }
        
        fun serialize(): String = "$timestamp|$tag|$message|${details ?: ""}"
        
        companion object {
            fun deserialize(s: String): ErrorEntry? {
                val parts = s.split("|", limit = 4)
                if (parts.size < 3) return null
                return ErrorEntry(
                    timestamp = parts[0].toLongOrNull() ?: return null,
                    tag = parts[1],
                    message = parts[2],
                    details = parts.getOrNull(3)?.takeIf { it.isNotEmpty() }
                )
            }
        }
    }
    
    private val errors = CopyOnWriteArrayList<ErrorEntry>()
    private var prefs: SharedPreferences? = null
    
    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        loadFromPrefs()
    }
    
    private fun loadFromPrefs() {
        val stored = prefs?.getString(KEY_ERRORS, null) ?: return
        val loaded = stored.split("\n")
            .mapNotNull { ErrorEntry.deserialize(it) }
            .takeLast(MAX_PERSISTED_ERRORS)
        errors.clear()
        errors.addAll(loaded)
    }
    
    private fun saveToPrefs() {
        val toSave = errors.takeLast(MAX_PERSISTED_ERRORS)
            .joinToString("\n") { it.serialize() }
        prefs?.edit()?.putString(KEY_ERRORS, toSave)?.apply()
    }
    
    fun log(tag: String, message: String, details: String? = null) {
        val entry = ErrorEntry(
            timestamp = System.currentTimeMillis(),
            tag = tag,
            message = message,
            details = details
        )
        errors.add(entry)
        
        // Trim if too many
        while (errors.size > MAX_ERRORS) {
            errors.removeAt(0)
        }
        
        // Persist
        saveToPrefs()
        
        // Also log to Android logcat
        android.util.Log.e(tag, "$message ${details ?: ""}")
    }
    
    fun logException(tag: String, message: String, e: Throwable) {
        log(tag, message, "${e.javaClass.simpleName}: ${e.message}")
    }
    
    fun getAll(): List<ErrorEntry> = errors.toList().sortedByDescending { it.timestamp }
    
    fun getRecent(count: Int = 20): List<ErrorEntry> = 
        errors.toList().sortedByDescending { it.timestamp }.take(count)
    
    fun clear() {
        errors.clear()
        prefs?.edit()?.remove(KEY_ERRORS)?.apply()
    }
    
    fun hasErrors(): Boolean = errors.isNotEmpty()
    
    fun getErrorCount(): Int = errors.size
    
    fun getFormatted(): String = getAll().joinToString("\n\n") { it.format() }
}
