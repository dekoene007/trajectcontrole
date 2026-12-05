package be.koen.trajectcontrole.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

/** Rijrichting in segments.tsv: 0 = één richting, 1 = beide (bevestigd), 2 = tegenrichting vermoed. */
class DirectionTest {
    private val tsv = """
        # versie=1
        1	Een	50	0		51.0,4.0;51.01,4.0
        2	Beide	70	1		51.1,4.0;51.11,4.0
        3	Vermoed	90	2		51.2,4.0;51.21,4.0
    """.trimIndent()

    @Test fun richtingen() {
        val s = SegmentStore.parse(StringReader(tsv)).associateBy { it.id }
        assertNull(s[-1L])
        assertFalse(s[-2L]!!.guessed)
        assertTrue(s[-3L]!!.guessed)
        assertFalse(s[3L]!!.guessed)
        assertEquals("Vermoed (omgekeerd, vermoed)", s[-3L]!!.name)
        assertEquals(51.21, s[-3L]!!.poly.points.first()[0], 1e-9)
    }
}
