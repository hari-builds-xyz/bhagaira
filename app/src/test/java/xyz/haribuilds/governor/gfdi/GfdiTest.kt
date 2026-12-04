package xyz.haribuilds.governor.gfdi

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Test vectors are frames captured by OpenRD from a real HRM 600 / fenix 8 pair. */
class GfdiTest {
    private fun h(s: String) = Gfdi.unhex(s)

    @Test fun crcCheckValue() {
        // CRC-16/ARC check value: confirms the nibble table is reflected 0xA001, init 0.
        assertEquals(0xBB3D, Gfdi.crc("123456789".toByteArray()))
    }

    @Test fun capturedFramesHaveValidCrc() {
        val frames = Hrm600.AFTER_PREAMBLE + Hrm600.AFTER_CAPABILITIES + listOf(Hrm600.DEVICE_INFO_ACK)
        for (f in frames) {
            val p = Gfdi.parse(f)
            assertTrue("${Gfdi.hex(f)}: $p", p is Gfdi.Parsed.Ok)
        }
    }

    @Test fun capabilitiesRequestFields() {
        val m = (Gfdi.parse(Hrm600.AFTER_PREAMBLE[2]) as Gfdi.Parsed.Ok).msg
        assertTrue(m.isCompact)
        assertEquals(0x39, m.kind); assertEquals(1, m.seq); assertEquals(0x01e9, m.counter)
        assertEquals("6a12421010018201021000d20100ca0100da0100", Gfdi.hex(m.payload))
    }

    @Test fun buildCompactRoundTrip() {
        val payload = h("6a12421010018201021000d20100ca0100da0100")
        assertArrayEquals(Hrm600.AFTER_PREAMBLE[2], Gfdi.compact(0x39, 1, 0x01e9, payload))
    }

    @Test fun badCrcRejected() {
        val f = Hrm600.AFTER_PREAMBLE[0].clone(); f[4] = (f[4] + 1).toByte()
        assertTrue(Gfdi.parse(f) is Gfdi.Parsed.Bad)
    }

    @Test fun cobsRoundTripRandom() {
        val r = Random(42)
        for (n in listOf(0, 1, 2, 19, 253, 254, 255, 300, 600)) repeat(20) {
            val data = ByteArray(n) { if (r.nextInt(5) == 0) 0 else r.nextInt(1, 256).toByte() }
            val enc = Cobs.encode(data)
            assertEquals(0, enc.first().toInt()); assertEquals(0, enc.last().toInt())
            assertEquals(0, enc.drop(1).dropLast(1).count { it == 0.toByte() })
            assertArrayEquals("n=$n", data, Cobs.decode(enc))
        }
    }

    @Test fun cobsKnownVector() {
        assertArrayEquals(h("00 03 11 22 02 33 00"), Cobs.encode(h("11 22 00 33")))
        assertNull(Cobs.decode(h("03 11 22 00")))
    }

    @Test fun reassemblerAcrossArbitraryChunks() {
        val msgs = listOf(Hrm600.DEVICE_INFO_ACK) + Hrm600.AFTER_PREAMBLE
        val stream = msgs.map { Cobs.encode(it) }.reduce { a, b -> a + b }
        val r = Random(7)
        repeat(50) {
            val ra = Cobs.Reassembler()
            val got = mutableListOf<ByteArray>()
            var i = 0
            while (i < stream.size) { val n = r.nextInt(1, 20).coerceAtMost(stream.size - i); got += ra.feed(stream.copyOfRange(i, i + n)); i += n }
            assertEquals(msgs.size, got.size)
            msgs.zip(got).forEach { (a, b) -> assertArrayEquals(a, b) }
        }
    }

    @Test fun subscribePayloadsMatchCaptures() {
        assertEquals("f2010a0a080a0208140a020815", Gfdi.hex(Hrm600.subscribeRequest(20, 21)))
        assertEquals("f2011212100a060800120208160a06080012020817", Gfdi.hex(Hrm600.subscribeSuccess(listOf(22, 23))))
    }

    @Test fun algorithmInputMatchesCapture() {
        assertEquals("f201141a120817c23f0d088006120 80d0000000010b817".replace(" ", ""),
            Gfdi.hex(Hrm600.algorithmInput(3.0, 0.0)))
    }

    @Test fun classifyStrapSubscribeAndResponse() {
        val req = Hrm600.classify(h("f2010a0a080a0208160a020817"))
        assertEquals(Hrm600.Smart.SubscribeRequest(listOf(22, 23)), req)
        val resp = Hrm600.classify(h("f2011212100a060800120208140a06080012020815"))
        assertEquals(Hrm600.Smart.SubscribeResponse(mapOf(20 to 0, 21 to 0)), resp)
        assertTrue(Hrm600.classify(h("6a204a1e10018201021001ca01080a02080112020801da01090a070a059b81e18b01")) is Hrm600.Smart.Core)
    }

    @Test fun runningMeasurementScaling() {
        val dyn = Pb.Writer()
            .varint(1, 380)      // VO 95 mm
            .varint(2, 245)      // GCT ms
            .varint(4, 1568)     // balance 49.0 %
            .varint(5, 256)      // VR 8.0 %
            .varint(6, 1150)     // step length
            .varint(8, 2720)     // 85 strides/min -> 170 spm
            .varint(9, 1234)
            .varint(10, 0)
        val sd = Pb.Writer().varint(1, 768).varint(2, 160)
        val note = Pb.Writer().varint(1, 21).msg(Hrm600.EXT_RUNNING, Pb.Writer().msg(1, dyn).msg(2, sd))
        val payload = Pb.Writer().msg(Hrm600.SMART_EVENT_SHARING, Pb.Writer().msg(3, note)).build()
        val s = Hrm600.classify(payload) as Hrm600.Smart.Running
        assertEquals(95.0, s.d.verticalOscillationMm!!, 1e-9)
        assertEquals(245, s.d.groundContactMs)
        assertEquals(49.0, s.d.gctBalanceLeftPct!!, 1e-9)
        assertEquals(8.0, s.d.verticalRatioPct!!, 1e-9)
        assertEquals(170.0, s.d.cadenceSpm!!, 1e-9)
        assertEquals(3.0, s.d.speedMps!!, 1e-9)
        assertEquals(10.0, s.d.distanceM!!, 1e-9)
        assertEquals(false, s.d.walking)
    }
}
