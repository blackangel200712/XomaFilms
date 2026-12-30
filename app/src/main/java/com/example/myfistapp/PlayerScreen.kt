package com.example.myfistapp

import android.net.Uri
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import jcifs.CIFSContext
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile

/**
 * Встроенный видеоплеер. По умолчанию ExoPlayer; если устройство не умеет декодировать звук файла
 * (AC3, E-AC3, DTS и т.п. в MKV), включается libVLC с программными аудиодекодерами.
 */
/** Диагностика: какие H.264-декодеры есть у устройства и поддерживают ли они профиль High 10. */
private fun h264DecodersInfo(): String = runCatching {
    android.media.MediaCodecList(android.media.MediaCodecList.ALL_CODECS).codecInfos
        .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals("video/avc", true) } }
        .joinToString("\n") { info ->
            val caps = info.getCapabilitiesForType("video/avc")
            val profiles = caps.profileLevels.map { it.profile }.distinct().sorted().joinToString(",") {
                when (it) {
                    1 -> "Base"; 2 -> "Main"; 8 -> "High"; 16 -> "High10"; 32 -> "High422"; 64 -> "High444"
                    else -> it.toString()
                }
            }
            val kind = if (info.isHardwareAccelerated) "HW" else if (info.isSoftwareOnly) "SW" else "?"
            "  ${info.name} [$kind]: $profiles"
        }.ifEmpty { "  нет" }
}.getOrElse { "  ошибка: ${it.message}" }

@Composable
fun PlayerScreen(movie: Movie, settings: ShareSettings, posterUrl: String? = null, onClose: () -> Unit) {
    val decodersInfo = remember { "H.264-декодеры:\n" + h264DecodersInfo() }
    // Полноэкранный режим на время просмотра: скрываем строку состояния и панель навигации
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(Unit) {
        val window = (view.context as? android.app.Activity)?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    var probe by remember(movie.url) { mutableStateOf<ProbeResult?>(null) }
    // Текущий плеер: null — ещё выбираем; иначе ExoPlayer или VLC. Каждый пробуется не больше одного раза,
    // чтобы при ошибке одного переключиться на другой, но не зациклиться.
    var useVlc by remember(movie.url) { mutableStateOf<Boolean?>(null) }
    var softwareVideo by remember(movie.url) { mutableStateOf(false) }
    var exoTried by remember(movie.url) { mutableStateOf(false) }
    var vlcTried by remember(movie.url) { mutableStateOf(false) }
    LaunchedEffect(movie.url) {
        val r = withContext(Dispatchers.IO) { PlaybackProbe.probe(movie.url, settings) }
        probe = r
        if (r.needsVlc) {
            useVlc = true
            vlcTried = true
            softwareVideo = r.softwareVideo
        } else {
            useVlc = false
            exoTried = true
        }
    }
    var exoFailReason by remember(movie.url) { mutableStateOf<String?>(null) }
    val result = probe
    // Предупреждение показываем только если VLC реально не успевает декодировать (теряет кадры):
    // на мощном телефоне тот же файл играет без проблем, и предупреждения там быть не должно.
    var heavyVideo by remember(movie.url) { mutableStateOf(false) }
    val warningText: String? = if (!heavyVideo) null else when {
        exoFailReason?.contains("avc1.6E") == true ->
            "Видео может воспроизводиться с задержками: в устройстве нет аппаратного декодера H.264 High 10."
        else ->
            "Видео может воспроизводиться с задержками: в устройстве нет аппаратного декодера для этого формата видео."
    }
    var warningVisible by remember(movie.url) { mutableStateOf(true) }
    LaunchedEffect(warningText != null) {
        if (warningText != null) {
            kotlinx.coroutines.delay(10_000)
            warningVisible = false
        }
    }
    // Постер держим на экране минимум секунду, даже если файл открылся быстрее
    var posterMinElapsed by remember(movie.url) { mutableStateOf(false) }
    LaunchedEffect(movie.url) {
        delay(1000)
        posterMinElapsed = true
    }
    Box(modifier = Modifier.fillMaxSize()) {
    when {
        result == null || useVlc == null || !posterMinElapsed -> Box(
            modifier = Modifier.fillMaxSize().background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            // Пока файл открывается — постер фильма на весь экран (или хомяк, если постера нет)
            val context = LocalContext.current
            val hamster = androidx.compose.ui.res.painterResource(R.drawable.hamster_placeholder)
            if (posterUrl != null) {
                coil3.compose.AsyncImage(
                    model = posterUrl,
                    imageLoader = remember { PosterImageLoader.get(context) },
                    contentDescription = movie.title,
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    placeholder = hamster,
                    error = hamster,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                androidx.compose.foundation.Image(
                    painter = hamster,
                    contentDescription = movie.title,
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        // key(heavyVideo): при включении пропуска кадров VLC пересоздаётся и продолжает с сохранённой позиции
        useVlc == true -> key(heavyVideo) {
            VlcPlayerScreen(
                movie = movie,
                settings = settings,
                onClose = onClose,
                softwareVideo = softwareVideo || result.softwareVideo,
                probeNote = result.note + (exoFailReason?.let { "\nExoPlayer → VLC, причина: $it" } ?: "") + "\n" + decodersInfo,
                skipFrames = heavyVideo,
                onStruggling = { heavyVideo = true },
                onFallback = {
                    if (!exoTried) {
                        exoTried = true
                        useVlc = false
                        true
                    } else false
                }
            )
        }
        else -> ExoPlayerScreen(
            movie = movie,
            settings = settings,
            onClose = onClose,
            probeNote = result.note + "\n" + decodersInfo,
            onSwitchToVlc = { sw, reason ->
                if (!vlcTried) {
                    vlcTried = true
                    softwareVideo = sw
                    exoFailReason = reason
                    useVlc = true
                    true
                } else false
            }
        )
    }
    if (warningVisible && warningText != null) {
        Text(
            text = "⚠ $warningText",
            color = Color.White,
            fontSize = 18.sp,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(32.dp)
                .background(Color(0xDD000000), androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                .padding(20.dp)
        )
    }
    }
}

@Composable
private fun ExoPlayerScreen(
    movie: Movie,
    settings: ShareSettings,
    onClose: () -> Unit,
    probeNote: String,
    /** Возвращает true, если удалось переключиться на VLC. */
    onSwitchToVlc: (softwareVideo: Boolean, reason: String) -> Boolean
) {
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }
    // Диагностика для оверлея
    var videoDecoder by remember { mutableStateOf("—") }
    var audioDecoder by remember { mutableStateOf("—") }
    var frameSize by remember { mutableStateOf("") }
    var droppedTotal by remember { mutableStateOf(0) }
    var underrunsTotal by remember { mutableStateOf(0) }
    var codecErrList by remember { mutableStateOf(listOf<String>()) }
    var loadErr by remember { mutableStateOf<String?>(null) }

    // Кнопка «Назад» закрывает плеер и возвращает к списку, а не закрывает приложение
    BackHandler(onBack = onClose)

    val resume = remember { ResumeStore(context) }
    // Фильм доиграл до конца: при закрытии плеера позицию уже не сохраняем, чтобы не стереть отметку «просмотрен»
    var playbackEnded by remember { mutableStateOf(false) }
    val player = remember {
        val factory = DefaultMediaSourceFactory(SmbDataSourceFactory(settings))
        // Большой буфер: по SMB данные приходят неровно, а битрейт mkv бывает высоким.
        // Начинаем играть, накопив 5 с, и держим запас до 60 с (но не больше ~100 МБ в памяти).
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(30_000, 60_000, 5_000, 10_000)
            .setTargetBufferBytes(100 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        // Если основной декодер не запускается, пробуем другой (в т.ч. программный)
        val renderers = androidx.media3.exoplayer.DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            // FFmpeg-декодер аудио (AC3, E-AC3, DTS, TrueHD): подключается, если у устройства своего декодера нет
            .setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(factory)
            .setLoadControl(loadControl)
            .build()
            .apply {
                // Субтитры: русские, если их нет — английские; без настройки текстовые дорожки выключены
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setPreferredTextLanguages("ru", "en")
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, !settings.showSubtitles)
                    .build()
                setMediaItem(MediaItem.fromUri(movie.url), resume.get(movie.url))
                prepare()
                playWhenReady = true
            }
    }

    // Предварительная проверка: читаем первые байты файла по SMB, чтобы показать точную причину сбоя
    LaunchedEffect(movie.url) {
        val problem = withContext(Dispatchers.IO) {
            try {
                val ctx = MovieScanner.credentials(settings)
                try {
                    val f = SmbFile(movie.url, ctx)
                    val r = SmbRandomAccessFile(f, "r")
                    try {
                        val n = r.read(ByteArray(32))
                        if (n <= 0) "файл пуст или не читается" else null
                    } finally {
                        r.close()
                    }
                } finally {
                    ctx.close()
                }
            } catch (t: Throwable) {
                Log.e("PlayerScreen", "SMB precheck failed", t)
                describeThrowable(t)
            }
        }
        if (problem != null) error = "Файл не читается: $problem"
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            private var ended = false
            override fun onPlaybackStateChanged(playbackState: Int) {
                // Фильм доиграл до конца — отмечаем как просмотренный, закрываем плеер и возвращаемся в меню
                if (playbackState == Player.STATE_ENDED && !ended) {
                    ended = true
                    playbackEnded = true
                    resume.markWatched(movie.url)
                    onClose()
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                // ExoPlayer не смог (контейнер, видеокодек, звук) — пробуем VLC с программными декодерами
                Log.e("PlayerScreen", "Playback error, switching to VLC", e)
                // Программное видео в VLC включаем только если сбой именно в видеодекодере; при других ошибках
                // (например, звук) VLC играет с аппаратным видео, как раньше
                val details = describeThrowable(e)
                val videoFail = details.contains("MediaCodecVideoRenderer")
                if (!onSwitchToVlc(videoFail, "ошибка ${e.errorCodeName}: $details")) error = details
            }
        }
        // Слушатель аналитики: имена декодеров, размер кадра, сброшенные кадры, ошибки кодеков и загрузки
        val analytics = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) { videoDecoder = decoderName }

            override fun onAudioDecoderInitialized(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) { audioDecoder = decoderName }

            override fun onVideoSizeChanged(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                videoSize: androidx.media3.common.VideoSize
            ) { frameSize = "${videoSize.width}x${videoSize.height}" }

            override fun onDroppedVideoFrames(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long
            ) { droppedTotal += droppedFrames }

            override fun onAudioUnderrun(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long
            ) { underrunsTotal++ }

            override fun onVideoCodecError(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                videoCodecError: Exception
            ) { codecErrList = (codecErrList + "видео: " + describeThrowable(videoCodecError)).takeLast(3) }

            override fun onAudioCodecError(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                audioCodecError: Exception
            ) { codecErrList = (codecErrList + "аудио: " + describeThrowable(audioCodecError)).takeLast(3) }

            override fun onLoadError(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                error: java.io.IOException,
                wasCanceled: Boolean
            ) { if (!wasCanceled) loadErr = describeThrowable(error) }
        }
        player.addListener(listener)
        player.addAnalyticsListener(analytics)
        onDispose {
            if (!playbackEnded && player.duration > 0) resume.save(movie.url, player.currentPosition, player.duration)
            player.removeAnalyticsListener(analytics)
            player.removeListener(listener)
            player.release()
        }
    }

    // Если ExoPlayer дошёл до READY, но звуковой дорожки так и не выбрал, а в файле аудио есть —
    // значит устройство не смогло его декодировать: переключаемся на VLC (программные кодеки).
    var noAudioSince = 0L
    var lastSave = 0L
    var droppedSwitched = false
    LaunchedEffect(player) {
        while (isActive) {
            if (player.playbackState == Player.STATE_READY && player.audioFormat == null && probeNote.contains("аудио")) {
                if (noAudioSince == 0L) noAudioSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - noAudioSince > 3000) {
                    onSwitchToVlc(false, "нет звуковой дорожки 3 с после старта (аудиодекодер: $audioDecoder)") // видео ExoPlayer декодирует нормально — аппаратное оставляем
                    break
                }
            } else {
                noAudioSince = 0L
            }
            val state = when (player.playbackState) {
                Player.STATE_IDLE -> "IDLE"
                Player.STATE_BUFFERING -> "BUFFERING"
                Player.STATE_READY -> "READY"
                Player.STATE_ENDED -> "ENDED"
                else -> "?"
            }
            val v = player.videoFormat?.let { "${it.sampleMimeType ?: it.codecs} ${it.width}x${it.height}" } ?: "видео: —"
            val a = player.audioFormat?.let { "${it.sampleMimeType ?: it.codecs}" } ?: "аудио: —"
            val tracks = buildTracks(player)
            val mb = SmbStats.bytes / 1048576.0
            val sec = ((System.currentTimeMillis() - SmbStats.openedAt).coerceAtLeast(1)) / 1000.0
            status = buildString {
                append("состояние: $state  play=${player.playWhenReady}  pos=${player.currentPosition / 1000}s/${player.duration / 1000}s  буфер=${player.bufferedPosition / 1000}s\n")
                append("$v  |  $a\n")
                if (tracks.isNotEmpty()) append("дорожки: $tracks\n")
                append("декодеры: видео=$videoDecoder, аудио=$audioDecoder" + (if (frameSize.isNotEmpty()) "  кадр=$frameSize" else "") + "\n")
                append("сброшено кадров: $droppedTotal, недобор аудио: $underrunsTotal\n")
                append("SMB: прочитано %.1f МБ за %.1f с (%.1f МБ/с), чтений: %d (SMB-запросов: %d)\n".format(mb, sec, mb / sec, SmbStats.reads, SmbStats.smbCalls))
                append("проба: $probeNote\n")
                append("файл: ${movie.relativePath} (${movie.extension}, ${android.text.format.Formatter.formatShortFileSize(context, movie.sizeBytes)})\n")
                append("устройство: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.SUPPORTED_ABIS.joinToString("/")}")
                codecErrList.forEach { append("\nошибка кодека: $it") }
                loadErr?.let { append("\nошибка загрузки: $it") }
                error?.let { append("\nошибка: $it") }
                SmbStats.lastError?.let { append("\nSMB ошибка: $it") }
            }
            // Раз в 5 секунд запоминаем время, на котором остановились
            if (!playbackEnded && System.currentTimeMillis() - lastSave > 5000 && player.duration > 0) {
                lastSave = System.currentTimeMillis()
                resume.save(movie.url, player.currentPosition, player.duration)
            }
            delay(500)
        }
    }

    // Приложение свернули — ставим на паузу, при возврате продолжаем, если играло
    val lifecycleOwner = LocalContext.current as? androidx.lifecycle.LifecycleOwner
    DisposableEffect(player, lifecycleOwner) {
        var wasPlaying = false
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    if (!playbackEnded && player.duration > 0) resume.save(movie.url, player.currentPosition, player.duration)
                    wasPlaying = player.playWhenReady
                    player.pause()
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> if (wasPlaying) player.play()
                else -> {}
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose { lifecycleOwner?.lifecycle?.removeObserver(observer) }
    }

    // Общая панель управления (та же, что у VLC): состояние читаем из плеера дважды в секунду
    var uiPosition by remember { mutableStateOf(0L) }
    var uiDuration by remember { mutableStateOf(0L) }
    var uiPlaying by remember { mutableStateOf(false) }
    val controls = rememberControlsState(uiPlaying)
    LaunchedEffect(player) {
        while (isActive) {
            if (!controls.dragging) uiPosition = player.currentPosition.coerceAtLeast(0L)
            val d = player.duration
            if (d > 0) uiDuration = d
            uiPlaying = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            delay(500)
        }
    }
    fun seekBy(deltaMs: Long) {
        val dur = player.duration
        val target = (player.currentPosition + deltaMs).coerceAtLeast(0L)
        val clamped = if (dur > 0) target.coerceAtMost(dur) else target
        player.seekTo(clamped)
        uiPosition = clamped
        controls.poke()
    }
    fun seekTo(targetMs: Long) {
        player.seekTo(targetMs)
        uiPosition = targetMs
        controls.poke()
    }
    fun togglePlay() {
        controls.poke()
        if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) player.pause() else player.play()
    }

    // Управление с пульта ТВ (общее для обоих плееров): влево/вправо — перемотка на 10 секунд, ОК — пауза/играть
    val focusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    // Оверлей с информацией: начальное состояние из настроек, двойное нажатие «вверх» переключает
    var overlayVisible by remember { mutableStateOf(settings.showOverlay) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onDoubleUp { overlayVisible = !overlayVisible }
            .focusRequester(focusRequester)
            .focusable()
            .playerRemoteKeys(onSeekBy = ::seekBy, onTogglePlay = ::togglePlay)
            .clickable(
                indication = null,
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            ) { controls.toggle() }
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    keepScreenOn = true
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    // Встроенную панель Media3 не используем: вместо неё общая PlayerControls
                    useController = false
                }
            },
            update = { view -> view.player = player }
        )
        if (overlayVisible) Text(
            text = status,
            color = Color(0xFF9FFF9F),
            fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp),
            lineHeight = androidx.compose.ui.unit.TextUnit(14f, androidx.compose.ui.unit.TextUnitType.Sp),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = 48.dp, start = 12.dp, end = 12.dp)
                .background(Color(0x99000000))
                .padding(8.dp)
        )
        if (overlayVisible) error?.let { msg ->
            Text(
                text = "Ошибка воспроизведения: $msg\nНажмите «Назад», чтобы вернуться к списку.",
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(16.dp)
                    .background(Color(0xCC000000))
                    .padding(12.dp)
            )
        }
        // Нижняя панель управления: общая для обоих плееров
        PlayerControls(
            state = controls,
            isPlaying = uiPlaying,
            positionMs = uiPosition,
            durationMs = uiDuration,
            onTogglePlay = ::togglePlay,
            onSeekTo = ::seekTo,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

/** Список дорожек файла с пометками: поддержана ли устройством и выбрана ли плеером. */
private fun buildTracks(player: Player): String {
    val parts = ArrayList<String>()
    for (g in player.currentTracks.groups) {
        val kind = when (g.type) {
            C.TRACK_TYPE_VIDEO -> "видео"
            C.TRACK_TYPE_AUDIO -> "аудио"
            C.TRACK_TYPE_TEXT -> "текст"
            else -> "др."
        }
        for (i in 0 until g.length) {
            val f = g.getTrackFormat(i)
            val flags = buildList {
                add(if (g.isTrackSupported(i)) "поддерж." else "НЕ поддерж.")
                if (g.isTrackSelected(i)) add("выбрана")
            }.joinToString(", ")
            parts += "$kind ${f.sampleMimeType ?: "?"}${f.codecs?.let { " ($it)" } ?: ""}${f.language?.let { " [$it]" } ?: ""} — $flags"
        }
    }
    return parts.joinToString("; ")
}

/** Счётчики чтения по SMB для диагностической строки. */
private object SmbStats {
    @Volatile var bytes = 0L
    @Volatile var reads = 0
    @Volatile var smbCalls = 0
    @Volatile var openedAt = 0L
    @Volatile var lastError: String? = null
}

/** Вся цепочка причин исключения: «PlaybackException: Source error ← SmbException: ...» */
internal fun describeThrowable(e: Throwable): String {
    val parts = ArrayList<String>()
    var t: Throwable? = e
    var depth = 0
    while (t != null && depth < 6) {
        val msg = t.message?.takeIf { it.isNotBlank() }
        val s = if (msg != null) "${t.javaClass.simpleName}: $msg" else t.javaClass.simpleName
        if (parts.lastOrNull() != s) parts += s
        t = t.cause
        depth++
    }
    return parts.joinToString(" ← ")
}

/**
 * Источник данных для Media3, читающий SMB-файл через jcifs.
 * ExoPlayer при разборе заголовка часто запрашивает данные мелкими порциями (вплоть до 1 байта),
 * а каждый запрос к SMB — это сетевой round-trip (~10–15 мс). Поэтому чтение буферизовано:
 * с SMB берётся кусок BUF_SIZE, а мелкие запросы обслуживаются из памяти.
 */
private class SmbDataSource(private val settings: ShareSettings) : BaseDataSource(/* isNetwork = */ true) {
    private var raf: SmbRandomAccessFile? = null
    private var ctx: CIFSContext? = null
    private var uri: Uri? = null
    private var bytesRemaining = 0L
    private var opened = false

    private val buf = ByteArray(BUF_SIZE)
    private var bufStart = 0L   // смещение в файле, с которого начинается buf[0]
    private var bufLen = 0      // сколько байт валидно в buf
    private var pos = 0L        // текущая позиция чтения в файле

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        if (SmbStats.openedAt == 0L) {
            SmbStats.openedAt = System.currentTimeMillis()
            SmbStats.bytes = 0
            SmbStats.reads = 0
            SmbStats.smbCalls = 0
        }
        uri = dataSpec.uri
        val c = MovieScanner.credentials(settings)
        ctx = c
        val file = SmbFile(dataSpec.uri.toString(), c)
        val total = file.length()
        val r = SmbRandomAccessFile(file, "r")
        raf = r
        val position = dataSpec.position
        var length = total - position
        if (length < 0) length = 0
        if (dataSpec.length != C.LENGTH_UNSET.toLong()) length = minOf(length, dataSpec.length)
        r.seek(position)
        pos = position
        bufStart = 0
        bufLen = 0
        bytesRemaining = length
        opened = true
        transferStarted(dataSpec)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val r = raf ?: return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), bytesRemaining).toInt()
        try {
            val n: Int
            if (want >= BUF_SIZE / 2) {
                // Крупный запрос — читаем напрямую из файла
                r.seek(pos)
                n = r.read(buffer, offset, want)
                SmbStats.smbCalls++
            } else {
                // Мелкий запрос — из буфера; при промахе подгружаем кусок
                if (pos < bufStart || pos >= bufStart + bufLen) {
                    r.seek(pos)
                    val toFill = minOf(BUF_SIZE.toLong(), bytesRemaining).toInt()
                    val filled = r.read(buf, 0, toFill)
                    SmbStats.smbCalls++
                    if (filled <= 0) return C.RESULT_END_OF_INPUT
                    bufStart = pos
                    bufLen = filled
                }
                val avail = (bufStart + bufLen - pos).toInt()
                n = minOf(want, avail)
                System.arraycopy(buf, (pos - bufStart).toInt(), buffer, offset, n)
            }
            if (n <= 0) return C.RESULT_END_OF_INPUT
            pos += n
            bytesRemaining -= n
            SmbStats.bytes += n
            SmbStats.reads++
            bytesTransferred(n)
            return n
        } catch (e: Exception) {
            SmbStats.lastError = "${e.javaClass.simpleName}: ${e.message}"
            throw e
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        try {
            raf?.close()
        } catch (_: Exception) {
        } finally {
            raf = null
            try {
                ctx?.close()
            } catch (_: Exception) {
            }
            ctx = null
            uri = null
            bufLen = 0
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    private companion object {
        const val BUF_SIZE = 256 * 1024
    }
}

private class SmbDataSourceFactory(private val settings: ShareSettings) : DataSource.Factory {
    override fun createDataSource(): DataSource = SmbDataSource(settings)
}
