package xyz.haribuilds.governor.gfdi

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Replays a scripted strap through the handshake, using OpenRD's captured strap frames where they exist. */
class Hrm600SessionTest {
    private val s = Hrm600Session()
    private fun h(x: String) = Gfdi.unhex(x)
    private fun msg(bytes: ByteArray) = (Gfdi.parse(bytes) as Gfdi.Parsed.Ok).msg
    private fun sends(out: List<Hrm600Session.Out>) = out.filterIsInstance<Hrm600Session.Out.Send>().map { it.gfdi }
    private fun strapCompact(kind: Int, seq: Int, counter: Int, payload: String) = msg(Gfdi.compact(kind, seq, counter, h(payload)))

    @Test fun fullHandshake() {
        // 1. DEVICE_INFORMATION (body content irrelevant to us) -> captured ACK.
        var out = s.onMessage(msg(Gfdi.build(Gfdi.DEVICE_INFORMATION, h("9700b811"))))
        assertArrayEquals(Hrm600.DEVICE_INFO_ACK, sends(out).single())
        // Strap repeats it until ACKed: we ACK again, state unchanged.
        out = s.onMessage(msg(Gfdi.build(Gfdi.DEVICE_INFORMATION, h("9700b811"))))
        assertEquals(1, sends(out).size)
        assertEquals(Hrm600Session.State.WAIT_PREAMBLE, s.state)

        // No capabilities request may go out before the preamble.
        assertTrue(sends(s.tick()).isEmpty())

        // 2. Preamble 0x8132 -> the three captured frames, in order.
        out = s.onMessage(strapCompact(0x32, 1, 0x1234, ""))
        assertEquals(Hrm600.AFTER_PREAMBLE.map(Gfdi::hex), sends(out).map(Gfdi::hex))

        // 3. Core FeatureCapabilitiesResponse ("Running supported") -> status ACK + core ready.
        out = s.onMessage(strapCompact(0x3A, 1, 0x01e9, "6a204a1e10018201021001ca01080a02080112020801da01090a070a059b81e18b01"))
        assertEquals(Hrm600.AFTER_CAPABILITIES.map(Gfdi::hex), sends(out).map(Gfdi::hex))
        assertEquals(Hrm600Session.State.WAIT_STRAP_SUBSCRIBE, s.state)

        // 4. Strap asks for 22+23 -> we answer with RESPONSE kind, echoing its counter, then subscribe 20+21.
        out = s.onMessage(strapCompact(0x39, 5, 0x0abc, "f2010a0a080a0208160a020817"))
        val (resp, sub) = sends(out).map(::msg)
        assertEquals(0x3A, resp.kind); assertEquals(0x0abc, resp.counter)
        assertEquals("f2011212100a060800120208160a06080012020817", Gfdi.hex(resp.payload))
        assertEquals(0x39, sub.kind)
        assertEquals("f2010a0a080a0208140a020815", Gfdi.hex(sub.payload))

        // 5. Strap SUCCESS for 20+21 -> activity start, then type 23 every tick.
        out = s.onMessage(strapCompact(0x3A, 2, sub.counter, "f2011212100a060800120208140a06080012020815"))
        assertEquals("f2010d1a0b0816ba3f06080110001800", Gfdi.hex(msg(sends(out).single()).payload))
        assertEquals(Hrm600Session.State.STREAMING, s.state)
        s.speedMps = 3.0
        val t23 = msg(sends(s.tick()).single())
        assertEquals(0x39, t23.kind)
        assertEquals(Gfdi.hex(Hrm600.algorithmInput(3.0, 0.0)), Gfdi.hex(t23.payload))
    }

    /** Retail HRM 600, 2026-12-04: capabilities response came as chunked kind 0x2C, resent every 5 s. */
    @Test fun chunkedCapabilitiesResponseFromRealStrap() {
        s.onMessage(msg(Gfdi.build(Gfdi.DEVICE_INFORMATION, h("9700ff1100000000080208020748524d203630300748524d20363030000000"))))
        s.onMessage(strapCompact(0x32, 1, 0x000f, "000000000400008010029402ba01"))
        // Status ACKs of our frames: ignored.
        assertTrue(sends(s.onMessage(strapCompact(0x00, 0, 0x13ba, "00"))).isEmpty())
        assertTrue(sends(s.onMessage(strapCompact(0x00, 1, 0x13c1, "00e9010000"))).isEmpty())
        val caps = "0000000022000000220000006a204a1e10018201021001ca01080a02080112020801da01090a070a05d7a9e18b08"
        val m = strapCompact(0x2C, 2, 0x01e9, caps)
        assertEquals("6a204a1e10018201021001ca01080a02080112020801da01090a070a05d7a9e18b08", Gfdi.hex(m.payload))
        var out = s.onMessage(m)
        assertEquals(Hrm600.AFTER_CAPABILITIES.map(Gfdi::hex), sends(out).map(Gfdi::hex))
        assertEquals(Hrm600Session.State.WAIT_STRAP_SUBSCRIBE, s.state)
        // A resend gets one more ACK, not another core-ready trigger.
        out = s.onMessage(m)
        assertEquals(listOf(Gfdi.hex(Hrm600.AFTER_CAPABILITIES[0])), sends(out).map(Gfdi::hex))
    }

    @Test fun chunkedSubscribeRequestIsUnderstood() {
        s.onMessage(msg(Gfdi.build(Gfdi.DEVICE_INFORMATION, ByteArray(0))))
        s.onMessage(strapCompact(0x32, 1, 1, ""))
        s.onMessage(strapCompact(0x3A, 1, 0x01e9, "6a0100"))
        val out = s.onMessage(strapCompact(0x2B, 4, 0x0abc, "000000000d0000000d000000f2010a0a080a0208160a020817"))
        val (resp, sub) = sends(out).map(::msg)
        assertEquals(0x0abc, resp.counter)
        assertEquals("f2011212100a060800120208160a06080012020817", Gfdi.hex(resp.payload))
        assertEquals("f2010a0a080a0208140a020815", Gfdi.hex(sub.payload))
    }

    @Test fun subscribesEvenIfStrapNeverAsksFor22And23() {
        s.onMessage(msg(Gfdi.build(Gfdi.DEVICE_INFORMATION, ByteArray(0))))
        s.onMessage(strapCompact(0x32, 1, 1, ""))
        s.onMessage(strapCompact(0x3A, 1, 0x01e9, "6a0100"))
        repeat(2) { assertTrue(sends(s.tick()).isEmpty()) }
        val sub = msg(sends(s.tick()).single())
        assertEquals("f2010a0a080a0208140a020815", Gfdi.hex(sub.payload))
    }

    @Test fun resubscribesThreeTimesThenGivesUp() {
        s.onMessage(msg(Gfdi.build(Gfdi.DEVICE_INFORMATION, ByteArray(0))))
        s.onMessage(strapCompact(0x32, 1, 1, ""))
        s.onMessage(strapCompact(0x3A, 1, 0x01e9, "6a0100"))
        val subs = (1..40).sumOf { s.tick().count { it is Hrm600Session.Out.Send } }
        assertEquals(3, subs)
    }

    @Test fun runningNotificationSurfaces() {
        val note = Pb.Writer().varint(1, 21).msg(Hrm600.EXT_RUNNING, Pb.Writer().msg(1, Pb.Writer().varint(2, 250)))
        val payload = Pb.Writer().msg(Hrm600.SMART_EVENT_SHARING, Pb.Writer().msg(3, note)).build()
        val out = s.onMessage(msg(Gfdi.compact(0x39, 3, 9, payload)))
        assertEquals(250, out.filterIsInstance<Hrm600Session.Out.Running>().single().d.groundContactMs)
    }

    /** The strap resent every notification until ACKed. Real type 21 frame (standing still) from 2026-12-04. */
    @Test fun strapNotificationsAreAckedLikeTheStrapAcksUs() {
        val m = strapCompact(0x2B, 8, 0x0013, "000000002700000027000000" +
            "f201241a220a0115b23f1c0a1408001000180020002800300038004000480a500012040800103c")
        val out = s.onMessage(m)
        val ack = msg(sends(out).single())
        assertEquals(0x00, ack.kind)
        assertEquals("c1130013000000", Gfdi.hex(ack.body))
        val d = out.filterIsInstance<Hrm600Session.Out.Running>().single().d
        assertEquals(0, d.groundContactMs); assertEquals(10L, d.stepCount); assertEquals(false, d.walking)
        assertEquals(3.75, d.distanceM!!, 1e-9)
        // A chunked response (e.g. the resent subscribe SUCCESS) gets the 0x13C2 ack.
        val r = s.onMessage(strapCompact(0x2C, 6, 0x0301, "000000001500000015000000f2011212100a060800120208140a06080012020815"))
        assertEquals("c2130001030000", Gfdi.hex(msg(sends(r).first()).body))
    }
}
