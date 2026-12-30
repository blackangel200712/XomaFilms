package com.example.myfistapp

import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

data class ProbeResult(
    val needsVlc: Boolean,
    val hasAudio: Boolean,
    val note: String,
    /** Видео тоже декодировать программно (аппаратный декодер этих форматов на устройстве ненадёжен). */
    val softwareVideo: Boolean = false
)

/** Проверка, нужен ли программный аудиодекодер (libVLC). Вызывать не из главного потока. */
object PlaybackProbe {
    // Кодеки, которые Android умеет декодировать сам практически на любом устройстве
    private val FFMPEG_AUDIO = setOf("audio/ac3", "audio/eac3", "audio/vnd.dts", "audio/true-hd")
    private val NATIVE_AUDIO = setOf(
        "audio/mp4a-latm", "audio/mpeg", "audio/opus", "audio/vorbis", "audio/flac", "audio/raw", "audio/alac"
    )
    // AC3/E-AC3: если на устройстве есть аппаратный декодер (например, на телевизоре), играем через него
    private val AC3_MIMES = setOf("audio/ac3", "audio/eac3")

    /**
     * Смотрит аудиодорожки файла и наличие декодеров у устройства.
     * needsVlc = true, если аудио есть, но ни одну дорожку устройство декодировать не умеет
     * (например, AC3 или DTS на телефоне без соответствующего кодека). Тогда ExoPlayer играет без звука.
     */
    fun probe(url: String, settings: ShareSettings): ProbeResult = probeCore(url, settings)

    private fun probeCore(url: String, settings: ShareSettings): ProbeResult {
        val ctx = MovieScanner.credentials(settings)
        try {
            // Форматы, которые ExoPlayer либо не открывает (WMV, FLV, MPEG-PS), либо часто не декодирует
            // аппаратно (AVI с Xvid/DivX): сразу отдаём VLC с программными декодерами.
            val ext = url.substringAfterLast('.', "").lowercase()
            if (ext in setOf("avi", "wmv", "flv", "mpg", "mpeg", "vob")) {
                return ProbeResult(true, true, "формат $ext → VLC (программные декодеры)", softwareVideo = true)
            }
            // MKV: MediaExtractor на Android не показывает AC3/DTS-дорожки (возвращает только видео),
            // поэтому определяем аудиокодеки по CodecID в заголовке файла.
            val mkvMimes = try {
                scanMkvAudioMimes(url, ctx)
            } catch (t: Throwable) {
                Log.e("PlaybackProbe", "mkv scan failed", t)
                emptyList()
            }
            if (mkvMimes.isNotEmpty()) {
                val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                val found = mkvMimes.map { mime ->
                    val status = when {
                        mime in NATIVE_AUDIO -> "декодер есть"
                        mime in AC3_MIMES && hasHardwareDecoder(codecs, mime) -> "аппаратный декодер есть"
                        else -> "декодера нет"
                    }
                    "$mime $status"
                }
                val anySupported = mkvMimes.any { isDecodable(codecs, it) || it in FFMPEG_AUDIO }
                return ProbeResult(
                    needsVlc = !anySupported,
                    hasAudio = true,
                    note = "MKV, аудио: ${found.joinToString("; ")}" +
                        (if (mkvMimes.none { isDecodable(codecs, it) } && mkvMimes.any { it in FFMPEG_AUDIO }) " (FFmpeg-декодер)" else "")
                )
            }
        } finally {
            runCatching { ctx.close() }
        }

        // Остальные контейнеры (MP4, AVI и т.п.) — через MediaExtractor
        val ctx2 = MovieScanner.credentials(settings)
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(MovieScanner.SmbDataSource(SmbFile(url, ctx2)))
            val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val found = ArrayList<String>()
            var audioTracks = 0
            var anySupported = false
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTracks++
                    val supported = isDecodable(codecs, mime)
                    if (supported) anySupported = true
                    found += "$mime ${if (supported) "декодер есть" else "декодера нет"}"
                }
            }
            val note = if (audioTracks == 0) {
                "аудиодорожек нет (всего дорожек: ${extractor.trackCount})"
            } else {
                "аудио: ${found.joinToString("; ")}"
            }
            ProbeResult(audioTracks > 0 && !anySupported, audioTracks > 0, note)
        } catch (t: Throwable) {
            Log.e("PlaybackProbe", "audio probe failed", t)
            ProbeResult(false, false, "проба не удалась: ${describeThrowable(t)}")
        } finally {
            runCatching { extractor.release() }
            runCatching { ctx2.close() }
        }
    }

    // Декодеры AC3/E-AC3/DTS/TrueHD, которые Android «находит» в списке кодеков, на телефонах и ТВ часто
    // не воспроизводят звук (рассчитаны на передачу на ресивер). Доверяем только проверенным кодекам,
    // а для AC3/E-AC3 — ещё и аппаратному декодеру устройства, если он есть (тогда ExoPlayer играет через него).
    private fun isDecodable(codecs: MediaCodecList, mime: String): Boolean =
        mime in NATIVE_AUDIO || (mime in AC3_MIMES && hasHardwareDecoder(codecs, mime))

    private fun hasHardwareDecoder(codecs: MediaCodecList, mime: String): Boolean =
        codecs.codecInfos.any { info ->
            !info.isEncoder && info.isHardwareAccelerated &&
                info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }

    /** Ищет в начале MKV-файла идентификаторы аудиокодеков (A_AC3, A_DTS, A_AAC, ...) и возвращает их MIME. */
    private fun scanMkvAudioMimes(url: String, ctx: jcifs.CIFSContext): List<String> {
        val ids = linkedMapOf(
            "A_AC3" to "audio/ac3",
            "A_EAC3" to "audio/eac3",
            "A_DTS" to "audio/vnd.dts",
            "A_TRUEHD" to "audio/true-hd",
            "A_MLP" to "audio/mlp",
            "A_AAC" to "audio/mp4a-latm",
            "A_MPEG/L3" to "audio/mpeg",
            "A_OPUS" to "audio/opus",
            "A_VORBIS" to "audio/vorbis",
            "A_FLAC" to "audio/flac",
            "A_ALAC" to "audio/alac",
            "A_PCM/INT" to "audio/raw",
            "A_PCM/FLOAT" to "audio/raw"
        )
        val raf = SmbRandomAccessFile(SmbFile(url, ctx), "r")
        try {
            val size = minOf(raf.length(), 512L * 1024).toInt()
            val buf = ByteArray(size)
            var total = 0
            while (total < size) {
                val r = raf.read(buf, total, size - total)
                if (r <= 0) break
                total += r
            }
            val head = String(buf, 0, total, Charsets.ISO_8859_1)
            // Сигнатура EBML (начало MKV): 1A 45 DF A3
            if (!head.startsWith("\u001A\u0045\u00DF\u00A3")) return emptyList()
            return ids.filter { head.contains(it.key) }.values.distinct()
        } finally {
            runCatching { raf.close() }
        }
    }
}

/** Плеер на libVLC: программные аудиокодеки (AC3, E-AC3, DTS и др.), при необходимости — программное видео. */
@Composable
fun VlcPlayerScreen(
    movie: Movie,
    settings: ShareSettings,
    onClose: () -> Unit,
    softwareVideo: Boolean = false,
    probeNote: String = "",
    /** Пропускать неопорные кадры (облегчает программное декодирование на слабом процессоре). */
    skipFrames: Boolean = false,
    /** Программное видео не успевает: VLC теряет кадры. Вызывающий может перезапустить плеер с skipFrames = true. */
    onStruggling: () -> Unit = {},
    /** Вызывается при ошибке VLC: true — удалось переключиться на другой плеер. */
    onFallback: () -> Boolean = { false }
) {
    val context = LocalContext.current
    var status by remember { mutableStateOf(if (softwareVideo) "VLC: подготовка (программное видео)…" else "VLC: подготовка…") }
    var error by remember { mutableStateOf<String?>(null) }
    var position by remember { mutableStateOf(0L) }
    var duration by remember { mutableStateOf(0L) }
    var isPlaying by remember { mutableStateOf(false) }
    var bridgeInfo by remember { mutableStateOf("") }
    var vlcStats by remember { mutableStateOf("") }
    // Общая панель управления (одинаковая у ExoPlayer и VLC) с автоскрытием
    val controls = rememberControlsState(isPlaying)
    // Журнал событий VLC для диагностики: последние 10 событий с временем от начала открытия
    var events by remember { mutableStateOf(listOf<String>()) }
    val openedAt = remember { System.currentTimeMillis() }
    val lastBufferingLog = remember { intArrayOf(-1) }
    fun logEvent(s: String) {
        val t = "%.1fс".format((System.currentTimeMillis() - openedAt) / 1000.0)
        events = (events + "$t $s").takeLast(10)
    }

    val resume = remember { ResumeStore(context) }
    // Фильм доиграл до конца: при закрытии плеера позицию уже не сохраняем, чтобы не стереть отметку «просмотрен»
    var playbackEnded by remember { mutableStateOf(false) }
    val libVlc = remember { LibVLC(context, arrayListOf("--network-caching=2000")) }
    // Локальный HTTP-мост поверх jcifs: VLC открывает обычную ссылку http://127.0.0.1:порт/…
    val bridge = remember(movie.url) {
        val ext = movie.extension.lowercase().ifBlank { "mkv" }
        val mime = when (ext) {
            "mkv" -> "video/x-matroska"
            "mp4", "m4v", "mov" -> "video/mp4"
            "avi" -> "video/x-msvideo"
            "webm" -> "video/webm"
            "ts", "m2ts" -> "video/mp2t"
            else -> "application/octet-stream"
        }
        LocalSmbHttpServer(movie.url, settings, "video.$ext", mime)
    }
    val mediaPlayer = remember {
        MediaPlayer(libVlc).apply {
            val media = Media(libVlc, Uri.parse(bridge.url)).apply {
                if (softwareVideo) {
                    setHWDecoderEnabled(false, false)
                    addOption(":avcodec-hw=none")
                    // Не пропускаем кадры/фильтры при декодировании: пропуск опорных кадров портит картинку.
                    // Если процессор не успевает, пусть лучше притормозит, чем «рассыплется».
                    addOption(":avcodec-skiploopfilter=0")
                    addOption(":avcodec-skip-frame=0")
                    addOption(":avcodec-skip-idct=0")
                    addOption(":avcodec-threads=0")
                    if (skipFrames) {
                        // Включается, только если процессор реально не успевает (см. onStruggling): пропускаем
                        // неопорные кадры — их пропуск не портит картинку, в отличие от случайной потери опорных.
                        addOption(":avcodec-skip-frame=1")
                        addOption(":avcodec-skiploopfilter=1")
                    }
                } else {
                    setHWDecoderEnabled(true, false)
                }
                addOption(":network-caching=3000")
                val startMs = resume.get(movie.url)
                if (startMs > 0) addOption(":start-time=${startMs / 1000}")
            }
            setMedia(media)
            media.release()
            // Выбор субтитров: русские, иначе английские, иначе без субтитров. Дорожки появляются не сразу,
            // поэтому пробуем на каждом событии, пока выбор не сделан.
            var spuChosen = false
            fun chooseSubtitles() {
                if (spuChosen) return
                runCatching {
                    if (!settings.showSubtitles) { spuTrack = -1; spuChosen = true; return }
                    val real = spuTracks?.filter { it.id >= 0 } ?: return
                    if (real.isEmpty()) return
                    fun find(vararg keys: String) = real.firstOrNull { t ->
                        val n = (t.name ?: "").lowercase()
                        keys.any { n.contains(it) }
                    }
                    val pick = find("russian", "русск", "[ru]", "[rus]", "(ru)", " ru") ?: find("english", "англ", "[en]", "[eng]", "(en)", " en")
                    if (pick != null) spuTrack = pick.id
                    spuChosen = true
                }
            }
            setEventListener { event ->
                if (event.type == MediaPlayer.Event.ESAdded || event.type == MediaPlayer.Event.Playing) chooseSubtitles()
                when (event.type) {
                    MediaPlayer.Event.Opening -> { status = "VLC: открытие…"; logEvent("Opening") }
                    MediaPlayer.Event.Playing -> { status = "VLC: воспроизведение"; isPlaying = true; logEvent("Playing") }
                    MediaPlayer.Event.Paused -> { status = "VLC: пауза"; isPlaying = false; logEvent("Paused") }
                    MediaPlayer.Event.Stopped -> logEvent("Stopped")
                    MediaPlayer.Event.Buffering -> {
                        val p = event.buffering.toInt()
                        status = "VLC: буферизация $p%"
                        if (p == 0 || p - lastBufferingLog[0] >= 10) {
                            lastBufferingLog[0] = p
                            logEvent("Buffering $p%")
                        }
                    }
                    MediaPlayer.Event.Vout -> logEvent("Vout ${event.voutCount}")
                    MediaPlayer.Event.ESAdded -> logEvent("ESAdded type=${event.esChangedType} id=${event.esChangedID}")
                    MediaPlayer.Event.ESDeleted -> logEvent("ESDeleted id=${event.esChangedID}")
                    MediaPlayer.Event.ESSelected -> logEvent("ESSelected id=${event.esChangedID}")
                    MediaPlayer.Event.SeekableChanged -> logEvent("Seekable=${event.seekable}")
                    MediaPlayer.Event.PausableChanged -> logEvent("Pausable=${event.pausable}")
                    MediaPlayer.Event.EndReached -> {
                        logEvent("EndReached")
                        playbackEnded = true
                        resume.markWatched(movie.url)
                        onClose()
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        logEvent("EncounteredError")
                        if (!onFallback()) {
                            val details = "мост: запросов ${bridge.requests}, отдано %.1f МБ, статус HTTP ${bridge.lastStatus}".format(bridge.bytesServed / 1048576.0) +
                                (bridge.lastError?.let { "\nSMB: $it" } ?: "")
                            error = "VLC не смог воспроизвести файл ($details)"
                        }
                    }
                }
            }
        }
    }

    DisposableEffect(mediaPlayer) {
        onDispose {
            if (!playbackEnded) runCatching { resume.save(movie.url, mediaPlayer.time, mediaPlayer.length) }
            // Сначала обрываем сокеты моста: VLC, ждущий данные, получит конец потока и не будет висеть.
            runCatching { bridge.abort() }
            // MediaPlayer.stop() синхронный: libvlc ждёт завершения входного потока, а тот может зависнуть
            // (сеть, аудиовыход). На главном потоке это давало ANR («Input dispatching timed out») и вылет
            // после чёрного экрана, поэтому остановка и освобождение идут в отдельном потоке.
            Thread {
                runCatching { mediaPlayer.stop() }
                runCatching { mediaPlayer.detachViews() }
                runCatching { mediaPlayer.release() }
                runCatching { bridge.close() }
                runCatching { libVlc.release() }
            }.apply { name = "vlc-release"; isDaemon = true; start() }
        }
    }

    // Текущая позиция и длительность для полосы перемотки
    LaunchedEffect(mediaPlayer) {
        var lastSave = 0L
        var struggled = false
        while (isActive) {
            if (!controls.dragging) {
                val t = mediaPlayer.time
                if (t >= 0) position = t
                val l = mediaPlayer.length
                if (l > 0) duration = l
            }
            isPlaying = mediaPlayer.isPlaying
            bridgeInfo = "мост: запросов ${bridge.requests}, отдано %.1f МБ".format(bridge.bytesServed / 1048576.0)
            // Статистика VLC: различает нехватку процессора (потеряно кадров) и порчу данных (повреждено пакетов)
            vlcStats = runCatching {
                val st = mediaPlayer.media?.stats
                if (st == null) "" else
                    "статистика VLC: декодировано кадров ${st.decodedVideo}, показано ${st.displayedPictures}, " +
                        "потеряно ${st.lostPictures}, повреждено пакетов ${st.demuxCorrupted}, разрывов потока ${st.demuxDiscontinuity}"
            }.getOrDefault("")
            // Процессор не успевает декодировать (потеряно много кадров) — просим перезапуск с пропуском кадров.
            // Позицию сохраняем заранее, чтобы после перезапуска продолжить с того же места.
            if (softwareVideo && !skipFrames && !struggled) {
                val lost = runCatching { mediaPlayer.media?.stats?.lostPictures ?: 0 }.getOrDefault(0)
                if (lost >= 15) {
                    struggled = true
                    if (!playbackEnded && duration > 0 && position > 0) resume.save(movie.url, position, duration)
                    onStruggling()
                }
            }
            // Раз в 5 секунд запоминаем время, на котором остановились
            if (!playbackEnded && System.currentTimeMillis() - lastSave > 5000 && duration > 0 && position > 0) {
                lastSave = System.currentTimeMillis()
                resume.save(movie.url, position, duration)
            }
            delay(500)
        }
    }

    // Приложение свернули: пауза и отключение картинки (поверхность уничтожается),
    // при возврате картинка подключается заново и воспроизведение продолжается
    var videoLayout by remember { mutableStateOf<VLCVideoLayout?>(null) }
    val lifecycleOwner = LocalContext.current as? androidx.lifecycle.LifecycleOwner
    DisposableEffect(mediaPlayer, lifecycleOwner) {
        var wasPlaying = false
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    if (!playbackEnded) runCatching { resume.save(movie.url, mediaPlayer.time, mediaPlayer.length) }
                    wasPlaying = mediaPlayer.isPlaying
                    runCatching { mediaPlayer.pause() }
                    runCatching { mediaPlayer.detachViews() }
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    videoLayout?.let { runCatching { mediaPlayer.attachViews(it, null, true, false) } }
                    if (wasPlaying) runCatching { mediaPlayer.play() }
                }
                else -> {}
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose { lifecycleOwner?.lifecycle?.removeObserver(observer) }
    }

    // Управление с пульта ТВ: влево/вправо — перемотка на 10 секунд, ОК — пауза/играть
    val focusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    fun seekBy(deltaMs: Long) {
        val dur = mediaPlayer.length
        if (dur > 0) {
            val target = (mediaPlayer.time + deltaMs).coerceIn(0L, dur)
            mediaPlayer.time = target
            position = target
        }
        controls.poke()
    }
    fun seekTo(targetMs: Long) {
        mediaPlayer.time = targetMs
        position = targetMs
        controls.poke()
    }
    fun togglePlay() {
        controls.poke()
        if (mediaPlayer.isPlaying) mediaPlayer.pause() else mediaPlayer.play()
    }

    BackHandler(onBack = onClose)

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
                VLCVideoLayout(ctx).apply {
                    keepScreenOn = true
                    videoLayout = this
                    mediaPlayer.attachViews(this, null, true, false)
                    mediaPlayer.play()
                }
            }
        )
        // Диагностика: показывается постоянно, пока включены надписи поверх видео
        if (overlayVisible) {
            val vt = runCatching { mediaPlayer.videoTracks?.joinToString(", ") { "${it.name ?: it.id}" } ?: "—" }.getOrDefault("—")
            val at = runCatching { mediaPlayer.audioTracks?.joinToString(", ") { "${it.name ?: it.id}" } ?: "—" }.getOrDefault("—")
            val seekable = runCatching { mediaPlayer.isSeekable }.getOrDefault(false)
            val rate = runCatching { mediaPlayer.rate }.getOrDefault(1f)
            val vol = runCatching { mediaPlayer.volume }.getOrDefault(0)
            Text(
                text = buildString {
                    append("$status\n")
                    append("позиция: ${position / 1000}s / ${duration / 1000}s  играет=$isPlaying  seekable=$seekable  rate=$rate  громкость=$vol\n")
                    append("дорожки VLC: видео=$vt; аудио=$at\n")
                    append("$bridgeInfo, статус HTTP ${bridge.lastStatus}, порт ${bridge.port}\n")
                    if (vlcStats.isNotEmpty()) append("$vlcStats\n")
                    append("файл: ${movie.relativePath} (${movie.extension}, ${android.text.format.Formatter.formatShortFileSize(context, movie.sizeBytes)})\n")
                    append("проба: $probeNote\n")
                    append("VLC ${LibVLC.version()}, ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})\n")
                    bridge.lastError?.let { append("мост ошибка: $it\n") }
                    if (events.isNotEmpty()) append("события:\n" + events.joinToString("\n"))
                },
                color = Color(0xFF9FFF9F),
                fontSize = 11.sp,
                lineHeight = 14.sp,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 48.dp, start = 12.dp, end = 12.dp)
                    .background(Color(0x99000000))
                    .padding(8.dp)
            )
        }
        if (overlayVisible) error?.let { msg ->
            Text(
                text = "$msg\nНажмите «Назад», чтобы вернуться к списку.",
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
            isPlaying = isPlaying,
            positionMs = position,
            durationMs = duration,
            onTogglePlay = ::togglePlay,
            onSeekTo = ::seekTo,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}
