package com.example.myfistapp

import android.util.Log
import jcifs.CIFSContext
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Минимальный HTTP-сервер на 127.0.0.1, отдающий один файл из SMB-папки (через jcifs) с поддержкой Range.
 * Нужен для libVLC: его собственный SMB-клиент не открыл файл, а обычный HTTP он читает надёжно.
 * Соединение с SMB открывается один раз и переиспользуется всеми запросами (VLC при старте и перемотке
 * делает несколько запросов, и каждый новый SMB-handshake стоил бы сотен миллисекунд).
 */
class LocalSmbHttpServer(
    private val smbUrl: String,
    private val settings: ShareSettings,
    private val fileName: String,
    private val contentType: String
) : Closeable {
    private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
    private val sockets = CopyOnWriteArrayList<Socket>()

    @Volatile
    private var running = true

    @Volatile
    var requests = 0L
        private set

    @Volatile
    var bytesServed = 0L
        private set

    /** Для диагностики: код последнего HTTP-ответа и последняя ошибка SMB. */
    @Volatile
    var lastStatus: Int = 0
        private set

    @Volatile
    var lastError: String? = null
        private set

    val port: Int get() = server.localPort

    val url: String
        get() = "http://127.0.0.1:$port/" + URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")

    // Общее SMB-соединение
    private val smbLock = Any()
    private var ctx: CIFSContext? = null
    private var raf: SmbRandomAccessFile? = null
    private var totalSize = 0L

    init {
        thread(name = "smb-http-accept", isDaemon = true) {
            while (running) {
                try {
                    val s = server.accept()
                    sockets.add(s)
                    thread(name = "smb-http-conn", isDaemon = true) { handle(s) }
                } catch (e: Exception) {
                    if (running) Log.w("LocalSmbHttp", "accept failed: ${e.message}")
                }
            }
        }
    }

    private fun ensureOpen(): Boolean = synchronized(smbLock) {
        if (raf != null) return true
        try {
            val c = MovieScanner.credentials(settings)
            val f = SmbFile(smbUrl, c)
            totalSize = f.length()
            raf = SmbRandomAccessFile(f, "r")
            ctx = c
            true
        } catch (t: Throwable) {
            lastError = "${t.javaClass.simpleName}: ${t.message}"
            Log.e("LocalSmbHttp", "SMB open failed", t)
            false
        }
    }

    private fun reopen() = synchronized(smbLock) {
        runCatching { raf?.close() }
        raf = null
        runCatching { ctx?.close() }
        ctx = null
        ensureOpen()
    }

    /** Читает кусок; при сбое SMB переоткрывает соединение и повторяет, чтобы не оставлять дыр в потоке. */
    private fun readChunk(position: Long, buf: ByteArray, len: Int): Int {
        repeat(4) { attempt ->
            val n = synchronized(smbLock) {
                val r = raf
                if (r == null) -1 else try {
                    r.seek(position)
                    r.read(buf, 0, len)
                } catch (t: Throwable) {
                    lastError = "${t.javaClass.simpleName}: ${t.message}"
                    Log.w("LocalSmbHttp", "read failed at $position (attempt ${attempt + 1}): ${t.message}")
                    -1
                }
            }
            if (n > 0) return n
            if (attempt < 3) {
                Thread.sleep(200L * (attempt + 1))
                reopen()
            }
        }
        return -1
    }

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout = 15000
            val input = BufferedInputStream(socket.getInputStream())
            val out = BufferedOutputStream(socket.getOutputStream())

            val requestLine = readLine(input) ?: return
            val method = requestLine.split(" ").firstOrNull() ?: return
            var rangeHeader: String? = null
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = line.substringAfter(':').trim()
                }
            }
            requests++

            if (!ensureOpen()) {
                lastStatus = 503
                out.write("HTTP/1.1 503 Service Unavailable\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                return
            }
            val total = totalSize
            var start = 0L
            var end = total - 1
            var partial = false

            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
                val a = spec.substringBefore('-').trim()
                val b = spec.substringAfter('-').trim()
                if (a.isEmpty()) {
                    // суффиксный диапазон: bytes=-N (последние N байт)
                    val n = b.toLongOrNull() ?: 0L
                    start = maxOf(0L, total - n)
                    end = total - 1
                } else {
                    start = a.toLongOrNull() ?: 0L
                    if (b.isNotEmpty()) end = minOf(b.toLongOrNull() ?: (total - 1), total - 1)
                }
                if (start > end || start >= total) {
                    lastStatus = 416
                    out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }
                partial = true
            }
            lastStatus = if (partial) 206 else 200

            val len = end - start + 1
            val headers = buildString {
                append("HTTP/1.1 ${if (partial) "206 Partial Content" else "200 OK"}\r\n")
                append("Content-Type: $contentType\r\n")
                append("Accept-Ranges: bytes\r\n")
                if (partial) append("Content-Range: bytes $start-$end/$total\r\n")
                append("Content-Length: $len\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(headers.toByteArray())
            out.flush()
            if (method.equals("HEAD", ignoreCase = true)) return

            // Упреждающее чтение: отдельный поток читает SMB заранее (до ~6 МБ), пока предыдущие куски уходят в VLC,
            // поэтому задержки сети не превращаются в паузы видео.
            val queue = java.util.concurrent.ArrayBlockingQueue<ByteArray>(24)
            val endMarker = ByteArray(0)
            val consumerDoneFlag = java.util.concurrent.atomic.AtomicBoolean(false)
            val producer = thread(name = "smb-http-read", isDaemon = true) {
                val buf = ByteArray(256 * 1024)
                var pos = start
                var remaining = len
                try {
                    while (remaining > 0 && running && !consumerDoneFlag.get()) {
                        val n = readChunk(pos, buf, minOf(buf.size.toLong(), remaining).toInt())
                        if (n <= 0) break
                        val chunk = buf.copyOf(n)
                        while (!consumerDoneFlag.get() && running && !queue.offer(chunk, 200, java.util.concurrent.TimeUnit.MILLISECONDS)) { /* ждём место */ }
                        pos += n
                        remaining -= n
                    }
                } finally {
                    while (!consumerDoneFlag.get() && running && !queue.offer(endMarker, 200, java.util.concurrent.TimeUnit.MILLISECONDS)) { }
                }
            }
            try {
                while (running) {
                    val chunk = queue.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                    if (chunk.isEmpty()) break
                    out.write(chunk)
                    bytesServed += chunk.size
                }
                out.flush()
            } finally {
                consumerDoneFlag.set(true)
                // Поток чтения не прерываем (interrupt): прерывание посреди чтения jcifs портит общее SMB-соединение.
                // Он сам завершится по флагу после текущего куска.
            }
        } catch (_: Exception) {
            // клиент закрыл соединение или SMB-ошибка — соединение просто закрываем
        } finally {
            sockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length < 8192) sb.append(c.toChar())
        }
    }

    /**
     * Мгновенно обрывает раздачу: закрывает сокеты, не трогая SMB (без блокировок). Так VLC, ждущий данные
     * или не читающий сокет, получает ошибку/конец потока и может завершить остановку, а поток моста,
     * застрявший в записи в сокет (таймаута на запись нет), освобождается.
     */
    fun abort() {
        running = false
        runCatching { server.close() }
        sockets.forEach { runCatching { it.close() } }
    }

    override fun close() {
        running = false
        runCatching { server.close() }
        sockets.forEach { runCatching { it.close() } }
        sockets.clear()
        synchronized(smbLock) {
            runCatching { raf?.close() }
            raf = null
            runCatching { ctx?.close() }
            ctx = null
        }
    }
}
