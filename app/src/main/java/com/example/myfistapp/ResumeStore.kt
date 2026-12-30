package com.example.myfistapp

import android.content.Context
import androidx.core.content.edit

/** Запоминает, на каком времени остановился каждый фильм (ключ — адрес файла). */
class ResumeStore(context: Context) {
    private val prefs = context.getSharedPreferences("resume_positions", Context.MODE_PRIVATE)

    /** Время, на котором остановился просмотр; 0 — фильм не начинали или он уже досмотрен до конца. */
    fun get(url: String): Long = prefs.getLong(url, 0L).coerceAtLeast(0L)

    /** Фильм досмотрен до конца: плеер дошёл до конца и закрылся. */
    fun isWatched(url: String): Boolean = prefs.getLong(url, 0L) == WATCHED

    /** Сохраняет позицию. Начало (первые секунды) и конец фильма не запоминаем: тогда фильм откроется сначала. */
    fun save(url: String, positionMs: Long, durationMs: Long) {
        if (positionMs < 0) return
        val nearEnd = durationMs > 0 && positionMs > durationMs - 30_000
        // Уже досмотренный фильм просто открыли и закрыли в первые секунды — отметка «просмотрен» остаётся
        if (positionMs < 10_000 && isWatched(url)) return
        prefs.edit {
            if (positionMs < 10_000 || nearEnd) remove(url) else putLong(url, positionMs)
        }
    }

    /** Отмечает фильм как досмотренный до конца. */
    fun markWatched(url: String) {
        prefs.edit { putLong(url, WATCHED) }
    }

    private companion object {
        /** Особое значение: фильм просмотрен полностью (обычная позиция всегда положительная). */
        const val WATCHED = -1L
    }
}

/** Подпись для описания фильма в списке: «просмотрен» для досмотренного до конца или время, до которого он просмотрен. */
fun resumeLabel(positionMs: Long, watched: Boolean): String? = when {
    watched -> "просмотрен"
    positionMs > 0 -> "просмотрено до " + formatResumeTime(positionMs)
    else -> null
}

/** Время в формате М:СС или Ч:ММ:СС. */
fun formatResumeTime(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
