package com.example.myfistapp

import android.content.Context
import androidx.core.content.edit

/** Запоминает, на каком времени остановился каждый фильм (ключ — адрес файла). */
class ResumeStore(context: Context) {
    private val prefs = context.getSharedPreferences("resume_positions", Context.MODE_PRIVATE)

    fun get(url: String): Long = prefs.getLong(url, 0L)

    /** Сохраняет позицию. Начало (первые секунды) и конец фильма не запоминаем: тогда фильм откроется сначала. */
    fun save(url: String, positionMs: Long, durationMs: Long) {
        if (positionMs < 0) return
        val nearEnd = durationMs > 0 && positionMs > durationMs - 30_000
        prefs.edit {
            if (positionMs < 10_000 || nearEnd) remove(url) else putLong(url, positionMs)
        }
    }
}
