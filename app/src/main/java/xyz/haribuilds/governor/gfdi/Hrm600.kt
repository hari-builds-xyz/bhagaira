package xyz.haribuilds.governor.gfdi

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * HRM 600 messages and the phone-side handshake, ported from OpenRD
 * (codeberg.org/samdumont/openrd-ble-running-dynamics, MIT, (c) 2026 Sam Dumont):
 * protocol.md and scripts/hrm600_client.py.
 *
 * Where OpenRD replays captured watch frames, so do we, byte for byte; they are
 * the only frames known to work. Later checked against a retail strap; see the chunked-frame and status-ACK
 * notes in Gfdi and Hrm600Session.
 */
object Hrm600 {
    // Smart container fields.
    const val SMART_CORE = 13
    const val SMART_EVENT_SHARING = 30

    // EventSharing alert types.
    const val ALERT_HEART_RATE = 20
    const val ALERT_RUNNING = 21
    const val ALERT_ACCESSORY = 22
    const val ALERT_ALGORITHM_INPUT = 23

    // Alert notification extension fields.
    const val EXT_HEART_RATE = 1013
    const val EXT_RUNNING = 1014
    const val EXT_ACCESSORY = 1015
    const val EXT_ALGORITHM_INPUT = 1016

    /** 5000 ACK of DEVICE_INFORMATION, captured from a fenix 8 (the identity the strap expects to see). */
    val DEVICE_INFO_ACK: ByteArray = Gfdi.unhex(
        "34008813a013009700b811a13309d85b08a00f0e66656e69782038202d2035316d6d0566656e69780838202d2035316d6d030fd7",
    )

    /** Sent in order after the strap's 0x8132 session preamble. The last is the Core FeatureCapabilitiesRequest (0x8139). */
    val AFTER_PREAMBLE: List<ByteArray> = listOf(
        "09000081ba13009de9",
        "170032801000000000000000000000028400b80000076e",
        "1c003981e9016a12421010018201021000d20100ca0100da0100ea48",
    ).map(Gfdi::unhex)

    /** Sent after the strap's Core FeatureCapabilitiesResponse: status ACK, then the 0x821e core-ready trigger. */
    val AFTER_CAPABILITIES: List<ByteArray> = listOf(
        "0d000082c21300e901000036e6",
        "08001e820800a088",
    ).map(Gfdi::unhex)

    /** Activity start (type 22, field 1015). */
    val ACTIVITY_START_PAYLOAD: ByteArray = Gfdi.unhex("f2010d1a0b0816ba3f06080110001800")

    /** EventSharing { 1: SubscribeRequest { repeated 1: Alert { 1: type } } } */
    fun subscribeRequest(vararg types: Int): ByteArray {
        val req = Pb.Writer()
        for (t in types) req.msg(1, Pb.Writer().varint(1, t.toLong()))
        return Pb.Writer().msg(SMART_EVENT_SHARING, Pb.Writer().msg(1, req)).build()
    }

    /** EventSharing { 2: SubscribeResponse { repeated 1: { 1: status=0, 2: Alert { 1: type } } } } */
    fun subscribeSuccess(types: List<Int>): ByteArray {
        val resp = Pb.Writer()
        for (t in types) resp.msg(1, Pb.Writer().varint(1, 0).msg(2, Pb.Writer().varint(1, t.toLong())))
        return Pb.Writer().msg(SMART_EVENT_SHARING, Pb.Writer().msg(2, resp)).build()
    }

    /**
     * Type 23 algorithm input, sent at ~1 Hz while running so the strap's filters do not drift.
     * EventSharing { 3: { 1: 23, 1016: { 1: speed (1/256 m/s), 2: { 1: grade (1/100 %, fixed32), 2: GPS speed (mm/s) } } } }
     */
    fun algorithmInput(speedMps: Double, gradePct: Double, gpsSpeedMps: Double = speedMps): ByteArray {
        val inputs = Pb.Writer()
            .fixed32(1, (gradePct * 100).roundToInt())
            .varint(2, (gpsSpeedMps * 1000).roundToLong().coerceAtLeast(0))
        val ext = Pb.Writer().varint(1, (speedMps * 256).roundToLong().coerceAtLeast(0)).msg(2, inputs)
        val note = Pb.Writer().varint(1, ALERT_ALGORITHM_INPUT.toLong()).msg(EXT_ALGORITHM_INPUT, ext)
        return Pb.Writer().msg(SMART_EVENT_SHARING, Pb.Writer().msg(3, note)).build()
    }

    /** One type 21 running measurement, converted to engineering units. Null fields were absent. */
    data class Dynamics(
        val verticalOscillationMm: Double? = null,
        val groundContactMs: Int? = null,
        val stanceTimePct: Double? = null,
        val gctBalanceLeftPct: Double? = null,
        val verticalRatioPct: Double? = null,
        val stepLengthMm: Int? = null,
        val cadenceSpm: Double? = null,
        val stepCount: Long? = null,
        val walking: Boolean? = null,
        val speedMps: Double? = null,
        val distanceM: Double? = null,
        val stepSpeedLossHex: String? = null,
    )

    /**
     * Type 20 HEART_RATE_MEASUREMENT (field 1013). Decoded from a retail strap on 2026-12-04: one message
     * per beat, field 1 = bpm, field 3 = that beat's RR interval in 1/1024 s (field 2 seen as 1, meaning unknown).
     * One beat per message makes this a cleaner RR source than 0x2A37, which repeats each RR in two
     * notifications.
     *
     * Field 3 uses the same 1/1024 s unit as the RR field of the standard 0x2A37 characteristic. Read as
     * milliseconds, a session's summed RR runs about 2.4 % longer than its wall-clock duration; converted,
     * the two agree. [rrMs] is converted the same way [xyz.haribuilds.governor.StrapProtocol] converts 0x2A37
     * RR; [rrRaw] keeps the strap's value.
     */
    data class Beat(val bpm: Int?, val rrMs: Int?, val rrRaw: Int?, val field2: Long?)

    /** RR in 1/1024 s to milliseconds, truncated like the 0x2A37 parser. */
    fun rrRawToMs(raw: Int): Int = raw * 1000 / 1024

    fun parseHeartRate(b: ByteArray): Beat {
        val f = Pb.parse(b) ?: return Beat(null, null, null, null)
        val raw = f.firstOrNull { it.tag == 3 }?.varint?.toInt()
        return Beat(
            f.firstOrNull { it.tag == 1 }?.varint?.toInt(),
            raw?.let(::rrRawToMs),
            raw,
            f.firstOrNull { it.tag == 2 }?.varint,
        )
    }

    /** What a Smart payload from the strap means to us. */
    sealed interface Smart {
        data class SubscribeRequest(val types: List<Int>) : Smart
        data class SubscribeResponse(val results: Map<Int, Int>) : Smart // type -> status
        data class Running(val d: Dynamics) : Smart
        data class HeartRate(val raw: ByteArray) : Smart
        data class Core(val raw: ByteArray) : Smart
        data class Other(val raw: ByteArray) : Smart
    }

    fun classify(payload: ByteArray): Smart {
        val top = Pb.parse(payload) ?: return Smart.Other(payload)
        top.firstOrNull { it.tag == SMART_CORE }?.let { return Smart.Core(it.bytes) }
        val es = top.firstOrNull { it.tag == SMART_EVENT_SHARING }?.let { Pb.parse(it.bytes) } ?: return Smart.Other(payload)
        for (f in es) when (f.tag) {
            1 -> {
                val alerts = Pb.parse(f.bytes) ?: continue
                return Smart.SubscribeRequest(alerts.filter { it.tag == 1 }.mapNotNull { a ->
                    Pb.parse(a.bytes)?.firstOrNull { it.tag == 1 }?.varint?.toInt()
                })
            }
            2 -> {
                val results = Pb.parse(f.bytes) ?: continue
                val map = mutableMapOf<Int, Int>()
                for (r in results.filter { it.tag == 1 }) {
                    val rf = Pb.parse(r.bytes) ?: continue
                    val status = rf.firstOrNull { it.tag == 1 }?.varint?.toInt() ?: continue
                    val type = rf.firstOrNull { it.tag == 2 }?.let { Pb.parse(it.bytes) }?.firstOrNull { it.tag == 1 }?.varint?.toInt() ?: continue
                    map[type] = status
                }
                return Smart.SubscribeResponse(map)
            }
            3 -> {
                val note = Pb.parse(f.bytes) ?: continue
                note.firstOrNull { it.tag == EXT_RUNNING }?.let { return Smart.Running(parseRunning(it.bytes)) }
                note.firstOrNull { it.tag == EXT_HEART_RATE }?.let { return Smart.HeartRate(it.bytes) }
            }
        }
        return Smart.Other(payload)
    }

    /** MeasurementNotification { 1: Dynamics, 2: SpeedDistance } */
    fun parseRunning(b: ByteArray): Dynamics {
        var d = Dynamics()
        val fields = Pb.parse(b) ?: return d
        fields.firstOrNull { it.tag == 1 }?.let { Pb.parse(it.bytes) }?.forEach { f ->
            d = when (f.tag) {
                1 -> d.copy(verticalOscillationMm = f.varint * 0.25)
                2 -> d.copy(groundContactMs = f.varint.toInt())
                3 -> d.copy(stanceTimePct = f.varint * 0.25)
                4 -> d.copy(gctBalanceLeftPct = f.varint / 32.0)
                5 -> d.copy(verticalRatioPct = f.varint / 32.0)
                6 -> d.copy(stepLengthMm = f.varint.toInt())
                8 -> d.copy(cadenceSpm = f.varint / 32.0 * 2)
                9 -> d.copy(stepCount = f.varint)
                10 -> d.copy(walking = f.varint != 0L)
                11 -> d.copy(stepSpeedLossHex = Gfdi.hex(f.bytes))
                else -> d
            }
        }
        fields.firstOrNull { it.tag == 2 }?.let { Pb.parse(it.bytes) }?.forEach { f ->
            d = when (f.tag) {
                1 -> d.copy(speedMps = f.varint / 256.0)
                2 -> d.copy(distanceM = f.varint / 16.0)
                else -> d
            }
        }
        return d
    }
}
