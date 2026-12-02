package app.melo

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.melo.data.Concerts
import app.melo.data.Geohash
import app.melo.data.ListenBrainz
import app.melo.data.PlayHistory
import app.melo.data.RecapCalculator
import app.melo.data.RecapPeriod
import app.melo.data.ScrobbleMeta
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 1.3.0 : scrobbles nettoyés, ListenBrainz, concerts, statistiques. */
@RunWith(AndroidJUnit4::class)
class FeaturesTest {

    private val app get() = MeloApp.instance

    // ---------------------------------------------------------------- Scrobbles

    @Test fun cleanRemovesVideoMentions() {
        assertEquals("One More Time" to "Daft Punk", ScrobbleMeta.clean("One More Time (Official Video)", "Daft Punk"))
        assertEquals("Papaoutai" to "Stromae", ScrobbleMeta.clean("Stromae - Papaoutai (Clip Officiel)", "Stromae"))
        assertEquals("Get Lucky" to "Daft Punk", ScrobbleMeta.clean("Get Lucky [Official Audio]", "Daft Punk - Topic"))
        assertEquals("Hello" to "Adele", ScrobbleMeta.clean("Adele - Hello (Lyrics) | Vevo", "AdeleVEVO"))
    }

    @Test fun cleanKeepsVersionsAndUnrelatedDashes() {
        // Remix, live : une autre version, gardée
        assertEquals("Titre (Live at Wembley)" to "Queen", ScrobbleMeta.clean("Titre (Live at Wembley)", "Queen"))
        assertEquals("Song (Remix)" to "Artist", ScrobbleMeta.clean("Song (Remix)", "Artist"))
        // « X - Y » où X n'est pas l'artiste : titre intact
        assertEquals("Part 1 - Intro" to "Pink Floyd", ScrobbleMeta.clean("Part 1 - Intro", "Pink Floyd"))
        // Un mot qui n'est qu'un bout du nom de l'artiste ne compte pas
        assertEquals("A - B" to "Abba", ScrobbleMeta.clean("A - B", "Abba"))
    }

    @Test fun cleanTakesFullCreditFromTitle() {
        // Chaîne au nom plus long (« … Official ») : l'artiste vient du titre
        assertEquals("Ma meilleure ennemie" to "Stromae, Pomme", ScrobbleMeta.clean("Stromae, Pomme - Ma meilleure ennemie", "Stromae"))
        assertEquals("Around the World" to "Daft Punk", ScrobbleMeta.clean("Daft Punk - Around the World", "Daft Punk Official"))
        // Jamais un titre vide
        assertEquals("(Official Video)" to "X", ScrobbleMeta.clean("(Official Video)", "X"))
    }

    @Test fun sameTrackIsStrict() {
        assertTrue(ScrobbleMeta.sameTrack("Daft Punk", "One More Time", "Daft Punk", "One More Time"))
        assertTrue(ScrobbleMeta.sameTrack("daft punk", "one more time", "Daft Punk", "One More Time (Radio Edit)"))
        assertTrue(ScrobbleMeta.sameTrack("Beyoncé", "Halo", "Beyonce", "Halo"))
        assertFalse(ScrobbleMeta.sameTrack("Taylor Swift", "Love", "Taylor Swift", "Love Story"))
        assertFalse(ScrobbleMeta.sameTrack("Daft Punk", "One More Time", "Britney Spears", "One More Time"))
    }

    // ---------------------------------------------------------------- ListenBrainz (réseau)

    @Test fun listenBrainzPublicPlaylistsAndReleases() {
        assertEquals("b0f69f00-34e1-4bef-aadb-24f0f0141eba",
            ListenBrainz.mbidOf("https://listenbrainz.org/playlist/b0f69f00-34e1-4bef-aadb-24f0f0141eba"))
        // Compte public de l'équipe ListenBrainz
        val lists = ListenBrainz.createdFor("rob", "")
        assertTrue("playlists : $lists", lists.isNotEmpty())
        assertEquals("une seule par famille", lists.size, lists.distinctBy { ListenBrainz.family(it.kind).ifBlank { it.id } }.size)
        assertTrue("pas de playlist périmée : $lists", lists.none { it.title.contains("2026-08") })
        val tracks = ListenBrainz.playlistTracks(lists.first().id, "")
        assertTrue(tracks.isNotEmpty())
        assertTrue(tracks.all { it.title.isNotBlank() && it.artist.isNotBlank() })
        assertTrue("pochettes : ${tracks.take(3)}", tracks.any { it.coverUrl != null })
        val releases = ListenBrainz.freshReleases("rob", "", 10)
        assertTrue(releases.size in 1..10)
        val today = java.time.LocalDate.now().toString()
        assertTrue(releases.all { it.date.length == 10 && it.date <= today })
    }

    // ---------------------------------------------------------------- Concerts

    @Test fun geohashAndDistance() {
        // Valeur de référence du format geohash
        assertEquals("u4pruydqqvj", Geohash.encode(57.64911, 10.40744, 11))
        assertEquals("u09tvw0", Geohash.encode(48.8566, 2.3522, 7)) // Paris
        val parisLyon = Concerts.distanceKm(48.8566, 2.3522, 45.7640, 4.8357)
        assertTrue("Paris-Lyon : $parisLyon", parisLyon in 385..400)
        assertEquals(0, Concerts.distanceKm(45.0, 4.0, 45.0, 4.0))
    }

    @Test fun parsesTicketmasterEvent() {
        val e = JSONObject("""
            {"name":"Daft Punk - Alive 2027","id":"G5v0Z9abc","url":"https://www.ticketmaster.fr/event/1",
             "images":[{"ratio":"16_9","url":"https://s1.ticketm.net/big.jpg","width":2048,"height":1152},
                       {"ratio":"16_9","url":"https://s1.ticketm.net/mid.jpg","width":640,"height":360},
                       {"ratio":"4_3","url":"https://s1.ticketm.net/sq.jpg","width":305,"height":225}],
             "dates":{"start":{"localDate":"2027-03-14","localTime":"20:00:00","dateTime":"2027-03-14T19:00:00Z"},
                      "status":{"code":"onsale"}},
             "_embedded":{"venues":[{"name":"Halle Tony Garnier","city":{"name":"Lyon"},"country":{"countryCode":"FR"},
                                     "location":{"longitude":"4.8268","latitude":"45.7326"}}],
                          "attractions":[{"name":"Daft Punk","id":"K8vZ9171ob7"},{"name":"Justice","id":"K8vZ917abc"}]}}
        """.trimIndent())
        val (c, ids) = app.concerts.parseEvent(e)!!
        assertEquals("G5v0Z9abc", c.id)
        assertEquals("2027-03-14", c.date)
        assertEquals("20:00", c.time)
        assertEquals("Halle Tony Garnier", c.venue)
        assertEquals("Lyon", c.city)
        assertEquals("FR", c.country)
        assertEquals(listOf("Daft Punk", "Justice"), c.artists)
        assertEquals(listOf("K8vZ9171ob7", "K8vZ917abc"), ids)
        assertEquals("https://s1.ticketm.net/mid.jpg", c.imageUrl)
        assertEquals(45.7326, c.lat!!, 1e-6)
        assertEquals("onsale", c.status)
        // Sans date : écarté
        assertNull(app.concerts.parseEvent(JSONObject("""{"id":"x","dates":{"start":{}}}""")))
    }

    @Test fun badTicketmasterKeyIsReported() = runBlocking {
        val prefs = app.prefs
        val oldKey = prefs.ticketmasterKey.value
        try {
            prefs.setTicketmasterKey("cle-invalide-pour-test")
            app.concerts.refreshIfNeeded(listOf("Daft Punk"), force = true)
            assertEquals("TM_KEY", app.concerts.state.value.error)
        } finally {
            prefs.setTicketmasterKey(oldKey)
        }
    }

    @Test fun searchesPlaces() = runBlocking {
        val places = Concerts.searchPlaces("Lyon")
        assertTrue(places.isNotEmpty())
        val lyon = places.first { it.countryCode == "FR" }
        assertTrue(lyon.lat in 45.0..46.5 && lyon.lon in 4.0..5.5)
    }

    // ---------------------------------------------------------------- Statistiques

    @Test fun weekStatsHaveDailyMinutesAndComparison() {
        val now = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, 15) }.timeInMillis
        val day = 86_400_000L
        val log = listOf(
            PlayHistory.Listen(now - 1000, "a", "Titre A", "Artiste", 240), // aujourd'hui, 4 min
            PlayHistory.Listen(now - 2 * day, "b", "Titre B", "Artiste", 180), // il y a 2 jours, 3 min
            PlayHistory.Listen(now - 9 * day, "c", "Titre C", "Autre", 600), // semaine d'avant, 10 min
        )
        val r = RecapCalculator.compute(RecapPeriod.WEEK, log, emptyList(), emptyList(), idOfLocal = { null }, now = now)
        assertEquals(2, r.listens)
        assertEquals(7, r.minutes)
        assertEquals(7, r.dailyMinutes.size)
        assertEquals(4, r.dailyMinutes.last())
        assertEquals(3, r.dailyMinutes[4])
        assertEquals(7, r.dailyLabels.size)
        assertEquals(10L, r.previousMinutes)
        assertEquals(7L, r.topArtists.first().minutes)
        // Mois : un point par jour jusqu'à aujourd'hui
        val m = RecapCalculator.compute(RecapPeriod.MONTH, log, emptyList(), emptyList(), idOfLocal = { null }, now = now)
        assertEquals(java.util.Calendar.getInstance().apply { timeInMillis = now }.get(java.util.Calendar.DAY_OF_MONTH), m.dailyMinutes.size)
        // Depuis toujours : pas de comparaison ni de jours
        val all = RecapCalculator.compute(RecapPeriod.ALL, log, emptyList(), emptyList(), idOfLocal = { null }, now = now)
        assertNull(all.previousMinutes)
        assertTrue(all.dailyMinutes.isEmpty())
        assertNotNull(all.datedSince)
    }
}
