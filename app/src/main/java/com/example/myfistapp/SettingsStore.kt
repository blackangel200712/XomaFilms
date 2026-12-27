package com.example.myfistapp

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** TMDB API-ключ по умолчанию; в настройках его можно заменить или очистить. */
const val DEFAULT_TMDB_KEY = "4063e287a14597fd3e954bf3fb1356af"

/** Идентификатор ресурса, созданного из настроек прежней (однересурсной) версии программы. */
const val LEGACY_PROFILE_ID = "default"

/** Один сетевой ресурс: имя для списка выбора и данные подключения. */
data class ShareProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val path: String,
    val username: String = "",
    val password: String = ""
)

/** Ресурсы, с которыми программа появляется после первой установки (если прежних настроек нет). */
private val DEFAULT_PROFILES = listOf(
    ShareProfile(id = "default-swap", name = "swap. sampo. ru", path = "\\\\swapfe01.sampo.ru\\swap"),
    ShareProfile(id = "default-citylink", name = "citylink", path = "\\\\10.0.11.1\\abc")
)

/** Имя ресурса по умолчанию — последняя часть пути: «Movies» для \\192.168.1.10\Movies и smb://nas/Movies. */
fun defaultProfileName(path: String): String =
    path.replace('\\', '/').split('/').lastOrNull { it.isNotBlank() && it != "smb:" } ?: path.trim()

/** Настройки текущего сеанса: данные активного ресурса плюс общие параметры программы. */
data class ShareSettings(
    val path: String = "",
    val username: String = "",
    val password: String = "",
    val tmdbKey: String = DEFAULT_TMDB_KEY,
    /** Показывать поверх видео служебные надписи: буферизацию, диагностику и ошибки. */
    val showOverlay: Boolean = false,
    /** Включать субтитры, если они есть: русские, а если русских нет — английские. */
    val showSubtitles: Boolean = false
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("share_settings", Context.MODE_PRIVATE)

    /** Список сетевых ресурсов. При первом запуске новой версии прежние настройки превращаются в один ресурс. */
    fun loadProfiles(): List<ShareProfile> {
        val raw = prefs.getString(KEY_PROFILES, null)
        if (raw == null) {
            val legacyPath = prefs.getString(KEY_PATH, "").orEmpty()
            val migrated = if (legacyPath.isBlank()) DEFAULT_PROFILES else listOf(
                ShareProfile(
                    id = LEGACY_PROFILE_ID,
                    name = defaultProfileName(legacyPath),
                    path = legacyPath,
                    username = prefs.getString(KEY_USER, "").orEmpty(),
                    password = prefs.getString(KEY_PASSWORD, "").orEmpty()
                )
            )
            saveProfiles(migrated)
            return migrated
        }
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) {
                val o = arr.getJSONObject(it)
                ShareProfile(
                    id = o.getString("id"),
                    name = o.optString("name"),
                    path = o.optString("path"),
                    username = o.optString("user"),
                    password = o.optString("pass")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveProfiles(profiles: List<ShareProfile>) = prefs.edit {
        val arr = JSONArray()
        for (p in profiles) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("path", p.path)
                    .put("user", p.username)
                    .put("pass", p.password)
            )
        }
        putString(KEY_PROFILES, arr.toString())
    }

    /** Настройки сеанса: данные выбранного ресурса (или пустые, если ресурс не выбран) и общие параметры. */
    fun loadSettings(profile: ShareProfile?) = ShareSettings(
        path = profile?.path.orEmpty(),
        username = profile?.username.orEmpty(),
        password = profile?.password.orEmpty(),
        // если пользователь ещё не сохранял ключ — берём ключ по умолчанию; сохранённое пустое значение остаётся пустым
        tmdbKey = if (prefs.contains(KEY_TMDB)) prefs.getString(KEY_TMDB, "").orEmpty() else DEFAULT_TMDB_KEY,
        showOverlay = prefs.getBoolean(KEY_OVERLAY, false),
        showSubtitles = prefs.getBoolean(KEY_SUBTITLES, false)
    )

    /** Сохраняет только общие параметры; данные ресурса хранятся в списке ресурсов. */
    fun saveGlobal(settings: ShareSettings) = prefs.edit {
        putString(KEY_TMDB, settings.tmdbKey)
        putBoolean(KEY_OVERLAY, settings.showOverlay)
        putBoolean(KEY_SUBTITLES, settings.showSubtitles)
    }

    /** Последнее место в списке выбранного ресурса: открытая папка и ключ первой видимой строки. */
    fun loadPosition(profileId: String): Triple<String, String?, Int> {
        val s = suffix(profileId)
        return Triple(
            prefs.getString("last_dir$s", "").orEmpty(),
            prefs.getString("last_key$s", null),
            prefs.getInt("last_offset$s", 0)
        )
    }

    fun savePosition(profileId: String, dir: String, key: String?, offset: Int) = prefs.edit {
        val s = suffix(profileId)
        putString("last_dir$s", dir)
        putString("last_key$s", key)
        putInt("last_offset$s", offset)
    }

    fun deletePosition(profileId: String) = prefs.edit {
        val s = suffix(profileId)
        remove("last_dir$s")
        remove("last_key$s")
        remove("last_offset$s")
    }

    // Для ресурса из прежней версии сохраняются прежние ключи, чтобы позиция не потерялась
    private fun suffix(profileId: String) = if (profileId == LEGACY_PROFILE_ID) "" else "_$profileId"

    private companion object {
        const val KEY_PROFILES = "profiles"
        const val KEY_PATH = "path"
        const val KEY_USER = "username"
        const val KEY_PASSWORD = "password"
        const val KEY_TMDB = "tmdb_key"
        const val KEY_OVERLAY = "show_overlay"
        const val KEY_SUBTITLES = "show_subtitles"
    }
}
