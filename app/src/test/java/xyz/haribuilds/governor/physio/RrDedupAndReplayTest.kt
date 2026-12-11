package xyz.haribuilds.governor.physio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class RrDedupAndReplayTest {
    @Test fun dropsTheStrapsRepeatedNotification() {
        val d = RrDedup()
        val ms = 1_000_000L
        // Pattern seen on the strap: each RR sent twice ~0.5 s apart (synthetic values).
        val seq = listOf(0L to 900, 495L to 900, 983L to 950, 1526L to 950, 2021L to 1000, 2518L to 1000, 3016L to 980)
        val kept = seq.flatMap { (t, rr) -> d.filter(listOf(rr), t * ms) }
        assertEquals(listOf(900, 950, 1000, 980), kept)
    }

    @Test fun keepsGenuineEqualBeats() {
        val d = RrDedup()
        val ms = 1_000_000L
        // Two real beats of 800 ms arrive ~800 ms apart: both kept.
        assertEquals(listOf(800, 800), listOf(0L, 810L).flatMap { d.filter(listOf(800), it * ms) })
    }

    /**
     * Replays the newest local session's per-beat RR (gfdi_hr.csv) through the tracker and prints the result.
     * RR is decoded from the logged hex, so sessions logged before the 1/1024 s fix replay correctly too.
     * Summed RR may fall short of the session's span (dropped beats, reconnects) but must not exceed it:
     * that is the signature of a unit error. Skipped when no logs are present (logs/ is git-ignored, so CI
     * never has them).
     */
    @Test fun replayLatestLocalSession() {
        val logs = File("../logs").takeIf { it.isDirectory } ?: File("logs")
        val f = logs.listFiles()?.filter { File(it, "gfdi_hr.csv").isFile }?.maxByOrNull { it.name }?.let { File(it, "gfdi_hr.csv") }
        assumeTrue("no local session logs", f != null)
        val all = f!!.readLines()
        val header = all.first().split(',')
        val tCol = header.indexOf("elapsed_ns")
        val beats = all.drop(1).mapNotNull { line ->
            val cols = line.split(',')
            val rr = rrFromHex(cols.last()) ?: return@mapNotNull null
            cols[tCol].toLong() to rr
        }
        assumeTrue("too few beats", beats.size >= 100)
        val t = DfaTracker()
        var last: DfaTracker.Result? = null
        beats.forEach { (_, v) -> t.add(listOf(v))?.let { last = it } }
        val spanS = (beats.last().first - beats.first().first) / 1e9 + beats.first().second / 1000.0
        val sumS = beats.sumOf { it.second } / 1000.0
        println("replay ${f.parentFile.name}: ${beats.size} beats, RR sum " + "%.1f s over %.1f s".format(sumS, spanS) + ", last result $last")
        assertTrue("summed RR exceeds the session span: RR unit error?", sumS <= spanS * 1.01 + 2.0)
    }

    private fun rrFromHex(hex: String): Int? {
        val b = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        return xyz.haribuilds.governor.gfdi.Hrm600.parseHeartRate(b).rrMs
    }
}
