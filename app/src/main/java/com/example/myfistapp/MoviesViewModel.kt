package com.example.myfistapp

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

sealed interface ScanState {
    data object Idle : ScanState
    data class Loading(val message: String = "Подключение…") : ScanState
    /** scanning = true — список уже показывается, а проверка папок ещё идёт и обновляет его. */
    data class Done(
        val movies: List<Movie>,
        val skippedFolders: Int = 0,
        val scanning: Boolean = false,
        /** Структура папок (относительные пути с «/» на конце) — появляется раньше списка фильмов. */
        val folders: List<String> = emptyList(),
        /** Сетевая папка недоступна: показан сохранённый список, фильмы могут не открыться. */
        val unavailable: Boolean = false
    ) : ScanState
    data class Error(val message: String) : ScanState
}

class MoviesViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    private val posterRepo = PosterRepository(app)
    /** Кэш сканирования выбранного ресурса; до выбора — кэш по умолчанию (нужен только для общих характеристик видео). */
    private var cacheStore = ScanCacheStore(app)
    private var job: Job? = null
    private var metaSaveJob: Job? = null

    /** Результат прошлого сканирования с диска/из памяти: по нему показываем список сразу и проверяем только изменения. */
    @Volatile
    private var cache: ScanCacheData? = null

    /** Номер текущего сканирования: результаты фоновых задач от прошлых запусков игнорируются. */
    var scanGeneration by mutableStateOf(0)
        private set
    private val posterSemaphore = Semaphore(4)
    private val metaSemaphore = Semaphore(4)
    private val posterRequested = mutableSetOf<String>()
    private val metaRequested = mutableSetOf<String>()

    /** Все сетевые ресурсы, из которых выбирают в начале сеанса. */
    var profiles by mutableStateOf(store.loadProfiles())
        private set

    /** Ресурс, с которым работаем в этом сеансе; null — ещё не выбран (показывается экран выбора). */
    var activeProfileId by mutableStateOf<String?>(null)
        private set

    val activeProfile: ShareProfile?
        get() = profiles.firstOrNull { it.id == activeProfileId }

    var settings by mutableStateOf(store.loadSettings(null))
        private set

    var scanState by mutableStateOf<ScanState>(ScanState.Idle)
        private set

    /** Папка и строка списка, на которых остановились: восстанавливаются после перезапуска и возврата из плеера. */
    var lastDir: String = ""
        private set
    var lastKey: String? = null
        private set
    var lastOffset: Int = 0
        private set

    /** Позиция прокрутки каждой открытой папки: ключ первой видимой строки и смещение внутри неё. */
    private val positions = HashMap<String, Pair<String?, Int>>()

    fun positionFor(dir: String): Pair<String?, Int>? = positions[dir]

    fun savePosition(dir: String, key: String?, offset: Int) {
        val profileId = activeProfileId ?: return
        positions[dir] = key to offset
        if (dir == lastDir && key == lastKey && offset == lastOffset) return
        lastDir = dir
        lastKey = key
        lastOffset = offset
        store.savePosition(profileId, dir, key, offset)
    }

    /** Постеры: ключ — url фильма, значение — url картинки. Отсутствие ключа = ещё ищем или не нашли. */
    val posters = mutableStateMapOf<String, String>()

    /** Рейтинг TMDB (0..10): ключ — url фильма. Нет ключа = рейтинга нет. */
    val ratings = mutableStateMapOf<String, Double>()

    /** Итог поиска постера для отладки: ключ — url фильма. */
    val posterNotes = mutableStateMapOf<String, String>()

    /** Разрешение и длительность из заголовка видео: ключ — url фильма. Сохраняются на диск. */
    val videoMeta = mutableStateMapOf<String, VideoMeta>()

    /** Текущий этап сканирования: показывается в шапке списка, даже когда список уже показан из кэша. */
    var scanProgress by mutableStateOf("")
        private set

    /** Загрузка кэша выбранного ресурса идёт в фоне: главный поток не блокируется, сканирование ждёт её. */
    private var cacheLoadJob: Job = Job().apply { complete() }

    /** Номер выбора ресурса: результат загрузки кэша для ранее выбранного ресурса игнорируется. */
    private var selectionToken = 0

    /** Пользователь сбросил кэш: результат ещё идущей начальной загрузки больше не применяем. */
    private var cacheReset = false

    init {
        // Общие характеристики видео не привязаны к ресурсу: грузим их сразу
        viewModelScope.launch {
            val meta = withContext(Dispatchers.IO) { cacheStore.loadMeta() }
            videoMeta.putAll(meta)
        }
        // Единственный ресурс выбирать не из чего — открываем сразу
        if (profiles.size == 1) selectProfile(profiles[0].id)
    }

    private fun currentKey() = MovieScanner.normalizeUrl(settings.path) + "|" + settings.username.trim()

    /** Выбор ресурса для этого сеанса: загружает его кэш и позицию в списке и запускает сканирование. */
    fun selectProfile(id: String) {
        val profile = profiles.firstOrNull { it.id == id } ?: return
        resetSession()
        activeProfileId = id
        settings = store.loadSettings(profile)
        cacheStore = ScanCacheStore(getApplication(), id)
        val pos = store.loadPosition(id)
        lastDir = pos.first
        lastKey = pos.second
        lastOffset = pos.third
        scanState = ScanState.Loading("Загрузка списка…")
        val token = selectionToken
        val scanStore = cacheStore
        val key = currentKey()
        cacheLoadJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { scanStore.load() }
            if (cacheReset || token != selectionToken) return@launch
            if (loaded != null && loaded.key == key) {
                cache = loaded
                // Пока сканирование ещё не началось, показываем список из кэша без обращения к сети
                if (scanState is ScanState.Loading) {
                    scanState = ScanState.Done(loaded.movies, folders = loaded.folders)
                }
            }
        }
        scan()
    }

    /** Возврат к экрану выбора ресурса: сканирование останавливается, состояние сеанса сбрасывается. */
    fun closeProfile() {
        resetSession()
        activeProfileId = null
        settings = store.loadSettings(null)
        scanState = ScanState.Idle
    }

    /** Общая часть смены ресурса: остановить работу с прежним и забыть всё, что относилось к нему. */
    private fun resetSession() {
        job?.cancel()
        ++scanGeneration
        ++selectionToken
        cacheReset = false
        scanPausedForPlayback = false
        cache = null
        positions.clear()
        viewedDir = ""
        lastDir = ""
        lastKey = null
        lastOffset = 0
        scanProgress = ""
        MovieScanner.clearPriority()
        MovieScanner.resetGuestChoice()
    }

    /** Добавляет новый ресурс или обновляет существующий. Первый добавленный ресурс открывается сразу. */
    fun saveProfile(profile: ShareProfile) {
        val existed = profiles.any { it.id == profile.id }
        profiles = if (existed) profiles.map { if (it.id == profile.id) profile else it } else profiles + profile
        store.saveProfiles(profiles)
        when {
            profile.id == activeProfileId -> {
                // Изменили данные ресурса, с которым работаем: подключаемся заново
                settings = store.loadSettings(profile)
                if (cache?.key != currentKey()) cache = null // другая папка или пользователь — кэш не подходит
                MovieScanner.resetGuestChoice()
                scan()
            }
            !existed && activeProfileId == null && profiles.size == 1 -> selectProfile(profile.id)
        }
    }

    fun deleteProfile(id: String) {
        if (id == activeProfileId) closeProfile()
        profiles = profiles.filter { it.id != id }
        store.saveProfiles(profiles)
        store.deletePosition(id)
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) { ScanCacheStore(app, id).clear() }
    }

    /** Общие параметры (ключ TMDB, субтитры, надписи); данные ресурса меняются через [saveProfile]. */
    fun saveSettings(new: ShareSettings) {
        store.saveGlobal(new)
        settings = new
        scan()
    }

    /** Переключатель «Надписи поверх видео» применяется сразу, без кнопки «Сохранить» и без пересканирования. */
    fun setShowOverlay(value: Boolean) {
        val updated = settings.copy(showOverlay = value)
        store.saveGlobal(updated)
        settings = updated
    }

    /** Пользователь открыл папку: если сканирование идёт, эта папка читается в первую очередь. */
    private var viewedDir = ""

    /** Момент открытия папки (elapsedRealtime) для замера времени до первого обновления экрана; 0 — не замеряем. */
    private var openedDirAt = 0L

    private companion object {
        const val PUBLISH_DELAY_MS = 1500L
        const val PUBLISH_DELAY_OPEN_MS = 300L
    }

    fun prioritizeFolder(relPath: String) {
        viewedDir = relPath
        openedDirAt = if (relPath.isEmpty()) 0L else android.os.SystemClock.elapsedRealtime()
        if (relPath.isEmpty()) MovieScanner.clearPriority() else MovieScanner.prioritize(relPath)
    }

    /** Сбрасывает кэш сканирования выбранного в списке ресурса, не затрагивая остальные. */
    fun clearProfileCache(id: String) {
        // После сброса ресурс открывается с корня: забываем сохранённую папку и позицию в списке
        store.deletePosition(id)
        if (id == activeProfileId) {
            positions.clear()
            viewedDir = ""
            lastDir = ""
            lastKey = null
            lastOffset = 0
            clearScanCache()
            return
        }
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) { ScanCacheStore(app, id).clear() }
    }

    /** Сбрасывает кэш сканирования: отменяет текущий обход и удаляет сохранённый список с диска. */
    fun clearScanCache() {
        cacheReset = true
        job?.cancel()
        ++scanGeneration
        cache = null
        MovieScanner.clearPriority()
        scanProgress = ""
        scanState = ScanState.Idle
        viewModelScope.launch {
            cacheLoadJob.join()
            cache = null
            withContext(Dispatchers.IO) { cacheStore.clear() }
        }
    }

    /** Сканирование приостановлено на время просмотра фильма. */
    private var scanPausedForPlayback = false

    /**
     * Плеер открыт: останавливаем фоновое сканирование, чтобы оно не отнимало процессор, сеть и память
     * (GC-паузы) у воспроизведения. Прогресс сохраняется в кэш, при возобновлении обход продолжится с места.
     */
    fun pauseScan() {
        if (job?.isActive != true) return
        scanPausedForPlayback = true
        job?.cancel()
        val state = scanState
        if (state is ScanState.Done) scanState = state.copy(scanning = false)
    }

    /** Плеер закрыт: возобновляем сканирование, приостановленное на время просмотра. */
    fun resumeScan() {
        if (!scanPausedForPlayback) return
        scanPausedForPlayback = false
        scan(keepShown = true)
    }

    fun scan(keepShown: Boolean = false) {
        if (settings.path.isBlank()) return
        // После паузы на время просмотра продолжаем с того, что уже на экране: кэш на диске отстаёт
        // (пишется раз в ~10 с), и список только что открытой папки после возврата из плеера становился пустым.
        val shown = if (keepShown) scanState as? ScanState.Done else null
        MovieScanner.clearPriority()
        if (viewedDir.isNotEmpty()) MovieScanner.prioritize(viewedDir)
        job?.cancel()
        val gen = ++scanGeneration
        posterRequested.clear()
        metaRequested.clear()
        val current = settings
        val key = currentKey()
        // Кэш того ресурса, который сканируем: если пользователь переключится на другой, запись пойдёт не туда не должна
        val scanStore = cacheStore
        val profileId = activeProfileId
        scanProgress = ""

        // Ссылка на задачу сканирования: если приложение закрыли и viewModelScope отменён,
        // сканер должен остановиться, а не продолжать работу в фоне
        val selfJob = arrayOfNulls<Job>(1)
        job = viewModelScope.launch {
            selfJob[0] = coroutineContext[Job]
            // Ждём фоновую загрузку кэша с диска: без неё сканирование перечитало бы всё заново
            cacheLoadJob.join()
            if (gen != scanGeneration) return@launch
            val previous = cache?.takeIf { it.key == key }
            // Список фильмов пополняется по мере обхода и при показе из кэша: старые остаются, новые добавляются
            val moviesByUrl = LinkedHashMap<String, Movie>()
            previous?.movies?.forEach { moviesByUrl[it.url] = it }
            shown?.movies?.forEach { moviesByUrl[it.url] = it }
            val foldersFound = LinkedHashSet<String>()
            foldersFound.addAll(previous?.folders ?: emptyList())
            if (shown != null) foldersFound.addAll(shown.folders)
            var finished = false

            // Есть кэш — показываем его и по мере обхода дополняем; нет — показываем папки и фильмы по мере находок
            scanState = if (previous != null || shown != null)
                ScanState.Done(moviesByUrl.values.toList(), scanning = true, folders = foldersFound.toList())
            else ScanState.Loading("Подключение…")

            var publishPending = false
            fun publishNow() {
                scanState = ScanState.Done(moviesByUrl.values.toList(), scanning = true, folders = foldersFound.toList())
                if (openedDirAt > 0) {
                    android.util.Log.i(
                        "OpenDirTiming",
                        "«$viewedDir»: первое обновление экрана — ${android.os.SystemClock.elapsedRealtime() - openedDirAt} мс после открытия"
                    )
                    openedDirAt = 0L
                }
            }
            // Экран обновляем не чаще раза в ~1.5 с: при чтении большой папки находки идут сотнями,
            // и публикация на каждую (копия списка 100 тыс. фильмов + пересбор и перерисовка списка на главном
            // потоке) вызывала GC-шторм и подвисания прокрутки пультом.
            // Пока открыта конкретная папка, ждём меньше (~0,3 с): пользователь смотрит на неё и ждёт содержимое.
            // Время ожидания перечитывается каждые 50 мс, поэтому открытие папки сокращает уже идущее ожидание.
            fun publish() {
                if (publishPending) return
                publishPending = true
                viewModelScope.launch {
                    val started = android.os.SystemClock.elapsedRealtime()
                    while (android.os.SystemClock.elapsedRealtime() - started <
                        (if (viewedDir.isNotEmpty()) PUBLISH_DELAY_OPEN_MS else PUBLISH_DELAY_MS)
                    ) delay(50)
                    publishPending = false
                    if (gen == scanGeneration && !finished && job?.isActive == true) publishNow()
                }
            }

            fun onFound(movie: Movie) {
                if (gen != scanGeneration || finished) return
                val old = moviesByUrl.put(movie.url, movie)
                if (old == null) publish() // уже показанные из кэша фильмы повторно экран не обновляют
            }

            fun onFoundFolder(folder: String) {
                if (gen != scanGeneration || finished) return
                if (foldersFound.add(folder)) publish()
            }

            val result = try {
                val scanResult = withContext(Dispatchers.IO) {
                    MovieScanner.scan(
                        settings = current,
                        onProgress = { msg ->
                            viewModelScope.launch {
                                if (gen == scanGeneration) {
                                    scanProgress = msg
                                    if (scanState is ScanState.Loading) {
                                        scanState = ScanState.Loading(msg)
                                    }
                                }
                            }
                        },
                        onMovie = { movie -> viewModelScope.launch { onFound(movie) } },
                        onFolder = { folder -> viewModelScope.launch { onFoundFolder(folder) } },
                        previous = previous,
                        onCheckpoint = { newDirs, movies, folders ->
                            // Обход ещё идёт: сохраняем пройденное, чтобы при прерывании не начинать с нуля.
                            // Папки, которые ещё не дошли до конца, в кэш не попадают и будут прочитаны в следующий раз.
                            // Кэш от устаревшего сканирования того же ресурса не записываем, чтобы не затереть новый.
                            // Но если пользователь ушёл на другой ресурс, финальное сохранение при отмене обязательно:
                            // иначе всё, что обход успел пройти после последнего периодического сохранения, терялось.
                            val current = gen == scanGeneration
                            if (current || activeProfileId != profileId) {
                                // Сканирование остановлено (запущено видео, смена ресурса, выход): это последний снимок,
                                // его нужно записать обязательно и срочно. Иначе при периодическом снимке пропускаем
                                // работу, пока не закончилась предыдущая запись: на слабых ТВ кэш пишется минутами.
                                val stopping = selfJob[0]?.isActive != true || !current || scanPausedForPlayback
                                if (stopping || scanStore.readyForSnapshot()) {
                                    val merged = mergeCache(previous, key, newDirs, movies, folders)
                                    if (current) cache = merged
                                    // Запись в отдельном потоке: рабочий поток сканера не ждёт диска и быстро завершается
                                    scanStore.saveAsync(merged, urgent = stopping)
                                }
                            }
                        },
                        isCancelled = { gen != scanGeneration || selfJob[0]?.isActive != true && selfJob[0] != null }
                    )
                }
                // Обход завершён полностью: кэш полный, при следующем запуске будет только проверка изменений
                val data = ScanCacheData(
                    key, scanResult.dirs, scanResult.movies, complete = true,
                    folders = scanResult.folders, authMode = scanResult.authMode
                )
                if (gen == scanGeneration) cache = data
                withContext(Dispatchers.IO) { scanStore.save(data) }
                ScanState.Done(scanResult.movies, scanResult.skippedFolders.size, scanning = false, folders = scanResult.folders)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Если есть кэш, оставляем его на экране, иначе показываем ошибку
                android.util.Log.e("MoviesViewModel", "Сканирование не удалось", e)
                if (previous != null) {
                    // Показываем то, что уже нашли в этом проходе, а не только старый кэш
                    ScanState.Done(moviesByUrl.values.toList(), scanning = false, folders = foldersFound.toList(), unavailable = true)
                } else ScanState.Error(e.message ?: e.javaClass.simpleName)
            }
            if (gen != scanGeneration) return@launch
            finished = true
            scanProgress = ""
            scanState = result
        }
    }

    /** Объединяет частичный результат обхода с прошлым кэшем: непройденные папки остаются из прошлого кэша. */
    private fun mergeCache(
        previous: ScanCacheData?,
        key: String,
        newDirs: Map<String, CachedDir>,
        movies: List<Movie>,
        folders: List<String>
    ): ScanCacheData {
        val dirs = HashMap<String, CachedDir>(previous?.dirs ?: emptyMap())
        dirs.putAll(newDirs)
        val kept = previous?.movies?.filter { (it.url.substringBeforeLast('/') + "/") !in newDirs } ?: emptyList()
        // complete остаётся прежним: false — обход ещё не закончен, true — шла проверка изменений полного кэша
        return ScanCacheData(
            key, dirs, (movies + kept).distinctBy { it.url },
            complete = previous?.complete ?: false,
            folders = (folders + (previous?.folders ?: emptyList())).distinct(),
            authMode = previous?.authMode ?: -1
        )
    }

    /** Экран сообщает, что строка фильма появилась на экране: грузим постер и характеристики только для неё. */
    fun requestDetails(movie: Movie) {
        startPoster(movie, settings.tmdbKey, scanGeneration)
        startMeta(movie, settings, scanGeneration)
    }

    private fun startPoster(movie: Movie, tmdbKey: String, gen: Int) {
        if (movie.url in posters || !posterRequested.add(movie.url)) return
        posterNotes[movie.url] = "ищем постер…"
        viewModelScope.launch {
            posterSemaphore.withPermit {
                val r = posterRepo.find(movie.title, movie.relativePath, tmdbKey)
                if (gen == scanGeneration) {
                    posterNotes[movie.url] = r.note
                    r.url?.let { posters[movie.url] = it }
                    r.rating?.let { ratings[movie.url] = it }
                }
            }
        }
    }

    private fun startMeta(movie: Movie, current: ShareSettings, gen: Int) {
        // Уже прочитанные характеристики берутся из кэша на диске, по сети не запрашиваются
        if (movie.url in videoMeta || !metaRequested.add(movie.url)) return
        viewModelScope.launch {
            metaSemaphore.withPermit {
                val meta = withContext(Dispatchers.IO) { MovieScanner.readMeta(movie.url, current) }
                if (meta != null) {
                    videoMeta[movie.url] = meta
                    scheduleMetaSave()
                }
            }
        }
    }

    /** Сохраняем характеристики на диск не чаще раза в несколько секунд. */
    private fun scheduleMetaSave() {
        if (metaSaveJob?.isActive == true) return
        metaSaveJob = viewModelScope.launch {
            delay(5000)
            val snapshot = HashMap(videoMeta)
            withContext(Dispatchers.IO) { cacheStore.saveMeta(snapshot) }
        }
    }

    override fun onCleared() {
        cacheStore.saveMeta(HashMap(videoMeta))
        super.onCleared()
    }
}
