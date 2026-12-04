package xyz.haribuilds.governor.physio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class DfaAlpha1Test {
    private fun gauss(r: Random): Double {
        // Box-Muller
        val u = r.nextDouble().coerceAtLeast(1e-12); val v = r.nextDouble()
        return kotlin.math.sqrt(-2 * kotlin.math.ln(u)) * kotlin.math.cos(2 * Math.PI * v)
    }

    private fun white(n: Int, seed: Int) = Random(seed).let { r -> DoubleArray(n) { 600 + 20 * gauss(r) } }

    private fun brown(n: Int, seed: Int): DoubleArray {
        val r = Random(seed); var x = 0.0
        return DoubleArray(n) { x += gauss(r); 600 + 5 * x }
    }

    @Test fun whiteNoiseIsAboutHalf() {
        // Uncorrelated beats: the asymptotic alpha is 0.5, but DFA with linear detrending over
        // the small boxes alpha1 uses (4-16 beats) reads high, ~0.55-0.6 (known finite-size bias;
        // Kubios and the alpha1 threshold literature use the same method, so cut-offs include it).
        val m = (1..20).map { DfaAlpha1.alpha1(white(1000, it))!! }.average()
        assertEquals(0.57, m, 0.05)
    }

    @Test fun brownianIsAboutOneAndAHalf() {
        val m = (1..20).map { DfaAlpha1.alpha1(brown(1000, it))!! }.average()
        assertEquals(1.5, m, 0.1)
    }

    @Test fun shortOrFlatSeriesGiveNull() {
        assertNull(DfaAlpha1.alpha1(white(40, 1)))
        assertNull(DfaAlpha1.alpha1(DoubleArray(300) { 600.0 }))
    }

    @Test fun correctionCatchesMissedAndEctopicBeats() {
        val clean = white(300, 3)
        val dirty = clean.copyOf()
        dirty[50] = 1200.0              // missed beat: RR doubled
        dirty[120] = 380.0; dirty[121] = 820.0 // ectopic: short-long pair
        dirty[200] = 3000.0             // implausible
        val c = DfaAlpha1.correct(dirty)
        assertTrue("flagged ${c.artifacts}", c.artifacts in 4..6)
        // White noise at 20 ms SD never trips a 20 % (≈120 ms) threshold on its own.
        assertEquals(0, DfaAlpha1.correct(clean).artifacts)
        val a0 = DfaAlpha1.alpha1(clean)!!; val a1 = DfaAlpha1.alpha1(c.rr)!!
        assertEquals(a0, a1, 0.1)
    }

    @Test fun trackerWaitsForAFullWindowThenReportsZones() {
        val t = DfaTracker(stepSec = 5.0)
        val rr = white(400, 9).map { it.toInt() }
        var last: DfaTracker.Result? = null
        var firstReliableAt = -1
        rr.forEachIndexed { i, v ->
            t.add(listOf(v))?.let { last = it; if (it.reliable && firstReliableAt < 0) firstReliableAt = i }
        }
        // ~600 ms beats: a 120 s window needs ~180+ beats before the first reliable value.
        assertTrue("first reliable at beat $firstReliableAt", firstReliableAt in 170..230)
        val r = last!!
        assertTrue(r.reliable); assertNotNull(r.alpha1)
        // White noise ≈ 0.5: at or above the anaerobic cut-off region.
        assertTrue(r.zone == DfaZone.ABOVE_ANAEROBIC_THRESHOLD || r.zone == DfaZone.BETWEEN_THRESHOLDS)
        assertTrue(r.beats in 180..215)
    }

    @Test fun trackerWithholdsWhenArtifactsExceedLimit() {
        val t = DfaTracker()
        val rr = white(400, 11).map { it.toInt() }.toMutableList()
        for (i in rr.indices step 10) rr[i] = 1500 // 10 % artifacts
        var last: DfaTracker.Result? = null
        rr.forEach { v -> t.add(listOf(v))?.let { last = it } }
        assertFalse(last!!.reliable)
        assertNull(last!!.zone)
        assertTrue(last!!.artifactPct > 5.0)
    }

    @Test fun zonesFollowConfigurableThresholds() {
        val t = DfaTracker(aerobicThreshold = 0.75, anaerobicThreshold = 0.5)
        brown(400, 5).forEach { t.add(listOf(it.toInt())) }
        val r = t.compute()
        assertEquals(DfaZone.BELOW_AEROBIC_THRESHOLD, r.zone) // ~1.5, easy
        t.aerobicThreshold = 2.0; t.anaerobicThreshold = 1.8
        assertEquals(DfaZone.ABOVE_ANAEROBIC_THRESHOLD, t.compute().zone)
    }
}
