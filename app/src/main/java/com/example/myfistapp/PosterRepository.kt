package com.example.myfistapp

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

/** Название и год, извлечённые из имени файла вроде `The.Matrix.1999.1080p.BluRay.x264`. */
data class ParsedTitle(val query: String, val year: Int?)

object TitleParser {
    private val YEAR = Regex("""[(\[]?\b(?:19|20)\d{2}\b[)\]]?""")
    private val JUNK = Regex(
        """(?i)\b(2160p|1080p|1080i|720p|480p|4k|uhd|bluray|blu-ray|brrip|bdrip|bdremux|remux|web-?dl|webrip|hdtv|hdrip|dvdrip|x264|x265|hevc|h264|h265|avc)\b"""
    )

    private val EPISODE = Regex("""(?i)\bs\d{1,3}[ ._-]?e\d{1,3}\b""")
    private val SEASON_DIR = Regex("""(?i)^(сезон|season|series|s)\s*\d+.*$""")
    private val SPACES = Regex("\\s+")
    private val NUMBER_PREFIX = Regex("""^[A-Za-z]\d{2,4}\s+""")
    private val BRACKETS = Regex("""\[[^\]]*]""")
    private val TRAILING_OPEN = Regex("""[(\[]\s*$""")

    fun isEpisode(title: String) = EPISODE.containsMatchIn(title)

    /** Из `Сериал (Name)/Сезон 1/file.mkv` возвращает `Сериал (Name)`; null, если файл лежит в корне. */
    fun seriesFolder(relativePath: String): String? =
        relativePath.replace('\\', '/').split('/').dropLast(1)
            .filter { it.isNotBlank() && !SEASON_DIR.matches(it.trim()) }
            .lastOrNull()

    fun parse(title: String): ParsedTitle {
        val cleaned = title.replace('.', ' ').replace('_', ' ').replace(SPACES, " ").trim()
            .replace(NUMBER_PREFIX, "") // префикс нумерации вроде «c001 »
        val yearMatch = YEAR.findAll(cleaned).firstOrNull { it.range.first > 0 }
        val junkMatch = JUNK.find(cleaned)
        val episodeMatch = EPISODE.find(cleaned)
        val cut = listOfNotNull(yearMatch?.range?.first, junkMatch?.range?.first, episodeMatch?.range?.first)
            .minOrNull() ?: cleaned.length
        val query = cleaned.substring(0, cut)
            .replace(BRACKETS, " ")
            .replace(TRAILING_OPEN, "")
            .replace(SPACES, " ")
            .trim(' ', '-', '(', '[')
        val year = yearMatch?.value?.filter { it.isDigit() }?.toIntOrNull()
        return ParsedTitle(query.ifBlank { cleaned }, year)
    }
}

data class PosterLookup(val url: String?, val note: String, val rating: Double? = null)

private data class PosterHit(val url: String, val rating: Double?)

class PosterRepository(context: Context) {
    private val cache = context.getSharedPreferences("poster_cache", Context.MODE_PRIVATE)
    private val PAREN_QUERY = Regex("""^(.+?)\s*\((.+)\)$""")

    /**
     * Ищет постер; `note` — человекочитаемый итог для отладки. Найденное кэшируется на диске.
     * Для серий (в имени файла есть SxxExx) название берётся из папки сериала, поиск идёт по сериалам.
     */
    suspend fun find(title: String, relativePath: String, tmdbKey: String): PosterLookup = withContext(Dispatchers.IO) {
        val isEpisode = TitleParser.isEpisode(title)
        val folder = if (isEpisode) TitleParser.seriesFolder(relativePath) else null
        val parsed = TitleParser.parse(folder ?: title)
        if (parsed.query.isBlank()) return@withContext PosterLookup(null, "пустое название")

        val source = if (tmdbKey.isBlank()) "itunes" else "tmdb"
        val kind = if (isEpisode) "tv" else "movie"
        // v2: в значении кэша теперь «url<TAB>рейтинг»
        val cacheKey = "v2|$source|$kind|${parsed.query.lowercase()}|${parsed.year ?: ""}"
        cache.getString(cacheKey, null)?.let {
            val parts = it.split('\t')
            return@withContext PosterLookup(parts[0], "$source (кэш)", parts.getOrNull(1)?.toDoubleOrNull())
        }

        // «Американка (American Woman)» → пробуем всю строку, затем текст в скобках и до скобок
        val queries = buildList {
            add(parsed.query)
            PAREN_QUERY.find(parsed.query)?.let {
                add(it.groupValues[2].trim())
                add(it.groupValues[1].trim())
            }
        }.distinct()

        var error: String? = null
        for (q in queries) {
            try {
                val p = ParsedTitle(q, parsed.year)
                val hit = if (source == "tmdb") searchTmdb(p, tmdbKey.trim(), isEpisode)
                else searchItunes(p)?.let { PosterHit(it, null) }
                if (hit != null) {
                    cache.edit { putString(cacheKey, hit.url + "\t" + (hit.rating ?: "")) }
                    return@withContext PosterLookup(hit.url, "$source/$kind: «$q»", hit.rating)
                }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
        }
        val tried = queries.joinToString(" | ") { "«$it»" }
        PosterLookup(null, if (error != null) "$source: ошибка $error (искали $tried)" else "$source: не найдено (искали $tried)")
    }

    private fun searchTmdb(p: ParsedTitle, key: String, tv: Boolean): PosterHit? {
        val q = URLEncoder.encode(p.query, "UTF-8")
        val isBearer = key.length > 40 // v4-токен (JWT) вместо ключа v3
        var endpoint = "https://api.themoviedb.org/3/search/${if (tv) "tv" else "movie"}?query=$q&language=ru-RU&include_adult=false"
        if (p.year != null) endpoint += "&${if (tv) "first_air_date_year" else "year"}=${p.year}"
        if (!isBearer) endpoint += "&api_key=$key"
        val json = httpGet(endpoint, if (isBearer) "Bearer $key" else null)
        val results = JSONObject(json).optJSONArray("results") ?: return null
        for (i in 0 until results.length()) {
            val item = results.getJSONObject(i)
            val path = item.optString("poster_path", "")
            if (path.isNotBlank() && path != "null") {
                // Рейтинг без голосов (0.0) не показываем
                val rating = item.optDouble("vote_average", 0.0).takeIf { item.optInt("vote_count", 0) > 0 && it > 0 }
                return PosterHit("https://image.tmdb.org/t/p/w342$path", rating)
            }
        }
        return null
    }

    private fun searchItunes(p: ParsedTitle): String? {
        val term = URLEncoder.encode(p.query, "UTF-8")
        val json = httpGet("https://itunes.apple.com/search?term=$term&media=movie&entity=movie&limit=5", null)
        val results = JSONObject(json).optJSONArray("results") ?: return null
        for (i in 0 until results.length()) {
            val item = results.getJSONObject(i)
            val art = item.optString("artworkUrl100", "")
            if (art.isBlank()) continue
            if (p.year != null && !item.optString("releaseDate", "").startsWith(p.year.toString())) continue
            return art.replace("100x100bb", "400x400bb")
        }
        return null
    }

    private fun httpGet(url: String, authorization: String?): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .apply { if (authorization != null) header("Authorization", authorization) }
            .build()
        Net.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            return response.body?.string().orEmpty()
        }
    }
}
