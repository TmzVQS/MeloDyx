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

/** Tri des albums de la bibliothèque. */
enum class AlbumSort { TITLE, ARTIST, YEAR, DATE_ADDED }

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

    /** Nombre de téléchargements menés en même temps. */
    private val _parallel = MutableStateFlow(sp.getInt(KEY_PARALLEL, 3).coerceIn(1, MAX_PARALLEL))
    val parallelDownloads: StateFlow<Int> = _parallel.asStateFlow()
    fun setParallelDownloads(n: Int) { val v = n.coerceIn(1, MAX_PARALLEL); sp.edit { putInt(KEY_PARALLEL, v) }; _parallel.value = v }

    /** Enchaîner des recommandations quand la file d'attente se termine. */
    private val _autoplay = MutableStateFlow(sp.getBoolean(KEY_AUTOPLAY, true))
    val autoplay: StateFlow<Boolean> = _autoplay.asStateFlow()
    fun setAutoplay(on: Boolean) { sp.edit { putBoolean(KEY_AUTOPLAY, on) }; _autoplay.value = on }

    private val _albumSort = MutableStateFlow(readEnum(KEY_ALBUM_SORT, AlbumSort.TITLE))
    val albumSort: StateFlow<AlbumSort> = _albumSort.asStateFlow()
    fun setAlbumSort(s: AlbumSort) { sp.edit { putString(KEY_ALBUM_SORT, s.name) }; _albumSort.value = s }

    /** Égaliseur de volume : tous les morceaux au même niveau sonore. */
    private val _normalize = MutableStateFlow(sp.getBoolean(KEY_NORMALIZE, true))
    val normalizeVolume: StateFlow<Boolean> = _normalize.asStateFlow()
    fun setNormalizeVolume(on: Boolean) { sp.edit { putBoolean(KEY_NORMALIZE, on) }; _normalize.value = on }

    /**
     * Éléments épinglés en haut de la bibliothèque, dans l'ordre :
     * « pl:<id> » (playlist), « al:<clé> » (album), « ar:<nom> » (artiste).
     */
    private val _pins = MutableStateFlow(readPins())
    val pins: StateFlow<List<String>> = _pins.asStateFlow()
    fun togglePin(key: String) = setPins(if (key in _pins.value) _pins.value - key else listOf(key) + _pins.value)
    fun setPins(list: List<String>) {
        val clean = list.distinct()
        sp.edit { putString(KEY_PINS, org.json.JSONArray(clean).toString()) }
        _pins.value = clean
    }
    private fun readPins(): List<String> = runCatching {
        val a = org.json.JSONArray(sp.getString(KEY_PINS, "[]"))
        (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())

    /** Réglages à sauvegarder (pas les états techniques). */
    fun exportJson(): org.json.JSONObject = org.json.JSONObject().apply {
        put("format", _format.value.name); put("theme", _theme.value.name); put("searchMode", _mode.value.name)
        put("sort", _sort.value.name); put("albumSort", _albumSort.value.name); put("crossfade", _crossfade.value)
        put("parallel", _parallel.value)
        put("autoplay", _autoplay.value); put("lyrics", _lyrics.value); put("normalize", _normalize.value)
        put("autoEngine", _autoUpdate.value); put("autoApp", _autoCheckApp.value)
        put("pins", org.json.JSONArray(_pins.value))
    }

    fun importJson(o: org.json.JSONObject) {
        fun <E : Enum<E>> enumOf(values: Array<E>, name: String) = values.firstOrNull { it.name == name }
        enumOf(AudioFormat.entries.toTypedArray(), o.optString("format"))?.let(::setFormat)
        enumOf(ThemeMode.entries.toTypedArray(), o.optString("theme"))?.let(::setTheme)
        enumOf(SearchMode.entries.toTypedArray(), o.optString("searchMode"))?.let(::setSearchMode)
        enumOf(LibrarySort.entries.toTypedArray(), o.optString("sort"))?.let(::setLibrarySort)
        enumOf(AlbumSort.entries.toTypedArray(), o.optString("albumSort"))?.let(::setAlbumSort)
        if (o.has("crossfade")) setCrossfadeSec(o.optInt("crossfade").coerceIn(0, 12))
        if (o.has("parallel")) setParallelDownloads(o.optInt("parallel"))
        if (o.has("autoplay")) setAutoplay(o.optBoolean("autoplay"))
        if (o.has("lyrics")) setLyricsEnabled(o.optBoolean("lyrics"))
        if (o.has("normalize")) setNormalizeVolume(o.optBoolean("normalize"))
        if (o.has("autoEngine")) setAutoUpdateEngine(o.optBoolean("autoEngine"))
        if (o.has("autoApp")) setAutoCheckAppUpdates(o.optBoolean("autoApp"))
        o.optJSONArray("pins")?.let { a -> setPins((0 until a.length()).map { a.getString(it) }) }
    }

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
        const val KEY_PARALLEL = "parallel_downloads"
        const val MAX_PARALLEL = 6
        const val KEY_AUTOPLAY = "autoplay"
        const val KEY_ALBUM_SORT = "album_sort"
        const val KEY_NORMALIZE = "normalize_volume"
        const val KEY_PINS = "pins"
    }
}
