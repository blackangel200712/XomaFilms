package com.example.myfistapp

import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile
import java.util.Properties

data class Movie(
    val title: String,
    val relativePath: String,
    val sizeBytes: Long,
    val url: String,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0,
    val extension: String = ""
)

data class VideoMeta(val width: Int, val height: Int, val durationMs: Long)

/** Результат сканирования: найденные видео и список папок, которые не удалось прочитать. */
data class ScanResult(
    val movies: List<Movie>,
    val skippedFolders: List<String>,
    val dirs: Map<String, CachedDir> = emptyMap(),
    /** Все найденные папки (относительные пути с «/» на конце), включая пустые. */
    val folders: List<String> = emptyList(),
    /** Сработавший способ гостевого входа (-1 — вход по логину/паролю или способ неизвестен). */
    val authMode: Int = -1
)

object MovieScanner {
    private const val MAX_DEPTH = 6
    private const val SCAN_THREADS = 6

    /** Потоки, которые читают только срочные папки (открытые пользователем): не заняты общим обходом. */
    private const val PRIORITY_THREADS = 2

    /** Момент, когда пользователь открыл папку (elapsedRealtime), для замера задержки в логе `OpenDirTiming`. */
    @Volatile
    private var openedAt = 0L

    /** Папки (относительные пути), которые пользователь открыл во время сканирования: читаются вне очереди. */
    private val priorityPaths = java.util.concurrent.ConcurrentLinkedQueue<String>()

    /** Последняя открытая пользователем папка: её родители и она сама при обнаружении встают в очереди первыми. */
    @Volatile
    private var activePrefix: String? = null

    fun prioritize(relPath: String) {
        val p = relPath.trim('/') + "/"
        openedAt = android.os.SystemClock.elapsedRealtime()
        activePrefix = p
        priorityPaths.add(p)
    }

    fun clearPriority() {
        openedAt = 0L
        priorityPaths.clear()
        activePrefix = null
        // Метка «пересмотреть очереди»: сканер вернёт срочные папки в обычную очередь
        priorityPaths.add("")
    }

    private val BARE_PERCENT = Regex("%(?![0-9A-Fa-f]{2})")

    /**
     * Относительный путь из адреса SMB без процентного кодирования. Имя папки вроде «100% любви» или «Скидка 50%»
     * содержит «%» не в виде escape-последовательности, и обычный URLDecoder на нём бросает исключение:
     * из-за этого обход папки обрывался на первой такой подпапке, а остальные не попадали в список.
     */
    internal fun decodeRelative(path: String): String =
        java.net.URLDecoder.decode(path.replace(BARE_PERCENT, "%25"), "UTF-8")

    private val VIDEO_EXTENSIONS = setOf(
        "mkv", "mp4", "avi", "mov", "wmv", "m4v", "mpg", "mpeg", "ts", "m2ts", "flv", "webm", "iso"
    )

    // Сработавший способ гостевого входа: 0 — анонимно, 1 — пользователь «guest», 2 — пустой пользователь.
    // -1 — ещё не проверяли.
    @Volatile
    private var guestChoice = -1

    /** Смена сетевого ресурса: способ гостевого входа у другого сервера может быть иным. */
    fun resetGuestChoice() {
        guestChoice = -1
    }

    /**
     * Рекурсивно обходит папку по SMB и возвращает найденные видеофайлы. Вызывать не из главного потока.
     * onProgress получает текст текущего этапа: какой вход пробуем, выполнен ли вход, сколько папок прочитано.
     * Перебор способов входа идёт только если не удалось прочитать корневую папку; недоступные вложенные
     * папки (например, системные $RECYCLE.BIN, System Volume Information) пропускаются.
     */
    fun scan(
        settings: ShareSettings,
        onProgress: (String) -> Unit = {},
        onMovie: (Movie) -> Unit = {},
        onFolder: (String) -> Unit = {},
        previous: ScanCacheData? = null,
        onCheckpoint: (dirs: Map<String, CachedDir>, movies: List<Movie>, folders: List<String>) -> Unit = { _, _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): ScanResult {
        val baseUrl = normalizeUrl(settings.path)
        // Быстрая проверка: если сервер не отвечает на SMB-порты, не перебираем способы входа
        // (каждый ждал бы таймаут подключения) и сразу сообщаем о недоступности.
        onProgress("Подключение…")
        checkReachable(baseUrl)
        if (settings.username.isNotBlank()) {
            onProgress("Подключение…")
            val ctx = buildContext(settings, -1)
            try {
                return scanWith(ctx, baseUrl, onProgress, onMovie, previous, onCheckpoint, isCancelled, onFolder)
            } finally {
                runCatching { ctx.close() }
            }
        }
        // Гостевой доступ: серверы пускают по-разному (анонимно, как guest, пустой пользователь,
        // старые устройства — только по SMB1). Пробуем по очереди, начиная с уже сработавшего способа.
        if (guestChoice < 0 && previous != null && previous.authMode >= 0) guestChoice = previous.authMode
        val order = (listOf(guestChoice).filter { it >= 0 } + listOf(0, 1, 2, 3, 4)).distinct()
        val errors = ArrayList<String>()
        for (mode in order) {
            val label = guestLabel(mode)
            onProgress("Подключение…")
            val ctx = buildContext(settings, mode)
            try {
                val scanResult = scanWith(ctx, baseUrl, onProgress, onMovie, previous, onCheckpoint, isCancelled, onFolder)
                guestChoice = mode
                return scanResult.copy(authMode = mode)
            } catch (e: java.util.concurrent.CancellationException) {
                throw e // сканирование отменено — не пробуем другие способы входа
            } catch (e: Exception) {
                // Ошибка именно на входе/корневой папке — пробуем следующий способ
                errors += "$label — ${e.message ?: e.javaClass.simpleName}"
            } finally {
                runCatching { ctx.close() }
            }
        }
        throw Exception(errors.joinToString("; "))
    }

    /** Проверяет, что сервер принимает TCP-подключения на SMB-порты (445, затем 139). Иначе бросает исключение за ~4 с. */
    private fun checkReachable(baseUrl: String) {
        val host = baseUrl.removePrefix("smb://").substringBefore('/').substringAfterLast('@').substringBefore(':')
        if (host.isBlank()) return
        var lastError: Exception? = null
        for (port in intArrayOf(445, 139)) {
            try {
                java.net.Socket().use { s ->
                    s.connect(java.net.InetSocketAddress(host, port), 4000)
                }
                return
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw Exception("Сервер $host не отвечает (${lastError?.message ?: lastError?.javaClass?.simpleName})")
    }

    private fun guestLabel(mode: Int) = when (mode) {
        0 -> "анонимно"
        1 -> "guest"
        2 -> "пустой пользователь"
        3 -> "анонимно SMB1"
        else -> "guest SMB1"
    }

    /**
     * Возвращает результат сканирования; бросает исключение, если не удалось войти и прочитать корневую папку.
     * Обход идёт в два этапа: сначала только каталоги (структура папок появляется сразу, onFolder),
     * затем чтение видеофайлов в найденных папках (onMovie).
     */
    private fun scanWith(
        ctx: jcifs.CIFSContext,
        baseUrl: String,
        onProgress: (String) -> Unit,
        onMovie: (Movie) -> Unit,
        previous: ScanCacheData?,
        onCheckpoint: (Map<String, CachedDir>, List<Movie>, List<String>) -> Unit,
        isCancelled: () -> Boolean,
        onFolder: (String) -> Unit
    ): ScanResult {
        // Обход многопоточный: всё общее состояние меняется только под lock
        val lock = Any()
        // Прерыванный в прошлый раз обход продолжаем с места остановки: уже прочитанные папки
        // берём из кэша, а в очередь ставим только найденные, но ещё не прочитанные.
        val resumeFrom = previous?.takeIf { !it.complete && it.dirs.containsKey(baseUrl) }
        val result = mutableListOf<Movie>()
        // При продолжении в результат сразу попадают фильмы из уже полностью прочитанных папок
        if (resumeFrom != null) {
            result.addAll(resumeFrom.movies.filter { (it.url.substringBeforeLast('/') + "/") in resumeFrom.dirs })
        }
        val foldersOut = LinkedHashSet<String>()
        if (resumeFrom != null) foldersOut.addAll(resumeFrom.folders)
        val skipped = mutableListOf<String>()
        val newDirs = HashMap<String, CachedDir>()
        if (resumeFrom != null) newDirs.putAll(resumeFrom.dirs)
        var lastCheckpoint = 0L
        val checkpointLock = java.util.concurrent.locks.ReentrantLock()
        // Промежуточное сохранение: пройденное сохраняется периодически (~раз в 10 с), чтобы при
        // закрытии приложения прогресс не терялся. Принудительно (force) — только в конце/при отмене.
        // Снимок данных делается под lock, а сама запись JSON на диск (несколько секунд) — уже без него,
        // иначе остальные потоки сканера всё это время простаивают в ожидании lock.
        fun checkpoint(force: Boolean = false) {
            if (force) checkpointLock.lock() else if (!checkpointLock.tryLock()) return
            try {
                val snapshot = synchronized(lock) {
                    val now = System.currentTimeMillis()
                    if (newDirs.isEmpty() && foldersOut.isEmpty()) null
                    else if (force || now - lastCheckpoint > 10_000) {
                        lastCheckpoint = now
                        Triple(HashMap(newDirs), result.toList(), foldersOut.toList())
                    } else null
                } ?: return
                runCatching { onCheckpoint(snapshot.first, snapshot.second, snapshot.third) }
            } finally {
                checkpointLock.unlock()
            }
        }
        val prevMovies = previous?.movies?.groupBy { it.url.substringBeforeLast('/') + "/" } ?: emptyMap()
        var dirsVisited = resumeFrom?.dirs?.size ?: 0
        var lastReport = 0L
        fun report(phase: String) {
            val text = synchronized(lock) {
                val now = System.currentTimeMillis()
                if (dirsVisited == 1 || now - lastReport > 500) {
                    lastReport = now
                    val skippedNote = if (skipped.isNotEmpty()) ", пропущено папок: ${skipped.size}" else ""
                    "$phase: папок $dirsVisited, видео ${result.size}$skippedNote"
                } else null
            }
            if (text != null) onProgress(text)
        }
        fun skip(text: String) = synchronized(lock) {
            android.util.Log.w("MovieScanner", "пропущено: $text")
            skipped += text
        }

        fun dirUrl(f: SmbFile): String = f.url.toString().let { if (it.endsWith("/")) it else "$it/" }
        fun relDir(url: String): String = decodeRelative(url.removePrefix(baseUrl))
        fun emitFolder(url: String) {
            val rel = relDir(url)
            if (rel.isNotEmpty() && rel != "/" && synchronized(lock) { foldersOut.add(rel) }) onFolder(rel)
        }
        fun emitMovie(m: Movie) {
            synchronized(lock) { result += m }
            onMovie(m)
        }

        fun sortKey(name: String) = name.lowercase().replace('ё', 'е')

        // Папки, чтение которых уже началось: одну папку читаем один раз, даже если её поставили в очередь дважды
        // (обычным путём и напрямую, когда пользователь открыл папку раньше, чем обход до неё дошёл).
        val claimed = HashSet<String>()
        // Адреса папок из прошлого кэша по относительному пути: позволяют поставить открытую папку в очередь
        // сразу, не дожидаясь, пока обход прочитает её родителей и найдёт её сам.
        val cachedByRel: Map<String, String> by lazy { previous?.dirs?.keys?.associateBy { relDir(it) } ?: emptyMap() }

        /** Замер: сколько прошло с момента, как пользователь открыл эту папку, до этапа [stage]. */
        fun openedLog(url: String, stage: String) {
            val t = openedAt
            val ap = activePrefix
            if (t > 0 && ap != null && relDir(url) == ap) {
                android.util.Log.i(
                    "OpenDirTiming",
                    "«${ap.trimEnd('/')}»: $stage — ${android.os.SystemClock.elapsedRealtime() - t} мс после открытия"
                )
            }
        }

        // Очередь папок для рабочих потоков. Подпапки кладутся в начало очереди (по алфавиту),
        // поэтому обход идёт примерно в глубину: папка верхнего уровня заканчивается раньше следующей.
        val queue = java.util.concurrent.LinkedBlockingDeque<Pair<SmbFile, Int>>()
        // Отдельная очередь для папок, которые открыл пользователь: потоки берут из неё первой.
        // Раньше такие папки просто ставились в начало общей очереди, но любая найденная потоком
        // подпапка вставала ещё левее (addFirst) — и открытая папка ждала, пока обход уйдёт вглубь
        // всех предыдущих (А, Б, В…): в папке «Н» не было ни фильмов, ни полного списка папок.
        val urgentQueue = java.util.concurrent.LinkedBlockingDeque<Pair<SmbFile, Int>>()
        val pending = java.util.concurrent.atomic.AtomicInteger(0)
        fun enqueueAll(dirs: List<SmbFile>, depth: Int) {
            pending.addAndGet(dirs.size)
            // Папки на пути к открытой пользователем (и внутри неё) идут первыми, даже если найдены только сейчас
            val ap = activePrefix
            val (urgent, normal) = if (ap == null) emptyList<SmbFile>() to dirs else dirs.partition {
                val rel = relDir(dirUrl(it))
                ap.startsWith(rel) || rel.startsWith(ap)
            }
            for (d in normal.asReversed()) queue.addFirst(d to depth)
            for (d in urgent) urgentQueue.addLast(d to depth)
        }

        // Пользователь открыл папку (или вернулся в корень): заново расставляем очереди по текущей открытой папке.
        // Раньше папка из обычной очереди переносилась в конец срочной, а уже стоявшие в срочной оставались на месте:
        // открытая вложенная папка ждала за всем, что поставили срочным при входе в родительскую.
        // Теперь очереди перебираются целиком: нужные папки (открытая, её подпапки и родители) идут в начало срочной
        // по глубине, а прежние срочные, ставшие ненужными, возвращаются в начало обычной очереди.
        // Пока очередь вычерпана, воркеры просто ждут; счётчик pending не меняется, задачи не теряются и не дублируются.
        fun applyPriority() {
            if (priorityPaths.poll() == null) return
            while (priorityPaths.poll() != null) { /* нужен только последний выбор — activePrefix */ }
            val ap = activePrefix
            val urgent = ArrayList<Pair<SmbFile, Int>>()
            val normal = ArrayList<Pair<SmbFile, Int>>()
            urgentQueue.drainTo(urgent)
            queue.drainTo(normal)
            fun wanted(t: Pair<SmbFile, Int>): Boolean {
                if (ap == null) return false
                val rel = relDir(dirUrl(t.first))
                return rel.startsWith(ap) || ap.startsWith(rel)
            }
            val staleUrgent = urgent.filterNot { wanted(it) }
            val wantedAll = (urgent + normal).filter { wanted(it) }
                .sortedBy { relDir(dirUrl(it.first)).count { c -> c == '/' } }
            val rest = staleUrgent + normal.filterNot { wanted(it) }
            for (t in wantedAll) urgentQueue.addLast(t)
            for (t in rest.asReversed()) queue.addFirst(t)

            // Открытая папка ещё не стоит ни в одной очереди и не читается (обход не дошёл до её родителей):
            // ставим её в начало срочной очереди напрямую по адресу из прошлого кэша.
            if (ap != null) {
                val url = cachedByRel[ap]
                val depth = ap.count { it == '/' }
                if (url != null && depth <= MAX_DEPTH &&
                    resumeFrom?.dirs?.containsKey(url) != true &&
                    synchronized(lock) { url !in claimed } &&
                    (urgent + normal).none { dirUrl(it.first) == url }
                ) {
                    pending.incrementAndGet()
                    urgentQueue.addFirst(SmbFile(url, ctx) to depth)
                }
            }
        }

        // Читает одну папку: показывает подпапки, читает видеофайлы, подпапки отдаёт в очередь.
        fun walkDir(dir: SmbFile, depth: Int, isRoot: Boolean) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("scan cancelled")
            val url = dirUrl(dir)
            if (!synchronized(lock) { claimed.add(url) }) return // уже читается или прочитана другим потоком
            // Для корня ошибка здесь означает неверный способ входа — пробрасываем её наверх
            val mtime = try {
                dir.lastModified()
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isRoot) throw e
                skip("${dir.name.trimEnd('/')}: ${e.message ?: e.javaClass.simpleName}")
                return
            }
            val cached = previous?.dirs?.get(url)
            if (cached != null && mtime > 0 && cached.mtime == mtime) {
                // Папка не менялась с прошлого раза: её фильмы и список подпапок берём из кэша,
                // а подпапки обходим (так доходим и до ещё не прочитанных)
                emitFolder(url)
                prevMovies[url]?.forEach { emitMovie(it) }
                synchronized(lock) { newDirs[url] = cached; dirsVisited++ }
                openedLog(url, "папка из кэша показана (файлов ${prevMovies[url]?.size ?: 0})")
                report("Обход")
                checkpoint()
                if (depth < MAX_DEPTH) enqueueAll(cached.subdirs.map { SmbFile(it, dir.context) }, depth + 1)
                return
            }
            val entries = try {
                dir.listFiles()
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isRoot) throw e
                skip("${dir.name.trimEnd('/')}: ${e.message ?: e.javaClass.simpleName}")
                return
            }
            val dirs = ArrayList<SmbFile>()
            val files = ArrayList<SmbFile>()
            for (file in entries) {
                try {
                    if (file.isDirectory) dirs += file else files += file
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    skip("${file.name}: ${e.message ?: e.javaClass.simpleName}")
                }
            }
            val sortedDirs = dirs.sortedBy { sortKey(it.name) }
            // Все подпапки этой папки сразу появляются в списке (по алфавиту)
            val subdirs = ArrayList<String>()
            for (d in sortedDirs) {
                val subUrl = dirUrl(d)
                subdirs += subUrl
                emitFolder(subUrl)
            }
            emitFolder(url)
            synchronized(lock) { dirsVisited++ }
            openedLog(url, "список прочитан (подпапок ${sortedDirs.size}, файлов ${files.size})")
            report("Обход")
            // Подпапки сразу отдаём другим потокам, не дожидаясь чтения файлов этой папки
            if (depth < MAX_DEPTH) enqueueAll(sortedDirs, depth + 1)
            // Файлы этой папки
            for (file in files) {
                if (isCancelled()) throw java.util.concurrent.CancellationException("scan cancelled")
                try {
                    val found = ArrayList<Movie>(1)
                    addMovie(file, baseUrl, found, onMovie)
                    synchronized(lock) { result += found }
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    skip("${file.name}: ${e.message ?: e.javaClass.simpleName}")
                }
            }
            synchronized(lock) { newDirs[url] = CachedDir(mtime, subdirs) }
            openedLog(url, "файлы прочитаны")
            report("Чтение файлов")
            checkpoint()
        }

        try {
            if (resumeFrom != null) {
                // Продолжаем с прерванного места: в очередь попадают только папки, которые уже найдены
                // в прочитанных папках, но ещё не читались; прочитанные папки повторно не обходятся
                val known = resumeFrom.dirs
                val pendingDirs = ArrayList<Pair<String, Int>>()
                for ((url, cached) in known) {
                    val depth = relDir(url).count { it == '/' }
                    if (depth >= MAX_DEPTH) continue
                    for (sub in cached.subdirs) if (sub !in known) pendingDirs.add(sub to depth + 1)
                }
                val sortedPending = pendingDirs
                    .distinctBy { it.first }
                    .sortedBy { relDir(it.first).lowercase().replace('ё', 'е') }
                for ((url, depth) in sortedPending) queue.addLast(SmbFile(url, ctx) to depth)
                pending.addAndGet(sortedPending.size)
            } else {
                // Корень читаем в текущем потоке: ошибка входа должна дойти до перебора способов входа
                walkDir(SmbFile(baseUrl, ctx), 0, true)
            }
            pending.addAndGet(0)
            val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
            // Цикл потока обхода. Обычные потоки берут срочную очередь первой, затем общую. Срочные потоки
            // (urgentOnly) читают только срочную очередь и не заняты долгими папками общего обхода,
            // поэтому открытая пользователем папка начинает читаться сразу.
            fun workerLoop(urgentOnly: Boolean) {
                while (!cancelled.get()) {
                    runCatching { applyPriority() }
                    val task = if (urgentOnly) urgentQueue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                    else urgentQueue.poll() ?: queue.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (task == null) {
                        if (pending.get() == 0) break else continue
                    }
                    try {
                        walkDir(task.first, task.second, false)
                    } catch (e: java.util.concurrent.CancellationException) {
                        cancelled.set(true)
                    } catch (e: Exception) {
                        skip("${task.first.name}: ${e.message ?: e.javaClass.simpleName}")
                    } finally {
                        pending.decrementAndGet()
                    }
                }
            }
            val workers = (1..SCAN_THREADS).map { n ->
                Thread { workerLoop(false) }.apply {
                    name = "smb-scan-$n"; isDaemon = true
                    // Обход — фоновая работа: интерфейс (прокрутка, пульт) важнее и не должен ждать процессор
                    priority = Thread.MIN_PRIORITY
                    start()
                }
            } + (1..PRIORITY_THREADS).map { n ->
                // Срочные потоки с обычным приоритетом: от них зависит, как быстро появится открытая папка
                Thread { workerLoop(true) }.apply {
                    name = "smb-prio-$n"; isDaemon = true
                    start()
                }
            }
            workers.forEach { it.join() }
            if (cancelled.get() || isCancelled()) throw java.util.concurrent.CancellationException("scan cancelled")
        } finally {
            // При отмене (закрытие приложения, новое сканирование) или ошибке сохраняем то, что успели пройти
            checkpoint(force = true)
        }
        return synchronized(lock) {
            ScanResult(
                result.distinctBy { it.url }.sortedBy { it.title.lowercase() },
                skipped.toList(),
                HashMap(newDirs),
                foldersOut.toList()
            )
        }
    }

    private fun addMovie(file: SmbFile, baseUrl: String, out: MutableList<Movie>, onMovie: (Movie) -> Unit) {
        val name = file.name
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext in VIDEO_EXTENSIONS) {
            val title = name.substringBeforeLast('.')
            // Быстрое сканирование: метаданные видео не читаем, только разрешение из имени файла
            val fallback = resolutionFromName(title)
            val movie = Movie(
                title = title,
                relativePath = decodeRelative(file.url.toString().removePrefix(baseUrl)),
                sizeBytes = file.length(),
                url = file.url.toString(),
                width = fallback?.first ?: 0,
                height = fallback?.second ?: 0,
                extension = ext.uppercase()
            )
            out += movie
            onMovie(movie) // отдаём сразу, не дожидаясь конца обхода
        }
    }

    /** Контекст jcifs с учётными данными из настроек (для гостя — уже проверенным способом входа). Закрывать после использования. */
    fun credentials(settings: ShareSettings): jcifs.CIFSContext {
        val mode = when {
            settings.username.isNotBlank() -> -1
            guestChoice >= 0 -> guestChoice
            else -> 0
        }
        return buildContext(settings, mode)
    }

    private fun buildContext(settings: ShareSettings, mode: Int): jcifs.CIFSContext {
        val props = Properties()
        if (mode == 3 || mode == 4) {
            // Только SMB1
            props.setProperty("jcifs.smb.client.minVersion", "SMB1")
            props.setProperty("jcifs.smb.client.maxVersion", "SMB1")
        }
        // Сервер часто пускает по логину/паролю, но назначает сессию гостевой. По умолчанию jcifs-ng
        // отклоняет такую сессию («Logon failure»), поэтому разрешаем гостевой вход явно.
        props.setProperty("jcifs.smb.client.allowGuestFallback", "true")
        // Таймауты: зависший запрос к NAS не должен вешать обход навсегда
        props.setProperty("jcifs.smb.client.connTimeout", "15000")
        props.setProperty("jcifs.smb.client.responseTimeout", "30000")
        props.setProperty("jcifs.smb.client.soTimeout", "35000")
        props.setProperty("jcifs.smb.client.guestUsername", "guest")
        props.setProperty("jcifs.smb.client.guestPassword", "")
        // Не требовать подпись SMB и шифрование: старые NAS, роутеры и гостевые сессии их не поддерживают.
        // Аналог Set-SmbClientConfiguration -RequireSecuritySignature $false на Windows
        // (у jcifs-ng ipcSigningEnforced по умолчанию включён).
        props.setProperty("jcifs.smb.client.signingPreferred", "false")
        props.setProperty("jcifs.smb.client.signingEnforced", "false")
        props.setProperty("jcifs.smb.client.ipcSigningEnforced", "false")
        props.setProperty("jcifs.smb.client.encryptionEnabled", "false")
        props.setProperty("jcifs.smb.client.disableSpnegoIntegrity", "true")
        props.setProperty("jcifs.smb.client.enforceSpnegoIntegrity", "false")
        val context = BaseContext(PropertyConfiguration(props))
        return when (mode) {
            0, 3 -> context.withAnonymousCredentials()
            // Обычные учётные данные guest с пустым паролем (как в других приложениях на ТВ)
            1, 4 -> context.withCredentials(NtlmPasswordAuthenticator(null, "guest", ""))
            2 -> context.withCredentials(NtlmPasswordAuthenticator(null, "", ""))
            else -> {
                val (domain, user) = splitDomain(settings.username.trim())
                context.withCredentials(NtlmPasswordAuthenticator(domain, user, settings.password))
            }
        }
    }

    /** Разрешение и длительность из заголовка файла. Вызывать не из главного потока. */
    fun readMeta(url: String, settings: ShareSettings): VideoMeta? {
        val credentials = credentials(settings)
        val retriever = MediaMetadataRetriever()
        return try {
            val file = SmbFile(url, credentials)
            retriever.setDataSource(SmbDataSource(file))
            var w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rotation == 90 || rotation == 270) { val t = w; w = h; h = t }
            val d = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (w <= 0 && h <= 0 && d <= 0) null else VideoMeta(w, h, d)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
            runCatching { credentials.close() }
        }
    }

    // Регулярные выражения разрешения компилируются один раз, а не на каждый файл при сканировании
    private val RES_4K = Regex("""(?i)(^|[.\s_\-\[(])(2160p|4k|uhd)\b""")
    private val RES_1080 = Regex("""(?i)(^|[.\s_\-\[(])1080[pi]\b""")
    private val RES_720 = Regex("""(?i)(^|[.\s_\-\[(])720p\b""")
    private val RES_576 = Regex("""(?i)(^|[.\s_\-\[(])576p\b""")
    private val RES_480 = Regex("""(?i)(^|[.\s_\-\[(])480p\b""")

    /** Запасной вариант: разрешение из имени файла (1080p, 720p, 4K, ...). */
    private fun resolutionFromName(title: String): Pair<Int, Int>? = when {
        RES_4K.containsMatchIn(title) -> 3840 to 2160
        RES_1080.containsMatchIn(title) -> 1920 to 1080
        RES_720.containsMatchIn(title) -> 1280 to 720
        RES_576.containsMatchIn(title) -> 720 to 576
        RES_480.containsMatchIn(title) -> 854 to 480
        else -> null
    }

    /** Произвольный доступ к файлу по SMB, чтобы MediaMetadataRetriever прочитал заголовок видео. */
    class SmbDataSource(private val file: SmbFile) : MediaDataSource() {
        private val length = file.length()
        private var raf: SmbRandomAccessFile? = null

        @Synchronized
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= length) return -1
            val r = raf ?: SmbRandomAccessFile(file, "r").also { raf = it }
            r.seek(position)
            val want = minOf(size.toLong(), length - position).toInt()
            var total = 0
            while (total < want) {
                val n = r.read(buffer, offset + total, want - total)
                if (n < 0) break
                total += n
            }
            return if (total == 0) -1 else total
        }

        override fun getSize(): Long = length

        @Synchronized
        override fun close() {
            runCatching { raf?.close() }
            raf = null
        }
    }

    /** Принимает `\\server\share\dir` или `smb://server/share/dir` и возвращает `smb://server/share/dir/`. */
    fun normalizeUrl(input: String): String {
        var p = input.trim().replace('\\', '/')
        p = when {
            p.startsWith("smb://", ignoreCase = true) -> "smb://" + p.substring(6)
            p.startsWith("//") -> "smb:$p"
            else -> "smb://$p"
        }
        return p.trimEnd('/') + "/"
    }

    /** Ссылка для внешнего плеера: smb://user:pass@server/share/file.mkv (логин и пароль — если заданы). */
    fun playableUrl(movie: Movie, settings: ShareSettings): String {
        if (settings.username.isBlank()) return movie.url
        fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        val (domain, user) = splitDomain(settings.username.trim())
        val login = (if (domain != null) enc(domain) + ";" else "") + enc(user)
        val rest = movie.url.removePrefix("smb://")
        return "smb://$login:${enc(settings.password)}@$rest"
    }

    private fun splitDomain(user: String): Pair<String?, String> {
        val i = user.indexOf('\\')
        return if (i > 0) user.substring(0, i) to user.substring(i + 1) else null to user
    }
}
