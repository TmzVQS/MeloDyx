package app.melo.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Format des fichiers enregistrés.
 *
 * OPUS et M4A reprennent le flux d'origine de YouTube sans réencodage
 * (aucune perte). MP3 implique une conversion : utile seulement pour les
 * appareils qui ne lisent rien d'autre.
 */
enum class AudioFormat(
    val ytdlpSelector: String,
    val ytdlpAudioFormat: String,
    /** Extension produite par yt-dlp. */
    val extension: String,
    val mimeType: String,
    /** Autres extensions reconnues comme ce format. */
    val aliases: Set<String> = emptySet(),
) {
    OPUS("bestaudio[acodec=opus]/bestaudio", "opus", "opus", "audio/ogg", setOf("ogg")),
    M4A("bestaudio[ext=m4a]/bestaudio", "m4a", "m4a", "audio/mp4"),
    MP3("bestaudio/best", "mp3", "mp3", "audio/mpeg");

    /**
     * Extension du fichier rangé dans la bibliothèque. Avant Android 10, l'indexeur
     * ne connaît pas « .opus » : on enregistre alors le même flux en « .ogg ».
     */
    val storedExtension: String
        get() = if (this == OPUS && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) "ogg" else extension

    fun matches(ext: String) = ext == extension || ext in aliases
}

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Tri des morceaux de la bibliothèque. */
enum class LibrarySort { DATE_ADDED, TITLE, ARTIST }

/** Réglages, tous stockés localement sur l'appareil. */
class Prefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("melo", Context.MODE_PRIVATE)

    private inline fun <reified E : Enum<E>> readEnum(key: String, default: E): E =
        runCatching { enumValueOf<E>(sp.getString(key, null)!!) }.getOrDefault(default)

    private val _format = MutableStateFlow(readEnum(KEY_FORMAT, AudioFormat.OPUS))
    val format: StateFlow<AudioFormat> = _format.asStateFlow()

    private val _theme = MutableStateFlow(readEnum(KEY_THEME, ThemeMode.SYSTEM))
    val theme: StateFlow<ThemeMode> = _theme.asStateFlow()

    private val _autoUpdate = MutableStateFlow(sp.getBoolean(KEY_AUTO_UPDATE, true))
    val autoUpdateEngine: StateFlow<Boolean> = _autoUpdate.asStateFlow()

    private val _mode = MutableStateFlow(readEnum(KEY_MODE, SearchMode.MUSIC))
    val searchMode: StateFlow<SearchMode> = _mode.asStateFlow()

    private val _sort = MutableStateFlow(readEnum(KEY_SORT, LibrarySort.DATE_ADDED))
    val librarySort: StateFlow<LibrarySort> = _sort.asStateFlow()
    fun setLibrarySort(s: LibrarySort) { sp.edit { putString(KEY_SORT, s.name) }; _sort.value = s }

    /** Durée du fondu enchaîné en secondes (0 = désactivé). */
    private val _crossfade = MutableStateFlow(sp.getInt(KEY_CROSSFADE, 0))
    val crossfadeSec: StateFlow<Int> = _crossfade.asStateFlow()
    fun setCrossfadeSec(s: Int) { sp.edit { putInt(KEY_CROSSFADE, s) }; _crossfade.value = s }

    /** Enchaîner des recommandations quand la file d'attente se termine. */
    private val _autoplay = MutableStateFlow(sp.getBoolean(KEY_AUTOPLAY, true))
    val autoplay: StateFlow<Boolean> = _autoplay.asStateFlow()
    fun setAutoplay(on: Boolean) { sp.edit { putBoolean(KEY_AUTOPLAY, on) }; _autoplay.value = on }

    private val _lyrics = MutableStateFlow(sp.getBoolean(KEY_LYRICS, true))
    val lyricsEnabled: StateFlow<Boolean> = _lyrics.asStateFlow()
    fun setLyricsEnabled(on: Boolean) { sp.edit { putBoolean(KEY_LYRICS, on) }; _lyrics.value = on }

    private val _autoCheckApp = MutableStateFlow(sp.getBoolean(KEY_AUTO_APP, true))
    val autoCheckAppUpdates: StateFlow<Boolean> = _autoCheckApp.asStateFlow()
    fun setAutoCheckAppUpdates(on: Boolean) { sp.edit { putBoolean(KEY_AUTO_APP, on) }; _autoCheckApp.value = on }

    var lastEngineUpdateCheck: Long
        get() = sp.getLong(KEY_LAST_UPDATE, 0L)
        set(value) = sp.edit { putLong(KEY_LAST_UPDATE, value) }

    var askedPermissions: Boolean
        get() = sp.getBoolean(KEY_ASKED_PERM, false)
        set(value) = sp.edit { putBoolean(KEY_ASKED_PERM, value) }

    fun setFormat(f: AudioFormat) { sp.edit { putString(KEY_FORMAT, f.name) }; _format.value = f }
    fun setTheme(t: ThemeMode) { sp.edit { putString(KEY_THEME, t.name) }; _theme.value = t }
    fun setAutoUpdateEngine(on: Boolean) { sp.edit { putBoolean(KEY_AUTO_UPDATE, on) }; _autoUpdate.value = on }
    fun setSearchMode(m: SearchMode) { sp.edit { putString(KEY_MODE, m.name) }; _mode.value = m }

    private companion object {
        const val KEY_FORMAT = "audio_format"
        const val KEY_THEME = "theme"
        const val KEY_AUTO_UPDATE = "auto_update_engine"
        const val KEY_MODE = "search_mode"
        const val KEY_LAST_UPDATE = "last_engine_update_check"
        const val KEY_ASKED_PERM = "asked_permissions"
        const val KEY_AUTO_APP = "auto_check_app_updates"
        const val KEY_LYRICS = "lyrics_enabled"
        const val KEY_SORT = "library_sort"
        const val KEY_CROSSFADE = "crossfade_sec"
        const val KEY_AUTOPLAY = "autoplay"
    }
}
