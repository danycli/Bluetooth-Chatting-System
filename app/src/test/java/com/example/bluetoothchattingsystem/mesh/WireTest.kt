package com.example.bluetoothchattingsystem.mesh

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WireTest {
    @Test
    fun `frames survive segmentation at every link size`() {
        val writer = SegmentWriter()
        val reader = SegmentReader()
        for (max in listOf(20, 23, 182, 244, 514)) for (size in listOf(1, 18, 19, 20, 500, 5000)) {
            val frame = Random.nextBytes(size)
            val parts = writer.split(frame, max).toList()
            assertTrue(parts.all { it.size <= max })
            val results = parts.mapNotNull { reader.accept(it) }
            assertEquals(1, results.size)
            assertArrayEquals(frame, results[0])
        }
    }

    @Test
    fun `a lost segment spoils only its own frame`() {
        val writer = SegmentWriter()
        val reader = SegmentReader()
        val broken = writer.split(ByteArray(100), 20).toList()
        broken.forEachIndexed { i, s -> if (i != 2) assertNull(reader.accept(s)) }
        val good = "fine".toByteArray()
        assertArrayEquals(good, writer.split(good, 20).toList().firstNotNullOf { reader.accept(it) })
    }

    @Test
    fun `every kind of content round-trips`() {
        val id = ContentId.new()
        val media = MediaInfo(MediaKind.VOICE, ByteArray(32) { 1 }, ByteArray(32) { 2 }, 5000, "a b.m4a", "audio/mp4", 4200, 0, 0, byteArrayOf(1, 2))
        val bodies = listOf(
            Body.Text("separator:{\"t\":\"x\"} | emoji 👩‍👩‍👧 اردو"), Body.Edit(id, "new"), Body.Delete(id), Body.Ack(id),
            Body.Read(listOf(id, ContentId.new())), Body.MediaPull(id, listOf(0..0, 5..70)), Body.MediaDone(id),
            Body.MediaGone(id), Body.LiveStop(id), Body.RoomText("tsp2", 4, "Ali", "hi")
        )
        for (body in bodies) assertEquals(body, Content.decode(Content.new(body, 99).encode()).body)
        val offer = Content.decode(Content.new(Body.MediaOffer(media), 1).encode()).body as Body.MediaOffer
        assertEquals("a b.m4a", offer.media.name)
        assertEquals(3, offer.media.chunkCount)
        assertEquals(4200, offer.media.durationMs)
    }

    @Test
    fun `random bytes never crash the decoders`() {
        val rnd = Random(7)
        repeat(20_000) {
            val bytes = rnd.nextBytes(rnd.nextInt(0, 120))
            for (decode in listOf<(ByteArray) -> Any>(Packet::decode, Content::decode, StreamPiece::decode)) {
                try { decode(bytes) } catch (_: WireException) { }
            }
        }
    }

    @Test
    fun `strangers cannot choose paths or invisible names`() {
        assertEquals("passwd", "../../etc/passwd".safeFileName())
        assertEquals("x.txt", "C:\\a\\x.txt".safeFileName())
        assertEquals("file", "..".safeFileName())
        assertEquals("Unnamed", "\u202E\n ".cleanName())
        assertEquals("ab", "ab👍".truncateUtf8(5))
    }

    @Test
    fun `lower id dials first and the other one steps in later`() {
        val low = ConnectPolicy("1111111111111111")
        val high = ConnectPolicy("9999999999999999")
        low.onSighting(Sighting("A", "9999999999999999", -50), 0)
        high.onSighting(Sighting("B", "1111111111111111", -50), 0)
        assertNotNull(low.next(0, emptySet(), emptySet(), 0))
        assertNull(high.next(0, emptySet(), emptySet(), 0))
        high.onSighting(Sighting("B", "1111111111111111", -50), 13_000)
        assertNotNull(high.next(13_000, emptySet(), emptySet(), 0))
        assertNull(high.next(13_000, setOf("1111111111111111"), emptySet(), 1))
        assertNull(low.next(0, emptySet(), emptySet(), 6))
    }

    @Test
    fun `address rotation keeps the back-off and failures slow down retries`() {
        val p = ConnectPolicy("1111111111111111")
        p.onSighting(Sighting("A", "9999999999999999", -50), 0)
        p.onFailed(p.next(0, emptySet(), emptySet(), 0)!!, 0)
        p.onSighting(Sighting("B", "9999999999999999", -50), 500)
        assertNull(p.next(500, emptySet(), emptySet(), 0))
        val again = p.next(1_000, emptySet(), emptySet(), 0)
        assertEquals("B", again?.address)
        p.onFailed(again!!, 1_000)
        assertNull(p.next(2_500, emptySet(), emptySet(), 0))
        assertNotNull(p.next(3_000, emptySet(), emptySet(), 0))
    }

    @Test
    fun `an address that was not seen lately is not dialed when its link ends`() {
        val p = ConnectPolicy("1111111111111111")
        val gone = Sighting("OLD", null, -40)
        p.onSighting(gone, 0)
        p.onSighting(Sighting("NEW", null, -60), 40_000)
        p.onLinkEnded(gone, 41_000)
        assertEquals("NEW", p.next(42_000, emptySet(), emptySet(), 0)?.address)
        p.onSighting(gone, 43_000)
        assertEquals("OLD", p.next(43_000, emptySet(), emptySet(), 0)?.address)
    }
}
