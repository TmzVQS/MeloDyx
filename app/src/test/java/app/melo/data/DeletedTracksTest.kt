package app.melo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeletedTracksTest {
    @Test fun mergeExpiryAndCover() {
        val now = System.currentTimeMillis()
        fun d(id: String, at: Long) = DeletedTracks.Deleted(id, "Sh-Boom", "The Chords", 147, at)
        val m = DeletedTracks.merge(listOf(d("a", now - 10), d("b", now - 9 * 86_400_000L)), listOf(d("a", now)), now)
        assertEquals(1, m.size)
        assertEquals(now, m[0].at)
        assertTrue(m[0].covers("x", "Sh-Boom (Remastered)", "the chords", 149, now - 1000))
        assertFalse(m[0].covers("x", "Sh-Boom", "The Chords", 147, now + 1000))
        assertFalse(m[0].covers("y", "Autre", "The Chords", 147, 0))
    }
}
