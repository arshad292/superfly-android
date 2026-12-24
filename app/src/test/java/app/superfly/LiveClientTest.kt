package app.superfly

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class LiveClientTest {
    private val server = MockWebServer()
    private val received = LinkedBlockingQueue<JSONObject>()
    private val sockets = LinkedBlockingQueue<WebSocket>()

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.close()

    private fun acceptConnection() = server.enqueue(
        MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = sockets.put(webSocket)
            override fun onMessage(webSocket: WebSocket, text: String) = received.put(JSONObject(text))
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }
        }).build(),
    )

    private fun client() = LiveClient(server.url("/live").toString().replace("http", "ws"), "k&y")
    private fun LiveClient.connect() = connect(json("model" to "models/m"), "a screen")

    private fun next(): JSONObject = received.poll(5, TimeUnit.SECONDS)!!
    private fun socket(): WebSocket = sockets.poll(5, TimeUnit.SECONDS)!!
    private fun JSONObject.typed(): String = getJSONObject("realtimeInput").getString("text")
    private fun LiveClient.nextEvent() = runBlocking { withTimeout(5_000) { events.receive() } }

    @Test fun `sends the setup, then the context, then what was said before it could be heard`() {
        acceptConnection()
        val client = client()
        client.sendText("open")
        client.connect()
        client.sendText("settings")
        assertEquals("models/m", next().getJSONObject("setup").getString("model"))
        assertEquals("k&y", server.takeRequest().url.queryParameter("key"))
        assertNull("Gemini has to accept the setup first", received.poll(200, TimeUnit.MILLISECONDS))

        socket().send("""{"setupComplete":{}}""")
        assertEquals(LiveEvent.Ready(resumed = false), client.nextEvent())
        val context = next().getJSONObject("clientContent")
        assertFalse("The context isn't a request, so it mustn't end the turn", context.getBoolean("turnComplete"))
        assertTrue("a screen" in context.toString())
        assertEquals("open", next().typed())
        assertEquals("settings", next().typed())
        client.sendText("please")
        assertEquals("please", next().typed())
        client.close()
    }

    @Test fun `resumes after a drop, keeping what was said meanwhile`() {
        acceptConnection()
        acceptConnection()
        val client = client()
        client.connect()
        next()
        val first = socket()
        first.send("""{"setupComplete":{}}""")
        next()
        first.send("""{"sessionResumptionUpdate":{"newHandle":"h1","resumable":true}}""")
        first.close(1011, "going away")

        assertEquals(LiveEvent.Ready(resumed = false), client.nextEvent())
        assertEquals(LiveEvent.Reconnecting, client.nextEvent())
        client.sendText("still there?")
        assertEquals("h1", next().getJSONObject("setup").getJSONObject("sessionResumption").getString("handle"))
        socket().send("""{"setupComplete":{}}""")
        assertEquals(LiveEvent.Ready(resumed = true), client.nextEvent())
        assertEquals("Gemini still has the context, so only the words follow", "still there?", next().typed())
        client.close()
    }

    @Test fun `tool responses for a dropped connection are not sent to the next one`() {
        acceptConnection()
        val client = client()
        client.connect()
        next()
        client.sendToolResponse(LiveEvent.ToolCall("1", "tap", json()), json("result" to "Tapped"))
        socket().send("""{"setupComplete":{}}""")
        assertTrue(next().has("clientContent"))
        assertNull(received.poll(200, TimeUnit.MILLISECONDS))
        client.close()
    }

    @Test fun `a rejected key ends the session with Gemini's reason`() {
        acceptConnection()
        val client = client()
        client.connect()
        next()
        socket().close(1007, "API key not valid.")
        assertEquals(LiveEvent.Closed("API key not valid."), client.nextEvent())
    }

    @Test fun `parses audio, captions and tool calls`() {
        val content = parseServerMessage(
            JSONObject(
                """{"serverContent":{"modelTurn":{"parts":[{"inlineData":
                {"mimeType":"audio/pcm;rate=24000","data":"AQID"}}]},
                "outputTranscription":{"text":"Hi"},"turnComplete":true}}""",
            ),
        )
        assertArrayEquals(byteArrayOf(1, 2, 3), (content[0] as LiveEvent.Audio).pcm)
        assertEquals(LiveEvent.ModelSaid("Hi"), content[1])
        assertEquals(LiveEvent.TurnComplete, content[2])

        val call = parseServerMessage(
            JSONObject("""{"toolCall":{"functionCalls":[{"id":"1","name":"tap","args":{"id":4}}]}}"""),
        ).single() as LiveEvent.ToolCall
        assertEquals("tap", call.name)
        assertEquals(4, call.args.getInt("id"))
        assertFalse(call.args.has("needs_review"))
        assertTrue(parseServerMessage(JSONObject("""{"usageMetadata":{}}""")).isEmpty())
    }
}
