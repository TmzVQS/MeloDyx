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

    /** Onglet de la bibliothèque à l'ouverture : SONGS, ALBUMS, ARTISTS, PLAYLISTS, ou LAST (le dernier ouvert). */
    private val _libraryStartTab = MutableStateFlow(sp.getString(KEY_LIB_START, "SONGS") ?: "SONGS")
    val libraryStartTab: StateFlow<String> = _libraryStartTab.asStateFlow()
    fun setLibraryStartTab(v: String) { sp.edit { putString(KEY_LIB_START, v) }; _libraryStartTab.value = v }

    /** Dernier onglet ouvert dans la bibliothèque (pour « le dernier ouvert »). */
    var libraryLastTab: String
        get() = sp.getString(KEY_LIB_LAST, "SONGS") ?: "SONGS"
        set(value) = sp.edit { putString(KEY_LIB_LAST, value) }

    /** Télécharger seulement sur un réseau non facturé (Wi-Fi). */
    /** Albums et playlists en liste (une par ligne) plutôt qu'en grille de pochettes. */
    private val _coversAsList = MutableStateFlow(sp.getBoolean(KEY_COVERS_LIST, false))
    val coversAsList: StateFlow<Boolean> = _coversAsList.asStateFlow()
    fun setCoversAsList(on: Boolean) { sp.edit { putBoolean(KEY_COVERS_LIST, on) }; _coversAsList.value = on }

    private val _wifiOnly = MutableStateFlow(sp.getBoolean(KEY_WIFI_ONLY, false))
    val wifiOnly: StateFlow<Boolean> = _wifiOnly.asStateFlow()
    fun setWifiOnly(on: Boolean) { sp.edit { putBoolean(KEY_WIFI_ONLY, on) }; _wifiOnly.value = on }

    /** File de téléchargements mise en pause (gardé après une fermeture de l'appli). */
    private val _downloadsPaused = MutableStateFlow(sp.getBoolean(KEY_DL_PAUSED, false))
    val downloadsPaused: StateFlow<Boolean> = _downloadsPaused.asStateFlow()
    fun setDownloadsPaused(on: Boolean) { sp.edit { putBoolean(KEY_DL_PAUSED, on) }; _downloadsPaused.value = on }

    /**
     * Téléchargements mis en pause par MéloDyx le temps d'installer une mise à jour
     * (pas par l'utilisateur) : ils reprennent au redémarrage ou si l'installation échoue.
     */
    val pausedForUpdate: Boolean get() = sp.getBoolean(KEY_DL_PAUSED_UPDATE, false)
    fun pauseDownloadsForUpdate() {
        if (_downloadsPaused.value) return // déjà en pause par l'utilisateur : on n'y touche pas
        sp.edit(commit = true) { putBoolean(KEY_DL_PAUSED_UPDATE, true); putBoolean(KEY_DL_PAUSED, true) }
        _downloadsPaused.value = true
    }
    fun resumeDownloadsAfterUpdate() {
        if (!pausedForUpdate) return
        sp.edit(commit = true) { putBoolean(KEY_DL_PAUSED_UPDATE, false); putBoolean(KEY_DL_PAUSED, false) }
        _downloadsPaused.value = false
    }

    /** Blocage « robot » de YouTube : heure de reprise automatique (0 = aucun) et niveau d'attente atteint. */
    var botBlockUntil: Long
        get() = sp.getLong(KEY_BOT_UNTIL, 0L)
        set(value) = sp.edit { putLong(KEY_BOT_UNTIL, value) }
    var botBackoffLevel: Int
        get() = sp.getInt(KEY_BOT_LEVEL, 0)
        set(value) = sp.edit { putInt(KEY_BOT_LEVEL, value) }

    /** Couleurs tirées du fond d'écran (Android 12 et plus). */
    private val _dynamicColor = MutableStateFlow(sp.getBoolean(KEY_DYNAMIC_COLOR, false))
    val dynamicColor: StateFlow<Boolean> = _dynamicColor.asStateFlow()
    fun setDynamicColor(on: Boolean) { sp.edit { putBoolean(KEY_DYNAMIC_COLOR, on) }; _dynamicColor.value = on }

    // ---- Égaliseur intégré

    private val _eqEnabled = MutableStateFlow(sp.getBoolean(KEY_EQ_ON, false))
    val eqEnabled: StateFlow<Boolean> = _eqEnabled.asStateFlow()
    fun setEqEnabled(on: Boolean) { sp.edit { putBoolean(KEY_EQ_ON, on) }; _eqEnabled.value = on }

    /** Préréglage choisi (nom d'un [app.melo.player.EqPreset]) ou « CUSTOM ». */
    private val _eqPreset = MutableStateFlow(sp.getString(KEY_EQ_PRESET, "FLAT") ?: "FLAT")
    val eqPreset: StateFlow<String> = _eqPreset.asStateFlow()
    fun setEqPreset(name: String) { sp.edit { putString(KEY_EQ_PRESET, name) }; _eqPreset.value = name }

    /** Réglage personnalisé : gain de chaque bande en millibels. */
    private val _eqCustom = MutableStateFlow(readIntList(KEY_EQ_CUSTOM))
    val eqCustom: StateFlow<List<Int>> = _eqCustom.asStateFlow()
    fun setEqCustom(levels: List<Int>) {
        sp.edit { putString(KEY_EQ_CUSTOM, org.json.JSONArray(levels).toString()) }
        _eqCustom.value = levels
    }

    /** Renfort des basses, 0 à 1000. */
    private val _bassBoost = MutableStateFlow(sp.getInt(KEY_BASS, 0).coerceIn(0, 1000))
    val bassBoost: StateFlow<Int> = _bassBoost.asStateFlow()
    fun setBassBoost(v: Int) { val c = v.coerceIn(0, 1000); sp.edit { putInt(KEY_BASS, c) }; _bassBoost.value = c }

    private fun readIntList(key: String): List<Int> = runCatching {
        val a = org.json.JSONArray(sp.getString(key, "[]"))
        (0 until a.length()).map { a.getInt(it) }
    }.getOrDefault(emptyList())

    // ---- Sauvegarde automatique

    /** Dossier choisi pour la sauvegarde automatique (null = désactivée). */
    private val _autoBackupDir = MutableStateFlow(sp.getString(KEY_BACKUP_DIR, null))
    val autoBackupDir: StateFlow<String?> = _autoBackupDir.asStateFlow()
    fun setAutoBackupDir(uri: String?) { sp.edit { putString(KEY_BACKUP_DIR, uri) }; _autoBackupDir.value = uri }

    private val _lastAutoBackup = MutableStateFlow(sp.getLong(KEY_BACKUP_LAST, 0L))
    val lastAutoBackup: StateFlow<Long> = _lastAutoBackup.asStateFlow()
    fun setLastAutoBackup(at: Long) { sp.edit { putLong(KEY_BACKUP_LAST, at) }; _lastAutoBackup.value = at }

    // ---- Scrobbling (Last.fm, ListenBrainz) : jamais inclus dans les sauvegardes

    private val _listenBrainzToken = MutableStateFlow(sp.getString(KEY_LB_TOKEN, "") ?: "")
    val listenBrainzToken: StateFlow<String> = _listenBrainzToken.asStateFlow()
    fun setListenBrainzToken(t: String) {
        sp.edit { putString(KEY_LB_TOKEN, t.trim()); remove(KEY_LB_USER) }
        _listenBrainzToken.value = t.trim()
        _listenBrainzUser.value = ""
    }

    /** Nom du compte ListenBrainz du jeton (retrouvé à la connexion ou au premier besoin). */
    private val _listenBrainzUser = MutableStateFlow(sp.getString(KEY_LB_USER, "") ?: "")
    val listenBrainzUser: StateFlow<String> = _listenBrainzUser.asStateFlow()
    fun setListenBrainzUser(u: String) { sp.edit { putString(KEY_LB_USER, u.trim()) }; _listenBrainzUser.value = u.trim() }

    // ---- Concerts (Ticketmaster) : la clé n'est jamais incluse dans les sauvegardes

    private val _ticketmasterKey = MutableStateFlow(sp.getString(KEY_TM_KEY, "") ?: "")
    val ticketmasterKey: StateFlow<String> = _ticketmasterKey.asStateFlow()
    fun setTicketmasterKey(k: String) { sp.edit { putString(KEY_TM_KEY, k.trim()) }; _ticketmasterKey.value = k.trim() }

    /** Ville choisie pour « près de chez toi » (aucune permission de localisation). */
    data class ConcertPlace(val name: String, val lat: Double, val lon: Double, val country: String) {
        val isSet get() = name.isNotBlank()
    }
    private val _concertPlace = MutableStateFlow(ConcertPlace(
        sp.getString(KEY_CITY_NAME, "") ?: "",
        sp.getString(KEY_CITY_LAT, null)?.toDoubleOrNull() ?: 0.0,
        sp.getString(KEY_CITY_LON, null)?.toDoubleOrNull() ?: 0.0,
        sp.getString(KEY_CITY_COUNTRY, "") ?: "",
    ))
    val concertPlace: StateFlow<ConcertPlace> = _concertPlace.asStateFlow()
    fun setConcertPlace(p: ConcertPlace) {
        sp.edit {
            putString(KEY_CITY_NAME, p.name); putString(KEY_CITY_LAT, p.lat.toString())
            putString(KEY_CITY_LON, p.lon.toString()); putString(KEY_CITY_COUNTRY, p.country)
        }
        _concertPlace.value = p
    }

    /** Rayon de recherche autour de la ville, en km. */
    private val _concertRadius = MutableStateFlow(sp.getInt(KEY_CITY_RADIUS, 50).coerceIn(10, 500))
    val concertRadiusKm: StateFlow<Int> = _concertRadius.asStateFlow()
    fun setConcertRadiusKm(km: Int) { val v = km.coerceIn(10, 500); sp.edit { putInt(KEY_CITY_RADIUS, v) }; _concertRadius.value = v }

    /** Notification quand un artiste écouté annonce une date. */
    private val _concertNotify = MutableStateFlow(sp.getBoolean(KEY_CONCERT_NOTIFY, true))
    val concertNotify: StateFlow<Boolean> = _concertNotify.asStateFlow()
    fun setConcertNotify(on: Boolean) { sp.edit { putBoolean(KEY_CONCERT_NOTIFY, on) }; _concertNotify.value = on }

    /** Session Last.fm : clé d'API, secret et clé de session (le mot de passe n'est jamais gardé). */
    data class LastFm(val apiKey: String, val secret: String, val session: String, val user: String) {
        val connected get() = apiKey.isNotBlank() && secret.isNotBlank() && session.isNotBlank()
    }
    private val _lastFm = MutableStateFlow(LastFm(sp.getString(KEY_LFM_KEY, "") ?: "", sp.getString(KEY_LFM_SECRET, "") ?: "",
        sp.getString(KEY_LFM_SESSION, "") ?: "", sp.getString(KEY_LFM_USER, "") ?: ""))
    val lastFm: StateFlow<LastFm> = _lastFm.asStateFlow()
    fun setLastFm(v: LastFm) {
        sp.edit { putString(KEY_LFM_KEY, v.apiKey); putString(KEY_LFM_SECRET, v.secret); putString(KEY_LFM_SESSION, v.session); putString(KEY_LFM_USER, v.user) }
        _lastFm.value = v
    }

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
        put("wifiOnly", _wifiOnly.value); put("dynamicColor", _dynamicColor.value); put("libStart", _libraryStartTab.value)
        put("eqOn", _eqEnabled.value); put("eqPreset", _eqPreset.value); put("eqCustom", org.json.JSONArray(_eqCustom.value)); put("bass", _bassBoost.value)
        put("autoplay", _autoplay.value); put("lyrics", _lyrics.value); put("normalize", _normalize.value)
        put("autoEngine", _autoUpdate.value); put("autoApp", _autoCheckApp.value)
        put("pins", org.json.JSONArray(_pins.value))
        _concertPlace.value.let { p ->
            if (p.isSet) put("concertPlace", org.json.JSONObject().put("name", p.name).put("lat", p.lat).put("lon", p.lon).put("country", p.country))
        }
        put("concertRadius", _concertRadius.value); put("concertNotify", _concertNotify.value)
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
        if (o.has("wifiOnly")) setWifiOnly(o.optBoolean("wifiOnly"))
        if (o.has("libStart")) setLibraryStartTab(o.optString("libStart").ifBlank { "SONGS" })
        if (o.has("dynamicColor")) setDynamicColor(o.optBoolean("dynamicColor"))
        if (o.has("eqOn")) setEqEnabled(o.optBoolean("eqOn"))
        if (o.has("eqPreset")) setEqPreset(o.optString("eqPreset").ifBlank { "FLAT" })
        o.optJSONArray("eqCustom")?.let { a -> setEqCustom((0 until a.length()).map { a.optInt(it) }) }
        if (o.has("bass")) setBassBoost(o.optInt("bass"))
        if (o.has("autoplay")) setAutoplay(o.optBoolean("autoplay"))
        if (o.has("lyrics")) setLyricsEnabled(o.optBoolean("lyrics"))
        if (o.has("normalize")) setNormalizeVolume(o.optBoolean("normalize"))
        if (o.has("autoEngine")) setAutoUpdateEngine(o.optBoolean("autoEngine"))
        if (o.has("autoApp")) setAutoCheckAppUpdates(o.optBoolean("autoApp"))
        o.optJSONArray("pins")?.let { a -> setPins((0 until a.length()).map { a.getString(it) }) }
        o.optJSONObject("concertPlace")?.let { p ->
            val name = p.optString("name")
            val lat = p.optDouble("lat"); val lon = p.optDouble("lon")
            if (name.isNotBlank() && !lat.isNaN() && !lon.isNaN()) setConcertPlace(ConcertPlace(name, lat, lon, p.optString("country")))
        }
        if (o.has("concertRadius")) setConcertRadiusKm(o.optInt("concertRadius", 50))
        if (o.has("concertNotify")) setConcertNotify(o.optBoolean("concertNotify", true))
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

    /** Version de l'appli lors de la dernière mise à jour du moteur (une mise à jour de l'appli le remet d'origine). */
    var engineAppVersion: Long
        get() = sp.getLong("engine_app_version", 0L)
        set(value) = sp.edit { putLong("engine_app_version", value) }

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
        const val KEY_WIFI_ONLY = "wifi_only"
        const val KEY_COVERS_LIST = "covers_as_list"
        const val KEY_BOT_UNTIL = "bot_block_until"
        const val KEY_BOT_LEVEL = "bot_backoff_level"
        const val KEY_LIB_START = "library_start_tab"
        const val KEY_LIB_LAST = "library_last_tab"
        const val KEY_DL_PAUSED = "downloads_paused"
        const val KEY_DL_PAUSED_UPDATE = "downloads_paused_for_update"
        const val KEY_DYNAMIC_COLOR = "dynamic_color"
        const val KEY_EQ_ON = "eq_enabled"
        const val KEY_EQ_PRESET = "eq_preset"
        const val KEY_EQ_CUSTOM = "eq_custom"
        const val KEY_BASS = "bass_boost"
        const val KEY_BACKUP_DIR = "auto_backup_dir"
        const val KEY_BACKUP_LAST = "auto_backup_last"
        const val KEY_LB_TOKEN = "listenbrainz_token"
        const val KEY_LFM_KEY = "lastfm_key"
        const val KEY_LFM_SECRET = "lastfm_secret"
        const val KEY_LFM_SESSION = "lastfm_session"
        const val KEY_LFM_USER = "lastfm_user"
        const val KEY_LB_USER = "listenbrainz_user"
        const val KEY_TM_KEY = "ticketmaster_key"
        const val KEY_CITY_NAME = "concert_city"
        const val KEY_CITY_LAT = "concert_lat"
        const val KEY_CITY_LON = "concert_lon"
        const val KEY_CITY_COUNTRY = "concert_country"
        const val KEY_CITY_RADIUS = "concert_radius_km"
        const val KEY_CONCERT_NOTIFY = "concert_notify"
    }
}
