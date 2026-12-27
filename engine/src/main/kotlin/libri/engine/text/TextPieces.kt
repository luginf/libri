package libri.engine.text

import java.util.concurrent.ConcurrentHashMap

/**
 * Words cut into the pieces a platform draws as text where it gives no glyphs out (Android 11): each piece one letter, or
 * letters that share an advance (a ligature, a letter and its marks), so the space of a justified line can still open
 * between letters. A word of a script whose letters change with their neighbors, or stand out of order, is one piece.
 * Each piece is kept once, under a number that stands for its glyph; the numbers are good as long as this is. Any thread.
 */
class TextPieces<P : Any>(private val make: (text: CharArray, rtl: Boolean) -> P) {
    private val ids = ConcurrentHashMap<String, Int>()
    @Volatile private var made = arrayOfNulls<Any>(256)
    private var count = 0

    @Suppress("UNCHECKED_CAST")
    operator fun get(id: Int): P? = made.getOrNull(id) as P?

    /**
     * Cuts text[start, start + count), whose chars advance by `advances` in reading order, and hands each piece's number
     * and left edge (in the advances' unit) to `place`.
     */
    inline fun cut(text: CharArray, start: Int, count: Int, advances: FloatArray, rtl: Boolean, place: (id: Int, x: Float) -> Unit) {
        if (count <= 0) return
        if (rtl || !apart(text, start, count)) {
            place(idOf(text, start, count, rtl), 0f)
            return
        }
        var from = 0
        var x = 0f
        var next = 0f
        for (i in 0 until count) {
            // A char with no advance of its own is drawn with the one before it.
            if (i > from && advances[i] != 0f) {
                place(idOf(text, start + from, i - from, false), x)
                from = i
                x = next
            }
            next += advances[i]
        }
        place(idOf(text, start + from, count - from, false), x)
    }

    @PublishedApi
    internal fun idOf(text: CharArray, start: Int, count: Int, rtl: Boolean): Int {
        val key = (if (rtl) "<" else ">") + String(text, start, count)
        ids[key]?.let { return it }
        return synchronized(this) {
            ids[key] ?: run {
                val id = this.count
                // Replaced when it grows, and a piece is in it before its number is given out: read with no lock.
                val all = if (id < made.size) made else made.copyOf(id * 2)
                all[id] = make(text.copyOfRange(start, start + count), rtl)
                made = all
                this.count = id + 1
                ids[key] = id
                id
            }
        }
    }

    companion object {
        /** Whether each letter of text[start, start + count) looks the same drawn on its own as in its word. */
        fun apart(text: CharArray, start: Int, count: Int): Boolean {
            for (i in start until start + count) if (joined(text[i].code)) return false
            return true
        }

        /** Hebrew to Mongolian and the like, the joiners, halves of a pair, and the later blocks of those scripts. */
        private fun joined(c: Int): Boolean =
            c in 0x0590..0x10FF || c in 0x1100..0x11FF || c in 0x1200..0x1DBF || c in 0x200C..0x200F || c in 0x202A..0x202E ||
                c in 0x2060..0x206F || c in 0xA800..0xABFF || c in 0xD7B0..0xDFFF || c in 0xFB1D..0xFE0F || c in 0xFE70..0xFEFF
    }
}
