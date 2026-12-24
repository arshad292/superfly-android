package app.superfly

import kotlinx.coroutines.channels.Channel
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit

sealed interface LiveEvent {
    data class Ready(val resumed: Boolean) : LiveEvent
    class Audio(val pcm: ByteArray) : LiveEvent
    data class UserSaid(val text: String) : LiveEvent
    data class ModelSaid(val text: String) : LiveEvent
    data class ToolCall(val id: String, val name: String, val args: JSONObject) : LiveEvent
    data class ToolCancelled(val ids: Set<String>) : LiveEvent
    data object Interrupted : LiveEvent
    data object TurnComplete : LiveEvent
    data object Reconnecting : LiveEvent

    /** The session is over. [reason] is Gemini's own explanation, or null if it was never reached. */
    data class Closed(val reason: String?) : LiveEvent
}

/** One client for the whole app, as OkHttp advises. */
internal val http: OkHttpClient by lazy { OkHttpClient.Builder().pingInterval(15, TimeUnit.SECONDS).build() }

/** One Gemini Live session over a WebSocket, resumed across dropped connections. */
class LiveClient(private val endpoint: String, private val apiKey: String) {
    val events = Channel<LiveEvent>(Channel.UNLIMITED)

    private var setup = json()
    private var context = ""
    private var connection: Connection? = null
    private var resumeHandle: String? = null
    private var failures = 0
    private var closed = false

    /** What the user says or types while there's no connection. It's sent as soon as there is one. */
    private val early = ArrayDeque<String>()

    /** [context] is what Gemini should know before it hears the first request. */
    @Synchronized
    fun connect(setup: JSONObject, context: String) {
        this.setup = setup
        this.context = context
        open()
    }

    fun sendAudio(pcm: ByteArray, size: Int) =
        say("audio", json("data" to pcm.toByteString(0, size).base64(), "mimeType" to "audio/pcm;rate=16000"))

    fun sendText(text: String) = say("text", text)

    fun sendAudioEnd() = say("audioStreamEnd", true)

    /** Drops the frame if the network is behind, since a late picture of the screen is misleading. */
    @Synchronized
    fun sendFrame(jpeg: ByteArray): Boolean {
        val socket = connection?.takeIf { it.ready }?.socket ?: return false
        if (socket.queueSize() > 200_000) return false
        return socket.send(input("video", json("data" to jpeg.toByteString().base64(), "mimeType" to "image/jpeg")))
    }

    @Synchronized
    fun sendToolResponse(call: LiveEvent.ToolCall, response: JSONObject) {
        val answer = json("id" to call.id, "name" to call.name, "response" to response)
        val message = json("toolResponse" to json("functionResponses" to jsonArray(answer)))
        connection?.takeIf { it.ready }?.socket?.send(message.toString())
    }

    @Synchronized
    fun close() {
        closed = true
        connection?.socket?.close(1000, null)
        connection = null
        early.clear()
    }

    @Synchronized
    private fun say(kind: String, value: Any) {
        val message = input(kind, value)
        val ready = connection?.takeIf { it.ready }
        when {
            ready != null -> ready.socket?.send(message)
            closed -> return
            else -> {
                if (early.size == MAX_EARLY) early.removeFirst()
                early.addLast(message)
            }
        }
    }

    private fun input(kind: String, value: Any) = json("realtimeInput" to json(kind to value)).toString()

    @Synchronized
    private fun open() {
        if (closed) return
        val next = Connection(resumeHandle)
        connection = next
        val request = Request.Builder().url("$endpoint?key=${URLEncoder.encode(apiKey, "UTF-8")}").build()
        next.socket = http.newWebSocket(request, next)
    }

    private fun onLost(from: Connection, reason: String?, retryable: Boolean) {
        val wait = synchronized(this) {
            if (closed || from !== connection) return
            connection = null
            if (!retryable || resumeHandle == null || failures == RETRY_AFTER_MS.size) {
                closed = true
                events.trySend(LiveEvent.Closed(reason))
                return
            }
            events.trySend(LiveEvent.Reconnecting)
            RETRY_AFTER_MS[failures++]
        }
        // OkHttp's reader thread is done with this socket, so it can wait here. The lock is not held.
        Thread.sleep(wait)
        open()
    }

    private inner class Connection(private val handle: String?) : WebSocketListener() {
        @Volatile var socket: WebSocket? = null
        @Volatile var ready = false

        override fun onOpen(webSocket: WebSocket, response: Response) {
            val message = JSONObject(setup.toString())
                .put("sessionResumption", if (handle == null) json() else json("handle" to handle))
            webSocket.send(json("setup" to message).toString())
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = JSONObject(text)
            message.optJSONObject("sessionResumptionUpdate")?.let {
                if (it.optBoolean("resumable")) resumeHandle = it.optString("newHandle").ifEmpty { resumeHandle }
            }
            if (message.has("setupComplete")) onReady(webSocket)
            parseServerMessage(message).forEach { events.trySend(it) }
        }

        private fun onReady(webSocket: WebSocket) = synchronized(this@LiveClient) {
            // The context goes first. Sent any later, it would interrupt Gemini's answer.
            if (handle == null) webSocket.send(contextMessage(context))
            early.forEach(webSocket::send)
            early.clear()
            socket = webSocket
            ready = true
            failures = 0
            events.trySend(LiveEvent.Ready(resumed = handle != null))
        }

        private fun contextMessage(text: String): String {
            val turn = json("role" to "user", "parts" to jsonArray(json("text" to text)))
            return json("clientContent" to json("turns" to jsonArray(turn), "turnComplete" to false)).toString()
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            // 1007 and 1008 are Gemini refusing the request, such as for a bad key. Retrying won't help.
            onLost(this, reason.ifEmpty { "code $code" }, retryable = code != 1007 && code != 1008)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
            onLost(this, response?.let { "HTTP ${it.code}" }, retryable = response == null)
    }

    private companion object {
        val RETRY_AFTER_MS = longArrayOf(100, 500, 1_000, 2_000, 4_000)
        const val MAX_EARLY = 750 // 15 seconds of speech
    }
}

internal fun parseServerMessage(message: JSONObject): List<LiveEvent> = buildList {
    message.optJSONObject("serverContent")?.let { content ->
        if (content.optBoolean("interrupted")) add(LiveEvent.Interrupted)
        content.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }
            ?.let { add(LiveEvent.UserSaid(it)) }
        content.optJSONObject("modelTurn")?.optJSONArray("parts").objects().forEach { part ->
            part.optJSONObject("inlineData")?.takeIf { it.optString("mimeType").startsWith("audio/pcm") }
                ?.let { add(LiveEvent.Audio(Base64.getDecoder().decode(it.getString("data")))) }
        }
        content.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }
            ?.let { add(LiveEvent.ModelSaid(it)) }
        if (content.optBoolean("turnComplete")) add(LiveEvent.TurnComplete)
    }
    message.optJSONObject("toolCall")?.optJSONArray("functionCalls").objects().forEach {
        add(LiveEvent.ToolCall(it.getString("id"), it.getString("name"), it.optJSONObject("args") ?: json()))
    }
    message.optJSONObject("toolCallCancellation")?.let {
        add(LiveEvent.ToolCancelled(it.optJSONArray("ids").strings().toSet()))
    }
}
