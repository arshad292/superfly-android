package app.superfly

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchingTest {
    private val apps = listOf(
        "Chrome", "YouTube", "YouTube Music", "Play Store", "Google Play Books", "X", "Calculator", "Messages", "微信",
    ).map { App(it, it) }

    private fun app(wanted: String) = matchApp(apps, wanted)?.name

    @Test fun `closer matches rank first`() {
        val ranks = listOf("Display", "Display · Dark theme", "Display size", "Change display size")
            .map { matchRank(it, "display") }
        assertEquals(listOf(0, 1, 2, 3), ranks)
    }

    @Test fun `case, punctuation and spacing don't matter`() {
        assertEquals(0, matchRank("Wi‑Fi", "wi-fi"))
        assertEquals(0, matchRank("  Network & internet ", "network internet"))
    }

    @Test fun `parts of words don't match, except in scripts without spaces`() {
        assertNull(matchRank("Displayed items", "play"))
        assertNull(matchRank("Настройки", "строй"))
        assertEquals(4, matchRank("打开设置", "设置"))
        assertNull(matchRank("Anything", " … "))
    }

    @Test fun `finds the app a spoken name means`() {
        assertEquals("YouTube", app("You Tube"))
        assertEquals("YouTube", app("youtube"))
        assertEquals("Chrome", app("Google Chrome"))
        assertEquals("Calculator", app("the calculator app"))
        assertEquals("Google Play Books", app("Play Books"))
        assertEquals("微信", app("微信"))
    }

    @Test fun `doesn't open a different app when there's no match`() {
        assertNull(app("Fox News"))
        assertNull(app("Spotify"))
        assertNull(app(""))
    }

    @Test fun `a one-letter app still opens by name`() = assertTrue(app("X") == "X")
}
