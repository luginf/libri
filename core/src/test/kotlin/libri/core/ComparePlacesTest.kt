package libri.core

import libri.core.reader.comparePlaces
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Arrays

/** The order of highlights' places is Arrays.compare's, which Android has only from 13. */
class ComparePlacesTest {
    @Test fun asArraysCompare() {
        val places = listOf(null, intArrayOf(), intArrayOf(1), intArrayOf(1, 2), intArrayOf(1, 3), intArrayOf(2), intArrayOf(-1, 9))
        for (a in places) for (b in places)
            assertEquals(Integer.signum(Arrays.compare(a, b)), Integer.signum(comparePlaces(a, b)))
    }
}
