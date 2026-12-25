package ai.comma.auto.bluetooth

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hex texts are shared with the comma's script; both sides have to match them exactly. */
class BluetoothSessionTest {
    private val challenge = hex("0201101112131415161718191a1b1c1d1e1f9a85d60b9e2f0396e50d2b4bed6adc7bc03ebeec4b8ba7bd9d27c545dd564806")
    private val proof = hex("03630d24dd0a5cd8b0aecda11acbfb747f31f6b37538fc506a443eaf4bc1c89493")
    private val whole = hex(
        "100000000086f25d030a1cd4ca33519166da8fad72c823637492e2b10a3da65bbc1eea60ccf46d97acf56ec255425ecba065f2fd600480de99c1cfe8134edfdbf077",
    )
    private val part1 = hex("10000000015f377ef48d6e656a7430014b0e8154dba11331dd9b6e68d2c924b36e4da15a5695ae95585af48345a1")
    private val part2 = hex("100000000235300ed7745c1ada30e8972f98b6817dd6c124ec159b2701f3b229efc1104d1cedf8882ea781744cd6")
    private val text = """{"type":"carState","data":{"vEgo":12.5}}"""

    private fun session(key: String = KEY) = BluetoothSession(key, ByteArray(16) { it.toByte() })
    private fun ready() = session().also { it.proofFor(challenge) }
    private fun assertEnds(session: BluetoothSession, frame: ByteArray) {
        assertThrows(BluetoothLinkLost::class.java) { session.read(frame) }
    }

    @Test
    fun matchesTheSharedVectors() {
        val session = session()
        assertArrayEquals(hex("0101000102030405060708090a0b0c0d0e0f"), session.hello)
        assertArrayEquals(proof, session.proofFor(challenge))
        val first = session.read(whole)!!
        assertEquals(text to 250L, first.text to first.sentAt)
        assertNull(session.read(part1))
        val second = session.read(part2)!!
        assertEquals(text to 450L, second.text to second.sentAt)

        // The comma in the other tests speaks the same language
        val comma = CommaFrames()
        assertArrayEquals(challenge, comma.challenge(session.hello))
        assertArrayEquals(proof, comma.proof())
        assertArrayEquals(whole, comma.data(text, 250))
        assertArrayEquals(part1, comma.data(text.take(20).toByteArray(), 450, flags = 1))
    }

    @Test
    fun onlyACommaWithTheKeyGetsAnAnswer() {
        val other = session("ABCDEFGHJKMNPQRT")
        assertNull(other.proofFor(challenge))
        assertTrue(other.wrongKey)

        val session = session()
        val swapped = challenge.copyOf(18) + proof.copyOfRange(1, 33) // the phone's own proof sent back
        val oldVersion = challenge.clone().also { it[1] = 2 }
        for (bad in listOf(ByteArray(0), challenge.copyOf(49), challenge + 0, oldVersion, whole)) assertNull(session.proofFor(bad))
        assertFalse("none of these was an answer at all", session.wrongKey)
        assertNull(session.proofFor(swapped))
        for (bit in 0 until challenge.size * 8) {
            assertNull("$bit", session.proofFor(challenge.clone().also { it[bit / 8] = (it[bit / 8].toInt() xor (1 shl bit % 8)).toByte() }))
        }
        assertTrue(session.wrongKey)
        // Those can have been meant for another phone, so the right one still counts
        assertNotNull(session.proofFor(challenge))
        assertFalse(session.wrongKey)
        assertFalse(BluetoothSession(KEY).hello.contentEquals(BluetoothSession(KEY).hello))
    }

    @Test
    fun alteredRepeatedAndMissingFramesEndTheConnection() {
        for (bit in 0 until whole.size * 8) {
            val bad = whole.clone().also { it[bit / 8] = (it[bit / 8].toInt() xor (1 shl bit % 8)).toByte() }
            assertEnds(ready(), bad)
        }
        for (size in listOf(0, 1, 25, whole.size - 1)) assertEnds(ready(), whole.copyOf(size))
        assertEnds(ready().also { it.read(whole) }, whole)
        assertEnds(ready(), part1)
        assertEnds(ready().also { it.read(whole) }, part2)
        assertEnds(session(), whole) // before the handshake
        val again = BluetoothSession(KEY).also { it.proofFor(CommaFrames().challenge(it.hello)) }
        assertEnds(again, whole) // recorded in an earlier connection
        assertNull("another phone's handshake", ready().read(challenge))
    }

    @Test
    fun oddMessagesEndTheConnection() {
        fun comma(session: BluetoothSession) = CommaFrames().also { session.proofFor(it.challenge(session.hello)) }
        val flags = session()
        assertEnds(flags, comma(flags).data(byteArrayOf(1), flags = 2))
        val long = session()
        val comma = comma(long)
        repeat(8) { assertNull(long.read(comma.data(ByteArray(512), flags = 1))) }
        assertEnds(long, comma.data(byteArrayOf(1)))

        // A letter cut in two between frames
        val letters = session()
        val sender = comma(letters)
        val name = "Große Straße".toByteArray()
        assertNull(letters.read(sender.data(name.copyOf(4), flags = 1)))
        assertEquals("Große Straße", letters.read(sender.data(name.copyOfRange(4, name.size)))!!.text)
    }

    @Test
    fun oldDataIsLate() {
        assertFalse(BluetoothSession.isLate(1_500, 0))
        assertTrue(BluetoothSession.isLate(1_501, 0))
        val hour = 3_600_000L // the clocks may be 0.02% apart
        assertFalse(BluetoothSession.isLate(hour, hour - 1_500 - 720))
        assertTrue(BluetoothSession.isLate(hour, hour - 1_501 - 720))
    }
}
