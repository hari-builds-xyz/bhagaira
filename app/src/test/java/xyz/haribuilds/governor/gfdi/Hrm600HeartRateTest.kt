package xyz.haribuilds.governor.gfdi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Type 20 heart-rate messages. Frames are synthetic, built with the strap's field layout. */
class Hrm600HeartRateTest {
    private fun h(s: String) = Gfdi.unhex(s)

    @Test fun rrIsConvertedFrom1024thsOfASecond() {
        // field 1 = 60 bpm, field 2 = 1, field 3 = 1024 (varint 80 08), i.e. exactly one second.
        val b = Hrm600.parseHeartRate(h("083c1001188008"))
        assertEquals(60, b.bpm)
        assertEquals(1024, b.rrRaw)
        assertEquals(1000, b.rrMs)
        assertEquals(1L, b.field2)
    }

    @Test fun conversionTruncatesLikeThe2a37Parser() {
        // field 3 = 512 (varint 80 04): half a second.
        assertEquals(500, Hrm600.parseHeartRate(h("08781001188004")).rrMs)
        assertEquals(976, Hrm600.rrRawToMs(1000))
        assertEquals(390, Hrm600.rrRawToMs(400))
    }

    @Test fun missingRrStaysNull() {
        val b = Hrm600.parseHeartRate(h("083c1001"))
        assertEquals(60, b.bpm)
        assertNull(b.rrRaw)
        assertNull(b.rrMs)
    }
}
