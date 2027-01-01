package app.melo.player

import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.melo.MeloApp
import app.melo.R
import app.melo.data.LibraryRepo
import app.melo.data.LocalTrack
import app.melo.data.PlaylistEntry
import app.melo.data.PlaylistImport
import app.melo.data.TitleNorm
import app.melo.data.SmartPlaylists
import app.melo.data.Track
import app.melo.net.Endpoints

/**
 * Arborescence de la bibliothèque pour Android Auto (et les autres lecteurs qui
 * parcourent l'appli) : Récents, Favoris, Playlists, Albums, Artistes, Morceaux.
 *
 * Un titre parcouru porte l'identifiant « ctx|<dossier>|<position> » : le choisir lance
 * tout le dossier à partir de ce titre (comme dans l'appli).
 */
object LibraryBrowser {

    const val ROOT = "root"
    private const val RECENT = "recent"
    private const val FAVORITES = "favorites"
    private const val PLAYLISTS = "playlists"
    private const val ALBUMS = "albums"
    private const val ARTISTS = "artists"
    private const val SONGS = "songs"
    private const val CTX = "ctx|"
    private const val MAX_ITEMS = 500

    private val app get() = MeloApp.instance
    private fun str(id: Int) = app.getString(id)

    fun root(): MediaItem = folder(ROOT, app.getString(R.string.app_name), MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)

    fun children(parentId: String): List<MediaItem> = when (parentId) {
        ROOT -> listOf(
            folder(RECENT, str(R.string.auto_recent), MediaMetadata.MEDIA_TYPE_PLAYLIST, playable = true),
            folder(FAVORITES, str(R.string.favorites), MediaMetadata.MEDIA_TYPE_PLAYLIST, playable = true),
            folder(PLAYLISTS, str(R.string.lib_playlists_short), MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
            folder(ALBUMS, str(R.string.lib_albums_short), MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
            folder(ARTISTS, str(R.string.lib_artists_short), MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
            folder(SONGS, str(R.string.lib_songs_short), MediaMetadata.MEDIA_TYPE_PLAYLIST, playable = true),
        )
        PLAYLISTS -> app.playlists.all.value.filter { !it.isFavorites }
            .map { folder("pl:${it.id}", it.name, MediaMetadata.MEDIA_TYPE_PLAYLIST, playable = true) }
        ALBUMS -> albums().map { (key, list) ->
            folder("al:$key", list.first().album, MediaMetadata.MEDIA_TYPE_ALBUM, playable = true, subtitle = list.first().artist)
        }
        ARTISTS -> artists().map { (name, _) -> folder("ar:$name", name, MediaMetadata.MEDIA_TYPE_ARTIST, playable = true) }
        else -> tracksOf(parentId).take(MAX_ITEMS).mapIndexed { i, s -> playable(s, "$CTX$parentId|$i") }
    }

    /**
     * Titres d'un dossier, déjà prêts à jouer (fichier du téléphone en priorité).
     */
    fun tracksOf(parentId: String): List<PlayerConnection.Source> {
        val local = app.library.tracks.value
        return when {
            parentId == SONGS -> local.map { PlayerConnection.Source.Local(it) }
            parentId == RECENT -> app.history.recent(SmartPlaylists.AUTO_SIZE * 2).mapNotNull { resolve(it.entry, local) }
            parentId == FAVORITES -> playlistSources(app.playlists.all.value.firstOrNull { it.isFavorites }?.entries.orEmpty(), local)
            parentId.startsWith("pl:") -> {
                val p = app.playlists.all.value.firstOrNull { it.id == parentId.removePrefix("pl:") } ?: return emptyList()
                val smart = p.smart
                if (smart != null) {
                    val favs = app.playlists.all.value.first { it.isFavorites }.entries.mapTo(HashSet()) { it.id }
                    SmartPlaylists.evaluate(smart, local, statOf = { t -> app.history.stats.value[entryIdOf(t)] },
                        isFavorite = { t -> entryIdOf(t) in favs || "${PlaylistEntry.LOCAL_PREFIX}${t.id}" in favs })
                        .map { PlayerConnection.Source.Local(it) }
                } else playlistSources(p.entries, local)
            }
            parentId.startsWith("al:") -> albums()[parentId.removePrefix("al:")].orEmpty().map { PlayerConnection.Source.Local(it) }
            parentId.startsWith("ar:") -> artists()[parentId.removePrefix("ar:")].orEmpty().map { PlayerConnection.Source.Local(it) }
            else -> emptyList()
        }
    }

    /** « ctx|dossier|n » → tout le dossier et la position de départ. */
    fun expand(mediaId: String): Pair<List<PlayerConnection.Source>, Int>? {
        if (!mediaId.startsWith(CTX)) return null
        val rest = mediaId.removePrefix(CTX)
        val parent = rest.substringBeforeLast('|')
        val index = rest.substringAfterLast('|').toIntOrNull() ?: 0
        val list = tracksOf(parent)
        if (list.isEmpty()) return null
        return list to index.coerceIn(0, list.lastIndex)
    }

    /** Un dossier jouable (playlist, album…) lancé directement depuis la voiture. */
    fun playFolder(mediaId: String): List<PlayerConnection.Source>? =
        if (mediaId == ROOT || mediaId in setOf(PLAYLISTS, ALBUMS, ARTISTS)) null
        else tracksOf(mediaId).takeIf { it.isNotEmpty() }

    /** Recherche vocale ou texte : titres, artistes et albums du téléphone. */
    fun search(query: String): List<PlayerConnection.Source> {
        val q = TitleNorm.plain(query)
        if (q.isBlank()) return emptyList()
        val local = app.library.tracks.value
        val byArtist = local.filter { TitleNorm.plain(it.artist).contains(q) }
        val byTitle = local.filter { TitleNorm.plain(it.title).contains(q) }
        val byAlbum = local.filter { TitleNorm.plain(it.album).contains(q) }
        // Mots séparés : « queen bohemian » → artiste + titre
        val words = q.split(' ').filter { it.isNotBlank() }
        val byWords = local.filter { t ->
            val hay = TitleNorm.plain("${t.artist} ${t.title} ${t.album}")
            words.all { hay.contains(it) }
        }
        return (byTitle + byArtist + byAlbum + byWords).distinctBy { it.id }.map { PlayerConnection.Source.Local(it) }
    }

    fun searchResults(query: String): List<MediaItem> =
        search(query).take(MAX_ITEMS).map { s -> playable(s, null) }

    // ---------------------------------------------------------------- Construction

    private fun albums(): Map<String, List<LocalTrack>> = app.library.tracks.value
        .filter { it.album.isNotBlank() }
        .groupBy { it.album.lowercase() }
        .mapValues { (_, l) -> l.sortedWith(compareBy({ it.discNumber }, { it.trackNumber }, { it.title.lowercase() })) }
        .toSortedMap()

    private fun artists(): Map<String, List<LocalTrack>> = app.library.tracks.value
        .groupBy { it.artist.ifBlank { "—" } }
        .toSortedMap(String.CASE_INSENSITIVE_ORDER)

    private fun playlistSources(entries: List<PlaylistEntry>, local: List<LocalTrack>) = entries.mapNotNull { resolve(it, local) }

    /** Fichier du téléphone si on l'a, sinon le titre en ligne (s'il a un lien). */
    private fun resolve(e: PlaylistEntry, local: List<LocalTrack>): PlayerConnection.Source? {
        e.localMediaId?.let { id -> return local.firstOrNull { it.id == id }?.let { PlayerConnection.Source.Local(it) } }
        app.downloads.uriOf(e.id)?.let { uri -> local.firstOrNull { it.uri == uri }?.let { return PlayerConnection.Source.Local(it) } }
        val k = PlaylistImport.norm(e.title) + "|" + PlaylistImport.norm(e.artist)
        local.firstOrNull { PlaylistImport.norm(it.title) + "|" + PlaylistImport.norm(it.artist) == k }
            ?.let { return PlayerConnection.Source.Local(it) }
        return e.toTrack()?.let { PlayerConnection.Source.Online(it) }
    }

    /** Identifiant d'historique d'un fichier : lien YouTube connu, sinon « local:… ». */
    fun entryIdOf(t: LocalTrack): String = app.downloads.idOf(t.uri) ?: "${PlaylistEntry.LOCAL_PREFIX}${t.id}"

    private fun sourceId(s: PlayerConnection.Source) = when (s) {
        is PlayerConnection.Source.Local -> "local:${s.track.id}"
        is PlayerConnection.Source.Online -> "yt:${s.track.id}"
    }

    private fun folder(id: String, title: String, type: Int, playable: Boolean = false, subtitle: String? = null) =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setIsBrowsable(true).setIsPlayable(playable)
                .setMediaType(type).build()
        ).build()

    private fun playable(s: PlayerConnection.Source, id: String?): MediaItem {
        val (title, artist) = when (s) {
            is PlayerConnection.Source.Local -> s.track.title to s.track.artist
            is PlayerConnection.Source.Online -> s.track.title to s.track.artist
        }
        return MediaItem.Builder().setMediaId(id ?: sourceId(s)).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setArtist(artist).setIsBrowsable(false).setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).build()
        ).build()
    }

    // ---------------------------------------------------------------- Éléments jouables

    /** MediaItem complet (avec son adresse) à partir d'un identifiant « local:… » ou « yt:… ». */
    fun itemFor(mediaId: String): MediaItem? {
        if (mediaId.startsWith("local:")) {
            val id = mediaId.removePrefix("local:").toLongOrNull() ?: return null
            val t = app.library.tracks.value.firstOrNull { it.id == id } ?: return null
            return Items.local(t)
        }
        if (mediaId.startsWith("yt:")) {
            val id = mediaId.removePrefix("yt:")
            // Titre connu (historique, playlists) pour l'affichage
            val e = app.history.stats.value[id]?.entry
                ?: app.playlists.all.value.asSequence().flatMap { it.entries }.firstOrNull { it.id == id }
            return Items.online(Track(id, Endpoints.watch(id), e?.title.orEmpty(), e?.artist.orEmpty(), e?.durationSec ?: 0, e?.thumbnailUrl))
        }
        return null
    }

    fun itemFor(s: PlayerConnection.Source): MediaItem = when (s) {
        is PlayerConnection.Source.Local -> Items.local(s.track)
        is PlayerConnection.Source.Online -> Items.online(s.track)
    }
}

/** Construction des MediaItem, partagée entre l'interface et le service. */
object Items {

    fun online(t: Track): MediaItem {
        val uri = OnlineUri.of(t.id)
        return MediaItem.Builder()
            .setMediaId("yt:${t.id}")
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artist)
                    .setArtworkUri(t.thumbnailUrl?.toUri())
                    .setExtras(t.toBundle())
                    .build()
            )
            .build()
    }

    fun local(t: LocalTrack): MediaItem {
        // Pochette choisie dans MéloDyx : elle passe avant celle du fichier
        val cover = MeloApp.instance.edits.coverFile(t.displayName)
        return MediaItem.Builder()
            .setMediaId("local:${t.id}")
            .setUri(t.uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(t.uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist)
                    .setAlbumTitle(t.album.ifBlank { null })
                    .setArtworkUri(cover?.let { android.net.Uri.fromFile(it) })
                    .build()
            )
            .build()
    }

    fun Track.toBundle() = Bundle().apply {
        putString("id", id); putString("url", url); putString("title", title)
        putString("artist", artist); putLong("dur", durationSec); putString("thumb", thumbnailUrl)
    }

    fun Bundle.toTrack(): Track? {
        val id = getString("id") ?: return null
        return Track(id, getString("url").orEmpty(), getString("title").orEmpty(),
            getString("artist").orEmpty(), getLong("dur"), getString("thumb"))
    }

    /** Le fichier d'un élément « local:… » existe-t-il encore ? */
    fun localExists(item: MediaItem): Boolean {
        if (!item.mediaId.startsWith("local:")) return true
        val uri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri ?: return false
        return runCatching {
            MeloApp.instance.contentResolver.query(LibraryRepo.normalize(uri), arrayOf(android.provider.BaseColumns._ID), null, null, null)
                ?.use { it.count > 0 } ?: false
        }.getOrDefault(true)
    }
}
