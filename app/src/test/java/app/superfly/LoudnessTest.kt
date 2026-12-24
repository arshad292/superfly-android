package app.superfly

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

class LoudnessTest {
    private fun tone(amplitude: Int): ByteArray {
        val pcm = ByteBuffer.allocate(640).order(ByteOrder.LITTLE_ENDIAN)
        repeat(320) { pcm.putShort((amplitude * sin(it * 0.17)).toInt().toShort()) }
        return pcm.array()
    }

    @Test fun `rises from silence to a raised voice`() {
        val levels = listOf(0, 300, 3_000, 30_000).map { loudness(tone(it), 640) }
        assertEquals(0f, levels.first(), 0f)
        assertEquals(1f, levels.last(), 0f)
        assertTrue("$levels", levels.zipWithNext().all { (quieter, louder) -> louder > quieter })
    }

    @Test fun `copes with nothing to measure`() = assertEquals(0f, loudness(ByteArray(0), 0), 0f)
}
