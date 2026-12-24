package app.superfly

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class ApiKeyTest {
    private val server = MockWebServer()

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.close()

    private fun problem(code: Int, body: String): String? {
        server.enqueue(MockResponse(code = code, body = body))
        return runBlocking { ApiKey.problemWith("a-key", server.url("/model").toString()) }
    }

    @Test fun `passes on Google's reason for refusing a key`() {
        val answer = """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key."}}"""
        assertEquals("API key not valid. Please pass a valid API key.", problem(400, answer))
        assertEquals("a-key", server.takeRequest().headers["x-goog-api-key"])
    }

    @Test fun `accepts a good key, and one that can't be checked`() {
        assertNull(problem(200, """{"name":"models/gemini-live-1"}"""))
        assertNull("Google having a bad day isn't the key's fault", problem(503, ""))
        assertEquals("HTTP 403", problem(403, "<html>not json</html>"))
        server.close()
        assertNull(runBlocking { ApiKey.problemWith("a-key", "http://localhost:1/model") })
    }
}
