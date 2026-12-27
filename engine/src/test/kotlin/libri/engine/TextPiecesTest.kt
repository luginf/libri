package libri.engine

import libri.engine.text.TextPieces
import org.junit.Assert.assertEquals
import org.junit.Test

/** Words cut into the pieces Android 11 draws in place of glyphs. */
class TextPiecesTest {
    private val pieces = TextPieces { text, rtl -> (if (rtl) "<" else "") + String(text) }

    private fun cut(word: String, vararg advances: Float, rtl: Boolean = false): List<Pair<String?, Float>> {
        val out = ArrayList<Pair<String?, Float>>()
        // Off the start of the array, as the engine hands them out.
        pieces.cut("__$word".toCharArray(), 2, word.length, advances, rtl) { id, x -> out += pieces[id] to x }
        return out
    }

    @Test fun aLetterIsAPieceWhereTheOnesBeforeItEnd() =
        assertEquals(listOf("T" to 0f, "o" to 5f, "o" to 11f), cut("Too", 5f, 6f, 6f))

    @Test fun lettersThatShareAnAdvanceStayTogether() {
        assertEquals(listOf("o" to 0f, "ffi" to 6f, "c" to 15f, "e" to 20f), cut("office", 6f, 9f, 0f, 0f, 5f, 5f))
        assertEquals(listOf("e\u0301" to 0f, "t" to 5f), cut("e\u0301t", 5f, 0f, 3f))
    }

    @Test fun aFrenchApostropheDoesNotJoinItsWord() =
        assertEquals(listOf("l" to 0f, "\u2019" to 3f, "a" to 5f), cut("l\u2019a", 3f, 2f, 5f))

    @Test fun joinedScriptsAndRightToLeftAreOnePiece() {
        assertEquals(listOf("<\u0633\u0644\u0627\u0645" to 0f), cut("\u0633\u0644\u0627\u0645", 5f, 4f, 3f, 5f, rtl = true))
        assertEquals(listOf("\u0915\u093F" to 0f), cut("\u0915\u093F", 5f, 3f))
        assertEquals(listOf("\uD83D\uDE00" to 0f), cut("\uD83D\uDE00", 9f, 0f))
    }

    @Test fun aPieceIsKeptOnceAndSurvivesTheTableGrowing() {
        val ids = HashSet<Int>()
        for (i in 0 until 2000) pieces.cut(charArrayOf(Char(0x4E00 + i)), 0, 1, floatArrayOf(1f), false) { id, _ -> ids += id }
        pieces.cut(charArrayOf(Char(0x4E00)), 0, 1, floatArrayOf(1f), false) { id, _ -> assertEquals("\u4E00", pieces[id]); ids += id }
        assertEquals(2000, ids.size)
    }

    @Test fun anEmptyWordHasNone() = assertEquals(emptyList<Pair<String?, Float>>(), cut(""))
}
