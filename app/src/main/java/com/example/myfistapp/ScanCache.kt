package com.example.myfistapp

import android.content.Context
import android.util.JsonWriter
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Кэш одной папки: дата изменения и список подпапок (адреса). Если дата не изменилась — папку не перечитываем. */
data class CachedDir(val mtime: Long, val subdirs: List<String>)

/** Результат прошлого сканирования: ключ (адрес корневой папки), папки и найденные фильмы. */
data class ScanCacheData(
    val key: String,
    val dirs: Map<String, CachedDir>,
    val movies: List<Movie>,
    /** true — обход был доведён до конца; false — прерван, и при следующем запуске его нужно продолжить. */
    val complete: Boolean = false,
    /** Структура папок (относительные пути с «/» на конце). */
    val folders: List<String> = emptyList(),
    /** Сработавший способ гостевого входа (-1 — неизвестен): при следующем запуске пробуется первым. */
    val authMode: Int = -1
)

/**
 * Хранит кэш сканирования и прочитанные характеристики видео в файлах приложения.
 * Кэш сканирования у каждого сетевого ресурса свой; характеристики видео общие (ключ — адрес файла).
 */
class ScanCacheStore(context: Context, profileId: String = LEGACY_PROFILE_ID) {
    private val scanFile = File(
        context.filesDir,
        if (profileId == LEGACY_PROFILE_ID) "scan_cache.json" else "scan_cache_$profileId.json"
    )
    private val metaFile = File(context.filesDir, "meta_cache.json")

    fun load(): ScanCacheData? {
        return try {
            if (!scanFile.exists()) null else {
                // Потоковое чтение: раньше весь файл читался в одну строку и разбирался в JSONObject, и кэш в 40 МБ
                // требовал сотен мегабайт сразу (OutOfMemoryError на запуске при лимите кучи 192 МБ).
                android.util.JsonReader(
                    java.io.BufferedReader(java.io.InputStreamReader(java.io.FileInputStream(scanFile), Charsets.UTF_8), 256 * 1024)
                ).use { readScan(it) }
            }
        } catch (e: OutOfMemoryError) {
            Log.w("ScanCache", "load failed: не хватило памяти, кэш пропущен")
            null
        } catch (e: Exception) {
            Log.w("ScanCache", "load failed: ${e.message}")
            null
        }
    }

    private fun readScan(r: android.util.JsonReader): ScanCacheData? {
        var key: String? = null
        val dirs = HashMap<String, CachedDir>()
        val movies = ArrayList<Movie>()
        var folders: ArrayList<String>? = null
        var complete = false
        var auth = -1
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                // Кэш старых версий мог содержать папки, ошибочно отмеченные пройденными при отмене сканирования.
                // Такой кэш отбрасываем — будет один полный обход (с сохранением прогресса).
                "v" -> if (r.nextInt() != CACHE_VERSION) return null
                "key" -> key = r.nextString()
                "dirs" -> {
                    r.beginObject()
                    while (r.hasNext()) {
                        val k = r.nextName()
                        var m = 0L
                        val subs = ArrayList<String>()
                        r.beginObject()
                        while (r.hasNext()) {
                            when (r.nextName()) {
                                "m" -> m = r.nextLong()
                                "s" -> {
                                    r.beginArray()
                                    while (r.hasNext()) subs.add(r.nextString())
                                    r.endArray()
                                }
                                else -> r.skipValue()
                            }
                        }
                        r.endObject()
                        subs.trimToSize()
                        dirs[k] = CachedDir(m, subs)
                    }
                    r.endObject()
                }
                "movies" -> {
                    r.beginArray()
                    while (r.hasNext()) {
                        var t = ""; var p = ""; var z = 0L; var u = ""; var w = 0; var h = 0; var e = ""
                        r.beginObject()
                        while (r.hasNext()) {
                            when (r.nextName()) {
                                "t" -> t = r.nextString()
                                "p" -> p = r.nextString()
                                "z" -> z = r.nextLong()
                                "u" -> u = r.nextString()
                                "w" -> w = r.nextInt()
                                "h" -> h = r.nextInt()
                                "e" -> e = r.nextString()
                                else -> r.skipValue()
                            }
                        }
                        r.endObject()
                        movies.add(Movie(title = t, relativePath = p, sizeBytes = z, url = u, width = w, height = h, extension = e))
                    }
                    r.endArray()
                }
                "complete" -> complete = r.nextBoolean()
                "folders" -> {
                    val list = ArrayList<String>()
                    r.beginArray()
                    while (r.hasNext()) list.add(r.nextString())
                    r.endArray()
                    folders = list
                }
                "auth" -> auth = r.nextInt()
                else -> r.skipValue()
            }
        }
        r.endObject()
        val k = key ?: return null
        val folderList = folders ?: run {
            // Кэш прежней версии без списка папок — восстанавливаем его из адресов папок
            val base = k.substringBefore("|")
            dirs.keys.mapNotNull { d ->
                if (!d.startsWith(base)) null
                else MovieScanner.decodeRelative(d.removePrefix(base)).takeIf { it.isNotEmpty() }
            }
        }
        return ScanCacheData(k, dirs, movies, complete, folderList, auth)
    }

    /** Снимок кэша с порядковым номером: запись более старого снимка не должна затирать более новый. */
    private class Snapshot(val data: ScanCacheData, val seq: Long)

    /** Состояние записи одного файла кэша; общее для всех объектов ScanCacheStore, открытых на этот файл. */
    private class FileState {
        val seq = AtomicLong()
        @Volatile var written = 0L
        val pending = AtomicReference<Snapshot?>(null)
        val writing = AtomicBoolean(false)
        @Volatile var urgent = false
        @Volatile var lastEndMs = 0L
        @Volatile var lastDurationMs = 0L
    }

    private val state = states.getOrPut(scanFile.path) { FileState() }

    /** Записывает кэш сразу, в этом потоке. Более старый снимок, чем уже записанный, пропускается. */
    fun save(data: ScanCacheData) = write(Snapshot(data, state.seq.incrementAndGet()))

    /**
     * Ставит запись в очередь и сразу возвращает управление: рабочие потоки сканера не ждут медленной записи
     * (на слабых ТВ кэш в десятки мегабайт пишется минутами). Пока идёт запись, новые снимки заменяют друг друга —
     * пишется только самый свежий. [urgent] — записать немедленно, без паузы между записями (сканирование остановлено,
     * например запущено видео).
     */
    fun saveAsync(data: ScanCacheData, urgent: Boolean = false) {
        state.pending.set(Snapshot(data, state.seq.incrementAndGet()))
        if (urgent) state.urgent = true
        startWriter()
    }

    /** Можно ли сейчас делать новый снимок для фоновой записи: предыдущая запись закончена и выдержана пауза. */
    fun readyForSnapshot(): Boolean =
        !state.writing.get() && System.currentTimeMillis() - state.lastEndMs >= writeGapMs()

    // Пауза между записями: не меньше 10 с и вдвое больше длительности прошлой записи — запись занимает не более трети времени
    private fun writeGapMs() = maxOf(10_000L, state.lastDurationMs * 2)

    private fun startWriter() {
        if (!state.writing.compareAndSet(false, true)) return
        Thread({
            try {
                while (true) {
                    // Выдерживаем паузу после прошлой записи; срочный снимок пишем без ожидания
                    while (!state.urgent && System.currentTimeMillis() - state.lastEndMs < writeGapMs()) {
                        Thread.sleep(500)
                    }
                    val snap = state.pending.getAndSet(null) ?: break
                    state.urgent = false
                    write(snap)
                }
            } catch (e: InterruptedException) {
                // процесс завершается — снимок так и остаётся незаписанным
            } finally {
                state.writing.set(false)
                // снимок мог прийти между последней проверкой и сбросом флага
                if (state.pending.get() != null) startWriter()
            }
        }, "scan-cache-writer").apply { priority = Thread.NORM_PRIORITY; start() }
    }

    private fun write(snap: Snapshot) = synchronized(FILE_LOCK) {
        if (snap.seq < state.written) return@synchronized
        state.written = snap.seq
        val t0 = System.currentTimeMillis()
        saveLocked(snap.data)
        state.lastDurationMs = System.currentTimeMillis() - t0
        state.lastEndMs = System.currentTimeMillis()
    }

    private fun saveLocked(data: ScanCacheData) {
        try {
            // Потоковая запись: раньше весь кэш собирался в JSONObject и одну строку в памяти,
            // и при десятках тысяч фильмов это давало десятки мегабайт и OutOfMemoryError.
            // Строки пишутся целиком: android.util.JsonWriter выводил их посимвольно через синхронизированный
            // кодировщик, и на слабом ТВ кэш в 30 МБ записывался десятки минут (около 70 КБ/с).
            val t0 = System.currentTimeMillis()
            writeAtomic(scanFile) { out ->
                val sb = StringBuilder(2048)
                sb.append("{\"v\":").append(CACHE_VERSION).append(",\"key\":")
                jsonString(sb, data.key)
                sb.append(",\"dirs\":{")
                out.write(sb.toString())
                var first = true
                for ((k, v) in data.dirs) {
                    sb.setLength(0)
                    if (!first) sb.append(',')
                    first = false
                    jsonString(sb, k)
                    sb.append(":{\"m\":").append(v.mtime).append(",\"s\":[")
                    for (i in v.subdirs.indices) {
                        if (i > 0) sb.append(',')
                        jsonString(sb, v.subdirs[i])
                    }
                    sb.append("]}")
                    out.write(sb.toString())
                }
                out.write("},\"movies\":[")
                first = true
                for (m in data.movies) {
                    sb.setLength(0)
                    if (!first) sb.append(',')
                    first = false
                    sb.append("{\"t\":")
                    jsonString(sb, m.title)
                    sb.append(",\"p\":")
                    jsonString(sb, m.relativePath)
                    sb.append(",\"z\":").append(m.sizeBytes).append(",\"u\":")
                    jsonString(sb, m.url)
                    sb.append(",\"w\":").append(m.width).append(",\"h\":").append(m.height).append(",\"e\":")
                    jsonString(sb, m.extension)
                    sb.append('}')
                    out.write(sb.toString())
                }
                sb.setLength(0)
                sb.append("],\"complete\":").append(data.complete).append(",\"folders\":[")
                for (i in data.folders.indices) {
                    if (i > 0) sb.append(',')
                    jsonString(sb, data.folders[i])
                }
                sb.append("],\"auth\":").append(data.authMode).append('}')
                out.write(sb.toString())
            }
            Log.i("ScanCache", "сохранён кэш: ${scanFile.length() / 1024} КБ за ${System.currentTimeMillis() - t0} мс")
        } catch (e: Exception) {
            Log.w("ScanCache", "save failed: ${e.message}")
        }
    }

    /** Добавляет в [sb] строку JSON в кавычках; экранируются только кавычка, обратная косая и управляющие символы. */
    private fun jsonString(sb: StringBuilder, s: String) {
        sb.append('"')
        var start = 0
        for (i in s.indices) {
            val c = s[i]
            if (c == '"' || c == '\\' || c < ' ') {
                sb.append(s, start, i)
                when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> sb.append("\\u").append(String.format("%04x", c.code))
                }
                start = i + 1
            }
        }
        sb.append(s, start, s.length)
        sb.append('"')
    }

    fun loadMeta(): Map<String, VideoMeta> = try {
        if (!metaFile.exists()) emptyMap() else {
            val o = JSONObject(metaFile.readText())
            val map = HashMap<String, VideoMeta>()
            for (k in o.keys()) {
                val a = o.getJSONArray(k)
                map[k] = VideoMeta(a.getInt(0), a.getInt(1), a.getLong(2))
            }
            map
        }
    } catch (e: Exception) {
        emptyMap()
    }

    /** Удаляет сохранённый кэш сканирования: следующее сканирование начнётся заново. */
    fun clear() = synchronized(FILE_LOCK) {
        try {
            // Отменяем ожидающие записи и закрываем дорогу уже взятым в работу снимкам: после сброса старые данные не воскреснут
            state.pending.set(null)
            state.written = state.seq.incrementAndGet()
            File(scanFile.parentFile, scanFile.name + ".tmp").delete()
            scanFile.delete()
        } catch (e: Exception) {
            Log.w("ScanCache", "clear failed: ${e.message}")
        }
    }

    fun saveMeta(meta: Map<String, VideoMeta>) {
        try {
            writeAtomic(metaFile) { out ->
                val w = JsonWriter(out)
                w.beginObject()
                for ((k, v) in meta) {
                    w.name(k).beginArray()
                        .value(v.width.toLong()).value(v.height.toLong()).value(v.durationMs)
                        .endArray()
                }
                w.endObject()
                w.flush()
            }
        } catch (e: Exception) {
            Log.w("ScanCache", "saveMeta failed: ${e.message}")
        }
    }

    /** Пишет в .tmp-файл (крупный буфер: меньше системных вызовов) и атомарно заменяет им основной файл. */
    private fun writeAtomic(file: File, block: (java.io.Writer) -> Unit) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            java.io.BufferedWriter(OutputStreamWriter(FileOutputStream(tmp), Charsets.UTF_8), 256 * 1024).use { out ->
                block(out)
            }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    companion object {
        /** Запись и удаление файлов кэша идут по одному: сохранение отменённого обхода не должно портить свежее. */
        private val FILE_LOCK = Any()
        private val states = java.util.concurrent.ConcurrentHashMap<String, FileState>()
        // 3 — кэш с двухэтапным обходом: родительские папки сохраняются только после дочерних
        private const val CACHE_VERSION = 3
    }
}
