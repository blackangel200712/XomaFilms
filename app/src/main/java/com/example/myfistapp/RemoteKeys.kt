package com.example.myfistapp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/** Наибольший интервал между нажатиями, при котором они считаются «быстрыми подряд». */
private const val TRIPLE_UP_GAP_MS = 400L

private class TripleUpState {
    var count = 0
    var lastMs = 0L
}

/** Наибольший интервал между двумя нажатиями «вверх», при котором они считаются двойным нажатием. */
private const val DOUBLE_UP_GAP_MS = 400L

/**
 * Двойное короткое нажатие «вверх» на пульте (интервал менее 0,4 с) вызывает [onDouble].
 * Второе нажатие поглощается; любая другая клавиша сбрасывает счёт; удержание (автоповтор) не считается.
 */
fun Modifier.onDoubleUp(onDouble: () -> Unit): Modifier = composed {
    val action by rememberUpdatedState(onDouble)
    val state = remember { TripleUpState() }
    Modifier.onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        if (e.key != Key.DirectionUp) {
            state.count = 0
            return@onPreviewKeyEvent false
        }
        if (e.nativeKeyEvent.repeatCount > 0) return@onPreviewKeyEvent false
        val now = e.nativeKeyEvent.eventTime
        state.count = if (state.count > 0 && now - state.lastMs < DOUBLE_UP_GAP_MS) state.count + 1 else 1
        state.lastMs = now
        if (state.count >= 2) {
            state.count = 0
            action()
            true
        } else false
    }
}

/**
 * Три быстрых нажатия «вверх» на пульте (интервал между соседними менее 0,4 с) вызывают [onTriple] —
 * обычно это переход курсора на самую верхнюю строку меню. Первые два нажатия работают как обычно,
 * третье поглощается. Любая другая клавиша сбрасывает счёт; удержание клавиши (автоповтор) не считается.
 * Работает для любого элемента внутри модифицируемого контейнера: событие приходит сверху вниз до фокуса.
 */
fun Modifier.onTripleUp(onTriple: () -> Unit): Modifier = composed {
    val action by rememberUpdatedState(onTriple)
    val state = remember { TripleUpState() }
    Modifier.onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        if (e.key != Key.DirectionUp) {
            state.count = 0
            return@onPreviewKeyEvent false
        }
        if (e.nativeKeyEvent.repeatCount > 0) return@onPreviewKeyEvent false
        val now = e.nativeKeyEvent.eventTime
        state.count = if (state.count > 0 && now - state.lastMs < TRIPLE_UP_GAP_MS) state.count + 1 else 1
        state.lastMs = now
        if (state.count >= 3) {
            state.count = 0
            action()
            true
        } else false
    }
}
