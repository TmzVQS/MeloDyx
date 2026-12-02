package app.melo.data

/**
 * Noms propres pour les scrobbles : les titres venus de YouTube portent souvent
 * « (Official Video) », « Artiste - Titre » ou un nom de chaîne « … - Topic ».
 * Pur calcul (aucun réseau), pour pouvoir le tester.
 */
object ScrobbleMeta {

    /** Mentions de vidéo à retirer, entre parenthèses ou crochets. Les versions (live, remix…) restent. */
    private val NOISE = Regex(
        """\s*[(\[][^)\]]*\b(official|officiel(le)?|video|vid[ée]o|clip|audio|lyrics?|paroles|visuali[sz]er|music video|mv|hd|hq|4k)\b[^)\]]*[)\]]""",
        RegexOption.IGNORE_CASE,
    )

    /** « Titre | Chaîne… » ou « Titre // … » en fin de titre. */
    private val TAIL = Regex("""\s+(\||//)\s+.*$""")

    /** Titre et artiste nettoyés. */
    fun clean(title: String, artist: String): Pair<String, String> {
        var a = YouTubeRepo.cleanArtist(artist).ifBlank { artist.trim() }
        var t = title.trim()
        // « Artiste - Titre » : l'artiste est déjà connu (ou c'est une chaîne de label)
        val dash = Regex("""\s+[-–—]\s+""").find(t)
        if (dash != null) {
            val left = t.substring(0, dash.range.first).trim()
            val right = t.substring(dash.range.last + 1).trim()
            val nl = PlaylistImport.norm(left)
            val na = PlaylistImport.norm(a)
            if (right.isNotBlank() && nl.isNotBlank() && na.isNotBlank() && (nl == na || hasWords(nl, na) || hasWords(na, nl))) {
                t = right
                // La partie gauche est l'artiste tel qu'il se présente (« A & B », pas « A Official »)
                a = left
            }
        }
        t = TAIL.replace(NOISE.replace(t, ""), "").trim()
        // Ne jamais rendre un titre vide
        if (t.isBlank()) t = title.trim()
        return t to a
    }

    /**
     * La réponse de ListenBrainz parle-t-elle du même titre ? Même artiste principal (ou
     * inclus l'un dans l'autre, mots entiers), et même titre une fois les mentions retirées
     * (« Love » n'est pas « Love Story »).
     */
    fun sameTrack(artist: String, title: String, lbArtist: String, lbTitle: String): Boolean {
        val a1 = PlaylistImport.norm(LyricsRepo.mainArtist(artist))
        val a2 = PlaylistImport.norm(LyricsRepo.mainArtist(lbArtist))
        if (a1.isBlank() || a2.isBlank()) return false
        val artistOk = a1 == a2 || hasWords(a1, a2) || hasWords(a2, a1) ||
            hasWords(PlaylistImport.norm(lbArtist), a1) || hasWords(PlaylistImport.norm(artist), a2)
        if (!artistOk) return false
        val t1 = PlaylistImport.norm(LyricsRepo.cleanTitle(title))
        val t2 = PlaylistImport.norm(LyricsRepo.cleanTitle(lbTitle))
        if (t1.isBlank() || t2.isBlank()) return false
        return t1 == t2
    }

    /** [whole] contient les mots de [part] à la suite (mots entiers, pas des bouts de mots). */
    internal fun hasWords(whole: String, part: String): Boolean =
        part.isNotBlank() && " $whole ".contains(" $part ")

}
