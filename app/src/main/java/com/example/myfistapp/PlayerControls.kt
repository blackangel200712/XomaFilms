package com.example.myfistapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/*
 * Общее управление воспроизведением для обоих плееров (ExoPlayer и VLC): одна панель, одно автоскрытие
 * и один набор клавиш пульта. Плееры только передают сюда своё состояние и действия.
 */

/** Шаг перемотки по клавишам ←/→ и перемотки/ускорения на пульте. */
const val SEEK_STEP_MS = 10_000L

/** Через сколько миллисекунд без действий панель прячется (пока видео играет). */
private const val AUTO_HIDE_MS = 4000L

/** Состояние панели: видима ли, тянет ли пользователь ползунок, когда было последнее действие. */
@Stable
class ControlsState {
    var visible by mutableStateOf(true)
    var dragging by mutableStateOf(false)
    var lastInteraction by mutableLongStateOf(System.currentTimeMillis())

    /** Любое действие пользователя: показать панель и перезапустить таймер автоскрытия. */
    fun poke() {
        visible = true
        lastInteraction = System.currentTimeMillis()
    }

    /** Касание экрана: показать или спрятать панель. */
    fun toggle() {
        visible = !visible
        lastInteraction = System.currentTimeMillis()
    }
}

/** Состояние панели с автоскрытием: через [AUTO_HIDE_MS] без действий панель прячется, пока идёт воспроизведение. */
@Composable
fun rememberControlsState(isPlaying: Boolean): ControlsState {
    val state = remember { ControlsState() }
    val playing by rememberUpdatedState(isPlaying)
    LaunchedEffect(state) {
        while (isActive) {
            if (state.visible && !state.dragging && playing &&
                System.currentTimeMillis() - state.lastInteraction > AUTO_HIDE_MS
            ) {
                state.visible = false
            }
            delay(300)
        }
    }
    return state
}

/**
 * Клавиши пульта, одинаковые для всех плееров: ←/«перемотка назад» — минус 10 с, →/«вперёд» — плюс 10 с,
 * ОК/Enter/Play-Pause — пауза или продолжение. Остальные клавиши не перехватываются.
 */
fun Modifier.playerRemoteKeys(onSeekBy: (Long) -> Unit, onTogglePlay: () -> Unit): Modifier =
    onPreviewKeyEvent { ev ->
        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (ev.nativeKeyEvent.keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> {
                onSeekBy(-SEEK_STEP_MS); true
            }
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT, android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                onSeekBy(SEEK_STEP_MS); true
            }
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER,
            android.view.KeyEvent.KEYCODE_NUMPAD_ENTER, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                onTogglePlay(); true
            }
            else -> false
        }
    }

/**
 * Нижняя панель: пауза/играть, текущее время, полоса перемотки, длительность.
 * Размещается внизу экрана (например, `Modifier.align(Alignment.BottomCenter)` внутри Box).
 */
@Composable
fun PlayerControls(
    state: ControlsState,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onTogglePlay: () -> Unit,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    if (!state.visible) return
    var dragValue by remember { mutableStateOf(0f) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0x99000000))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = if (isPlaying) "⏸" else "▶",
            color = Color.White,
            fontSize = 22.sp,
            modifier = Modifier
                .clickable { onTogglePlay() }
                .padding(8.dp)
        )
        Text(
            text = formatTime(if (state.dragging) dragValue.toLong() else positionMs),
            color = Color.White,
            fontSize = 12.sp
        )
        Slider(
            value = if (state.dragging) dragValue else positionMs.toFloat().coerceAtMost(durationMs.coerceAtLeast(1).toFloat()),
            onValueChange = {
                state.dragging = true
                dragValue = it
                state.lastInteraction = System.currentTimeMillis()
            },
            onValueChangeFinished = {
                onSeekTo(dragValue.toLong())
                state.dragging = false
                state.lastInteraction = System.currentTimeMillis()
            },
            valueRange = 0f..(if (durationMs > 0) durationMs.toFloat() else 1f),
            enabled = durationMs > 0,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
        )
        Text(text = formatTime(durationMs), color = Color.White, fontSize = 12.sp)
    }
}

internal fun formatTime(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
