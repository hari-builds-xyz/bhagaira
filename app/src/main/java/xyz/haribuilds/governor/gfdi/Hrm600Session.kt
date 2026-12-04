package xyz.haribuilds.governor.gfdi

/**
 * Phone-side GFDI handshake with the HRM 600, as a pure state machine so it can be
 * replayed in unit tests. Feed it every decoded GFDI message from the strap and
 * call [tick] once a second; send every [Out.Send] it returns, in order.
 *
 * Sequence (OpenRD protocol.md / hrm600_client.py):
 *   strap DEVICE_INFORMATION (5024)   -> ACK 5000 (resent whenever the strap repeats it)
 *   strap preamble 0x8132             -> 3 captured frames incl. Core FeatureCapabilitiesRequest 0x8139
 *   strap Core response (kind 0x3A)   -> status ACK + 0x821E core-ready trigger
 *   strap subscribe 22+23 (0x39)      -> SUCCESS response (0x3A, echoing its counter)
 *   phone subscribe 20+21 (0x39)      -> strap SUCCESS
 *   phone activity start (type 22), then type 23 algorithm input at 1 Hz
 *   strap streams type 21 at ~1 Hz.
 * Traps: never answer with a request kind (0x39 vs 0x3A); never send capabilities before
 * the preamble; type 20 must be subscribed or type 21 stalls; starve type 23 and the
 * dynamics drift.
 */
class Hrm600Session {
    enum class State { WAIT_DEVICE_INFO, WAIT_PREAMBLE, WAIT_CAPABILITIES, WAIT_STRAP_SUBSCRIBE, WAIT_SUBSCRIBE_ACK, STREAMING }

    sealed interface Out {
        class Send(val gfdi: ByteArray, val why: String) : Out
        data class Event(val text: String) : Out
        data class Running(val d: Hrm600.Dynamics) : Out
        class HeartRate(val raw: ByteArray) : Out
    }

    var state = State.WAIT_DEVICE_INFO
        private set
    private var ticksInState = 0
    private var seq = 1
    private var counter = 0x0300
    private var subscribeAttempts = 0

    /** Speed and grade for the type 23 downlink; set from GPS + barometer when available. */
    @Volatile var speedMps = 0.0
    @Volatile var gradePct = 0.0

    private fun nextSeq(): Int { seq = if (seq >= 0x7F) 1 else seq + 1; return seq }
    private fun nextCounter(): Int { counter = (counter + 1) and 0xFFFF; return counter }

    private fun go(s: State, out: MutableList<Out>) {
        if (state != s) out += Out.Event("handshake ${state.name} -> ${s.name}")
        state = s; ticksInState = 0
    }

    private fun request(payload: ByteArray, why: String) =
        Out.Send(Gfdi.compact(Gfdi.KIND_REQUEST, nextSeq(), nextCounter(), payload), why)

    /**
     * Status ACK, as seen from a retail strap (2026-12-04) and in OpenRD's captured 0x8200 frame:
     * compact kind 0x00, counter field = 0x13C1 (acks a request) or 0x13C2 (acks a response),
     * payload = [0x00][acked counter u16 LE][0x00 0x00]. Without it the strap resends every frame.
     */
    private fun statusAck(code: Int, acked: Int) = Out.Send(
        Gfdi.compact(Gfdi.KIND_STATUS, nextSeq(), code, byteArrayOf(0, acked.toByte(), (acked shr 8).toByte(), 0, 0)),
        "ack",
    )

    fun onMessage(m: Gfdi.Message): List<Out> {
        val out = mutableListOf<Out>()
        if (m.isCompact) {
            // ACK every strap request we do not answer with a response, and every strap response.
            val answeredWithResponse = m.logicalKind == Gfdi.KIND_REQUEST && Hrm600.classify(m.payload) is Hrm600.Smart.SubscribeRequest
            when {
                m.logicalKind == Gfdi.KIND_REQUEST && !answeredWithResponse -> out += statusAck(ACK_REQUEST, m.counter)
                m.logicalKind == Gfdi.KIND_RESPONSE && m.kind == Gfdi.KIND_RESPONSE_CHUNKED &&
                    Hrm600.classify(m.payload) !is Hrm600.Smart.Core -> out += statusAck(ACK_RESPONSE, m.counter)
            }
        }
        if (!m.isCompact) {
            when (m.type) {
                Gfdi.DEVICE_INFORMATION -> {
                    out += Out.Send(Hrm600.DEVICE_INFO_ACK, "ACK device information")
                    if (state == State.WAIT_DEVICE_INFO) go(State.WAIT_PREAMBLE, out)
                }
                else -> out += Out.Event("unhandled $m")
            }
            return out
        }
        when (m.logicalKind) {
            // Status ACKs of our own frames (e.g. counter 0x13c1 acknowledging request 0x01e9): nothing to do.
            Gfdi.KIND_STATUS -> out += Out.Event("strap status ack ${Gfdi.hex(m.body)}")
            Gfdi.KIND_PREAMBLE -> {
                Hrm600.AFTER_PREAMBLE.forEachIndexed { i, f -> out += Out.Send(f, "after preamble ${i + 1}/3") }
                go(State.WAIT_CAPABILITIES, out)
            }
            Gfdi.KIND_RESPONSE -> when (val s = Hrm600.classify(m.payload)) {
                is Hrm600.Smart.Core -> {
                    out += Out.Event("capabilities response ${Gfdi.hex(m.payload)}")
                    // The strap resends the response every 5 s until ACKed; ACK each copy, trigger core-ready once.
                    if (state == State.WAIT_CAPABILITIES) {
                        Hrm600.AFTER_CAPABILITIES.forEachIndexed { i, f -> out += Out.Send(f, "after capabilities ${i + 1}/2") }
                        go(State.WAIT_STRAP_SUBSCRIBE, out)
                    } else {
                        out += Out.Send(Hrm600.AFTER_CAPABILITIES[0], "re-ACK capabilities")
                    }
                }
                is Hrm600.Smart.SubscribeResponse -> {
                    out += Out.Event("subscribe response $s")
                    val ok = s.results[Hrm600.ALERT_RUNNING] == 0 && s.results[Hrm600.ALERT_HEART_RATE] == 0
                    if (ok && state != State.STREAMING) startActivity(out)
                }
                else -> out += Out.Event("response $m")
            }
            Gfdi.KIND_REQUEST -> when (val s = Hrm600.classify(m.payload)) {
                is Hrm600.Smart.SubscribeRequest -> {
                    // Answer with the RESPONSE kind, echoing the strap's seq and counter.
                    out += Out.Send(
                        Gfdi.compact(Gfdi.KIND_RESPONSE, m.seq, m.counter, Hrm600.subscribeSuccess(s.types)),
                        "SUCCESS for strap subscribe ${s.types}",
                    )
                    if (state == State.WAIT_STRAP_SUBSCRIBE || state == State.WAIT_CAPABILITIES) subscribe(out)
                }
                is Hrm600.Smart.Running -> out += Out.Running(s.d)
                is Hrm600.Smart.HeartRate -> out += Out.HeartRate(s.raw)
                is Hrm600.Smart.Core -> out += Out.Event("core notify ${Gfdi.hex(s.raw)}")
                else -> out += Out.Event("request $m")
            }
            else -> out += Out.Event("unhandled $m")
        }
        return out
    }

    private fun subscribe(out: MutableList<Out>) {
        subscribeAttempts++
        out += request(Hrm600.subscribeRequest(Hrm600.ALERT_HEART_RATE, Hrm600.ALERT_RUNNING), "subscribe 20+21 (#$subscribeAttempts)")
        go(State.WAIT_SUBSCRIBE_ACK, out)
    }

    private fun startActivity(out: MutableList<Out>) {
        out += request(Hrm600.ACTIVITY_START_PAYLOAD, "activity start (type 22)")
        go(State.STREAMING, out)
        out += Out.Event("streaming: type 23 at 1 Hz from now on")
    }

    /** Call once a second. Handles timeouts and the type 23 downlink. */
    fun tick(): List<Out> {
        val out = mutableListOf<Out>()
        ticksInState++
        when (state) {
            // The strap's own 22/23 subscribe may not come; don't wait for it forever.
            State.WAIT_STRAP_SUBSCRIBE -> if (ticksInState >= 3) subscribe(out)
            // Resubscribe up to 3 times (PRD edge case: type 21 stalls while HR flows).
            State.WAIT_SUBSCRIBE_ACK -> if (ticksInState >= 5) {
                if (subscribeAttempts < 3) subscribe(out) else { out += Out.Event("no subscribe ACK after 3 tries"); ticksInState = 0 }
            }
            State.STREAMING -> out += request(Hrm600.algorithmInput(speedMps, gradePct), "type 23")
            else -> Unit
        }
        return out
    }

    fun reset() { state = State.WAIT_DEVICE_INFO; ticksInState = 0; subscribeAttempts = 0 }

    companion object {
        const val ACK_REQUEST = 0x13C1
        const val ACK_RESPONSE = 0x13C2
    }
}
