package app.melo.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Recherche dans la bibliothèque : ce qui est entre parenthèses se trouve aussi. */
class RechercheTest {
    private val harvest = arrayOf("Harvest Dawn (From \"The Elder Scrolls IV: Oblivion\")", "Jeremy Soule", "Oblivion [OST]")

    @Test fun parenthesesEtMotsSuivants() {
        for (q in listOf("harvest", "Dawn", "Oblivion", "(from", "elder scrolls", "dawn oblivion", "oblivion soule", "ost", "obliv", ""))
            assertTrue(q, TitleNorm.matches(q, *harvest))
        assertTrue(TitleNorm.matches("oblivion", "Harvest Dawn (Oblivion)"))
        for (q in listOf("skyrim", "harvest skyrim")) assertFalse(q, TitleNorm.matches(q, *harvest))
    }

    @Test fun accentsEtEcritures() {
        assertTrue(TitleNorm.matches("beyonce", "Déjà Vu (feat. JAY-Z)", "BEYONCÉ"))
        assertTrue(TitleNorm.matches("DÉJÀ jay", "Deja Vu (feat. JAY-Z)"))
        assertTrue(TitleNorm.matches("しずく", "Shizuku（しずく）"))
    }
}
