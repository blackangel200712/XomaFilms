package com.example.myfistapp

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Данные о доступном обновлении из GitHub Releases. */
data class UpdateInfo(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long
)

sealed interface UpdateCheckResult {
    /** Установлена последняя версия. */
    data class UpToDate(val currentVersion: String) : UpdateCheckResult

    /** В GitHub есть более новая версия с APK. */
    data class Available(val info: UpdateInfo) : UpdateCheckResult
}

/**
 * Проверка и установка обновлений из GitHub Releases репозитория приложения.
 * Релизный APK подписан тем же ключом, что и установленный, поэтому система
 * обновит приложение поверх без удаления данных.
 */
object UpdateChecker {
    private const val REPO = "blackangel200712/XomaFilms"
    const val RELEASES_API = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES_PAGE = "https://github.com/$REPO/releases/latest"
    private const val APK_MIME = "application/vnd.android.package-archive"

    /** Сравнивает версии вида "1.2.13" (возможно с префиксом v или суффиксом -beta): >0, если [a] новее [b]. */
    fun compareVersions(a: String, b: String): Int {
        val pa = parseVersion(a)
        val pb = parseVersion(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    fun isNewerVersion(latest: String, current: String): Boolean =
        compareVersions(latest.trim(), current.trim()) > 0

    private fun parseVersion(v: String): List<Int> =
        v.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .split('.')
            .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }

    /**
     * Разбирает JSON последнего релиза GitHub API.
     * Возвращает null, если в релизе та же или более старая версия, чем [currentVersion].
     * Бросает [IOException], если версия новее, но APK-файла в релизе нет.
     */
    fun parseLatestRelease(json: String, currentVersion: String): UpdateInfo? {
        val root = JSONObject(json)
        val tag = root.optString("tag_name").trim().removePrefix("v").removePrefix("V")
        if (tag.isEmpty() || !isNewerVersion(tag, currentVersion)) return null
        val assets = root.optJSONArray("assets")
        var apkUrl: String? = null
        var apkSize = 0L
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = asset.optString("browser_download_url")
                    apkSize = asset.optLong("size")
                    break
                }
            }
        }
        if (apkUrl.isNullOrBlank()) {
            throw IOException("В релизе $tag нет APK-файла")
        }
        return UpdateInfo(
            version = tag,
            notes = root.optString("body").trim(),
            apkUrl = apkUrl,
            apkSize = apkSize
        )
    }

    /** Запрашивает последний релиз на GitHub. Бросает исключение при сетевой ошибке или ошибке API. */
    fun checkForUpdate(currentVersion: String): UpdateCheckResult {
        val request = Request.Builder()
            .url(RELEASES_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "XomaFilms/$currentVersion")
            .build()
        Net.client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                val hint = if (resp.code == 403 || resp.code == 429) " (превышен лимит запросов GitHub)" else ""
                throw IOException("GitHub ответил кодом ${resp.code}$hint")
            }
            val body = resp.body?.string() ?: throw IOException("Пустой ответ GitHub")
            val info = parseLatestRelease(body, currentVersion)
            return if (info == null) UpdateCheckResult.UpToDate(currentVersion)
            else UpdateCheckResult.Available(info)
        }
    }

    /**
     * Скачивает APK обновления в [dest] (сначала во временный .part, затем переименовывает).
     * [onProgress] вызывается по мере загрузки (скачано байт, всего байт; 0 — если размер неизвестен).
     */
    fun downloadApk(
        url: String,
        dest: File,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): File {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        if (tmp.exists()) tmp.delete()
        val request = Request.Builder().url(url).header("User-Agent", "XomaFilms").build()
        Net.downloadClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Не удалось скачать обновление (код ${resp.code})")
            val body = resp.body ?: throw IOException("Пустой ответ при загрузке обновления")
            val total = body.contentLength().takeIf { it > 0 } ?: 0L
            var downloaded = 0L
            var lastReport = -1L
            tmp.outputStream().use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    onProgress(0L, total)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        if (downloaded - lastReport >= 512 * 1024 || (total > 0 && downloaded >= total)) {
                            lastReport = downloaded
                            onProgress(downloaded, total)
                        }
                    }
                }
            }
            if (downloaded == 0L) {
                tmp.delete()
                throw IOException("Файл обновления пуст")
            }
            if (total in 1 until downloaded) {
                tmp.delete()
                throw IOException("Загрузка прервана: получено $downloaded из $total байт")
            }
        }
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        onProgress(dest.length(), dest.length())
        return dest
    }

    /** Файл, куда скачивается APK обновления (в кэше приложения, доступен через FileProvider). */
    fun apkFile(context: Context, version: String): File =
        File(File(context.cacheDir, "updates"), "XomaFilms-$version.apk")

    /** Разрешена ли установка приложений из этого приложения (Android 8+). */
    fun canInstallPackages(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    /** Экран системных настроек «Установка неизвестных приложений» для нашего приложения. */
    fun unknownSourcesSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    /** Открывает системный установщик пакетов для скачанного APK. */
    fun installApk(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME)
            clipData = ClipData.newRawUri("apk", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
