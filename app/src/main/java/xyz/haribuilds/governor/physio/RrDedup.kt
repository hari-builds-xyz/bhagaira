package xyz.haribuilds.governor.physio

/**
 * The HRM 600 repeats each RR interval of the standard 0x2A37 characteristic in two
 * notifications about 0.5 s apart (seen 2026-12-04). A repeat of the same value that
 * arrives sooner than 75 % of that interval cannot be a new beat, so it is dropped.
 */
class RrDedup(private val minFraction: Double = 0.75) {
    private var lastValue = -1
    private var lastArrivalNs = Long.MIN_VALUE / 2

    fun filter(rr: List<Int>, arrivalNs: Long): List<Int> {
        if (rr.isEmpty()) return rr
        val first = rr.first()
        val gapMs = (arrivalNs - lastArrivalNs) / 1_000_000.0
        val out = if (rr.size == 1 && first == lastValue && gapMs < minFraction * first) emptyList() else rr
        if (out.isNotEmpty()) { lastValue = out.last(); lastArrivalNs = arrivalNs }
        return out
    }
}
