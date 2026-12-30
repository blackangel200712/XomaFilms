package com.example.myfistapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResumeLabelTest {
    @Test
    fun watchedMovieShowsWatchedInsteadOfTime() {
        assertEquals("просмотрен", resumeLabel(positionMs = 0L, watched = true))
        assertEquals("просмотрен", resumeLabel(positionMs = 3_600_000L, watched = true))
    }

    @Test
    fun notStartedMovieHasNoLabel() {
        assertNull(resumeLabel(positionMs = 0L, watched = false))
        assertNull(resumeLabel(positionMs = -1L, watched = false))
    }

    @Test
    fun partialWatchShowsStopTime() {
        // 42 мин 15 с
        assertEquals("просмотрено до 42:15", resumeLabel(positionMs = (42 * 60 + 15) * 1000L, watched = false))
        // 1 ч 23 мин 45 с
        assertEquals("просмотрено до 1:23:45", resumeLabel(positionMs = (3600 + 23 * 60 + 45) * 1000L, watched = false))
        // 10 секунд
        assertEquals("просмотрено до 0:10", resumeLabel(positionMs = 10_000L, watched = false))
        // ровно час
        assertEquals("просмотрено до 1:00:00", resumeLabel(positionMs = 3_600_000L, watched = false))
        // 59 мин 59 с
        assertEquals("просмотрено до 59:59", resumeLabel(positionMs = (59 * 60 + 59) * 1000L, watched = false))
    }

    @Test
    fun secondsAreRoundedDown() {
        assertEquals("просмотрено до 1:05", resumeLabel(positionMs = 65_999L, watched = false))
    }
}
