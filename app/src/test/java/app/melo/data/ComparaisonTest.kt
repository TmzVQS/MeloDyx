package app.melo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComparaisonTest {
    @Test fun titres() {
        assertEquals("ete n 7", TitleNorm.of("Été n° 7 (Remastered) [Official Video]"))
        assertEquals("ete n 7", TitleNorm.of("Été n° 7 (Remastered) [Official Video]"))
        assertEquals("さくら", TitleNorm.of("さくら！"))
        assertEquals("", TitleNorm.of("(Intro)"))
        assertEquals(TitleNorm.of("AC/DC"), PlaylistImport.norm("ac dc"))
    }

    @Test fun volumeFfmpeg() {
        val sortie = """
            Metadata: title : I: 3 LUFS
            [Parsed_ebur128_0 @ 0x7] Summary:
              Integrated loudness:
                I:         -11.7 LUFS
                Threshold: -22.0 LUFS
              Loudness range:
                LRA:         6.0 LU
                Threshold: -32.0 LUFS
              Sample peak:
                Peak:        0.4 dBFS
        """.trimIndent()
        val i = LoudnessStore.parse(sortie)!!
        assertEquals(-11.7, i.lufs, 1e-9)
        assertEquals(1.047, i.peak, 1e-3)
        assertNull(LoudnessStore.parse("Invalid data found"))
    }
}
