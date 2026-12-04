package xyz.haribuilds.governor.physio

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Detrended fluctuation analysis, short-term exponent (alpha1), from RR intervals.
 *
 * alpha1 near 1.0 at easy effort falls with intensity; ~0.75 marks the aerobic
 * threshold (first ventilatory threshold, where carbohydrate's share of fuel starts
 * climbing) and ~0.5 the anaerobic threshold (Rogers et al. 2021, Gronwald et al.).
 * The cut-offs are configurable because they vary between people and should be
 * checked against each runner's own data (or a lab test).
 *
 * Pure Kotlin so it is unit tested; the app feeds it beats from the strap.
 */
object DfaAlpha1 {
    /** Box sizes for alpha1 (short-term scaling), in beats. */
    const val MIN_BOX = 4
    const val MAX_BOX = 16

    /**
     * alpha1 of an (already artifact-corrected) RR series in ms, or null if the series
     * is too short or has no variability.
     */
    fun alpha1(rr: DoubleArray, minBox: Int = MIN_BOX, maxBox: Int = MAX_BOX): Double? {
        if (rr.size < maxBox * 4) return null
        val mean = rr.average()
        // Integrated, mean-centred profile.
        val y = DoubleArray(rr.size)
        var acc = 0.0
        for (i in rr.indices) { acc += rr[i] - mean; y[i] = acc }

        val logN = ArrayList<Double>(); val logF = ArrayList<Double>()
        for (n in minBox..maxBox) {
            val f = fluctuation(y, n) ?: continue
            if (f <= 0.0) continue
            logN += ln(n.toDouble()); logF += ln(f)
        }
        if (logN.size < 3) return null
        return slope(logN.toDoubleArray(), logF.toDoubleArray())
    }

    /** RMS of residuals after a least-squares line is removed from each non-overlapping box of n points. */
    private fun fluctuation(y: DoubleArray, n: Int): Double? {
        val boxes = y.size / n
        if (boxes < 2) return null
        // x = 0..n-1 is the same in every box, so its sums are fixed.
        val sx = n * (n - 1) / 2.0
        val sxx = (n - 1) * n * (2 * n - 1) / 6.0
        val denom = n * sxx - sx * sx
        var sumSq = 0.0
        for (b in 0 until boxes) {
            val o = b * n
            var sy = 0.0; var sxy = 0.0
            for (k in 0 until n) { val v = y[o + k]; sy += v; sxy += k * v }
            val m = (n * sxy - sx * sy) / denom
            val c = (sy - m * sx) / n
            for (k in 0 until n) { val r = y[o + k] - (m * k + c); sumSq += r * r }
        }
        return sqrt(sumSq / (boxes * n))
    }

    private fun slope(x: DoubleArray, y: DoubleArray): Double {
        val mx = x.average(); val my = y.average()
        var num = 0.0; var den = 0.0
        for (i in x.indices) { num += (x[i] - mx) * (y[i] - my); den += (x[i] - mx) * (x[i] - mx) }
        return num / den
    }

    data class Corrected(val rr: DoubleArray, val artifacts: Int) {
        val artifactPct: Double get() = if (rr.isEmpty()) 0.0 else 100.0 * artifacts / rr.size
    }

    /**
     * Flags beats that differ from the local median (of [halfWidth] beats either side) by more than
     * [threshold] (0.20 = 20 %), or fall outside a plausible 250–2000 ms, and replaces each with that median.
     * This is a simple stand-in for Kubios-style correction: a missed beat (RR doubled) or an ectopic
     * beat (short-long pair) would otherwise dominate the small boxes and push alpha1 around.
     */
    fun correct(rr: DoubleArray, threshold: Double = 0.20, halfWidth: Int = 5): Corrected {
        val out = rr.copyOf()
        var flagged = 0
        for (i in rr.indices) {
            val lo = maxOf(0, i - halfWidth); val hi = minOf(rr.size - 1, i + halfWidth)
            val neigh = (lo..hi).filter { it != i }.map { rr[it] }.sorted()
            if (neigh.isEmpty()) continue
            val med = median(neigh)
            val v = rr[i]
            if (v < 250 || v > 2000 || abs(v - med) > threshold * med) { out[i] = med; flagged++ }
        }
        return Corrected(out, flagged)
    }

    private fun median(sorted: List<Double>): Double {
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
    }
}

/** Where alpha1 puts the runner, given the two configurable cut-offs. */
enum class DfaZone { BELOW_AEROBIC_THRESHOLD, BETWEEN_THRESHOLDS, ABOVE_ANAEROBIC_THRESHOLD }

/**
 * Rolling alpha1 over the last [windowSec] seconds of beats, recomputed every [stepSec].
 * Results are withheld (reliable=false) when artifacts exceed [maxArtifactPct] or the
 * window holds too few beats: per the PRD, bad data means silence, not a guess.
 */
class DfaTracker(
    var aerobicThreshold: Double = 0.75,
    var anaerobicThreshold: Double = 0.50,
    val windowSec: Double = 120.0,
    val stepSec: Double = 5.0,
    val maxArtifactPct: Double = 5.0,
    val minBeats: Int = 100,
) {
    data class Result(
        val alpha1: Double?,
        val beats: Int,
        val artifactPct: Double,
        val meanRrMs: Double,
        val reliable: Boolean,
        val zone: DfaZone?,
    )

    private val beats = ArrayDeque<Pair<Double, Double>>() // (end time s, rr ms)
    private var clock = 0.0
    private var nextAt = 0.0

    /** Add beats in arrival order. Returns a new result when a step boundary is crossed, else null. */
    fun add(rrMs: Iterable<Int>): Result? {
        for (r in rrMs) {
            clock += r / 1000.0
            beats.addLast(clock to r.toDouble())
        }
        while (beats.isNotEmpty() && beats.first().first < clock - windowSec) beats.removeFirst()
        if (clock < nextAt) return null
        nextAt = clock + stepSec
        return compute()
    }

    fun compute(): Result {
        val raw = beats.map { it.second }.toDoubleArray()
        if (raw.size < minBeats || clock < windowSec * 0.9) {
            return Result(null, raw.size, 0.0, raw.average().takeIf { raw.isNotEmpty() } ?: 0.0, false, null)
        }
        val c = DfaAlpha1.correct(raw)
        val a = DfaAlpha1.alpha1(c.rr)
        val reliable = a != null && c.artifactPct <= maxArtifactPct
        val zone = if (!reliable) null else when {
            a!! >= aerobicThreshold -> DfaZone.BELOW_AEROBIC_THRESHOLD
            a > anaerobicThreshold -> DfaZone.BETWEEN_THRESHOLDS
            else -> DfaZone.ABOVE_ANAEROBIC_THRESHOLD
        }
        return Result(a, raw.size, c.artifactPct, c.rr.average(), reliable, zone)
    }

    fun reset() { beats.clear(); clock = 0.0; nextAt = 0.0 }
}
