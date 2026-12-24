package app.superfly

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * One conversation with Gemini, from tapping the bubble to ending it. All state here belongs to
 * the main thread. [onEnd] gets a message for the user, or null if they ended it themselves.
 */
class Session(
    private val service: SuperflyService,
    private val overlay: Overlay,
    apiKey: String,
    private val onEnd: (String?) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val live = LiveClient(BuildConfig.LIVE_ENDPOINT, apiKey)
    private val reader = ScreenReader(service)
    private val actions = PhoneActions(service, reader, overlay)
    private val speaker = Speaker(service)
    private val microphone = Microphone(live::sendAudio, overlay::showLevel, ::onMicrophoneBlocked)
    private val hasMicrophone =
        service.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private var isMicrophoneBlocked = false

    private val ready = CompletableDeferred<Unit>()
    private val calls = Channel<LiveEvent.ToolCall>(Channel.UNLIMITED)
    private val cancelled = mutableSetOf<String>()
    private var running: Pair<LiveEvent.ToolCall, Deferred<JSONObject>>? = null
    private var lastActionEnd = 0L
    private var expandLater: Job? = null
    private var lostAction = false

    /** Set when the user touches the screen mid-action. Their next request clears it. */
    private var takenOver = false
    private var turnEndedSinceTakeover = false

    private var heard = ""
    private var said = ""
    private var lastActivity = SystemClock.elapsedRealtime()

    fun start() {
        overlay.showPanel()
        overlay.showMuted(!hasMicrophone)
        // Listen from the first moment. What's said before the connection opens is sent once it does.
        if (hasMicrophone) microphone.start(scope)
        speaker.start(scope)
        showIdle()
        scope.launch { connect() }
        scope.launch { for (event in live.events) handle(event) }
        scope.launch { runActions() }
        scope.launch { watchScreen() }
    }

    fun end(message: String? = null) {
        if (!scope.isActive) return
        scope.cancel()
        live.close()
        onEnd(message)
    }

    fun type(text: String) {
        takenOver = false
        lastActivity = SystemClock.elapsedRealtime()
        speaker.flush()
        overlay.caption(text, isFromUser = true)
        live.sendText(text)
    }

    /** Returns false if there's no microphone to unmute. */
    fun toggleMute(): Boolean {
        if (!hasMicrophone) return false
        microphone.muted = !microphone.muted
        if (microphone.muted) live.sendAudioEnd()
        overlay.showMuted(microphone.muted)
        showIdle()
        return true
    }

    /** Touching the screen stops an action. After a circle or a drawing, it's what the user was meant to do. */
    fun onUserTouch() {
        val isActing = running?.let { (call, _) -> call.name !in Tools.communicating } ?: false
        val justActed = SystemClock.uptimeMillis() - lastActionEnd < 3_000
        if ((isActing || justActed) && !takenOver) takeOver()
    }

    private suspend fun connect() {
        // Knowing the screen from the start saves Gemini from having to ask for it.
        val (setup, screen) = withContext(Dispatchers.Default) {
            sessionSetup(actions.installedApps()) to reader.describe()
        }
        live.connect(setup, "The screen as the session starts:\n$screen")
        delay(2_000)
        if (!ready.isCompleted) overlay.status(R.string.status_connecting)
    }

    private fun onMicrophoneBlocked(blocked: Boolean) {
        scope.launch {
            if (blocked == isMicrophoneBlocked) return@launch
            isMicrophoneBlocked = blocked
            overlay.showLevel(0f)
            showIdle()
        }
    }

    private fun takeOver() {
        takenOver = true
        turnEndedSinceTakeover = false
        running?.second?.cancel()
        speaker.flush()
        overlay.stopActing()
        overlay.status(R.string.status_taken_over)
    }

    private fun handle(event: LiveEvent) {
        when (event) {
            is LiveEvent.Ready -> {
                ready.complete(Unit)
                if (heard.isEmpty() && !takenOver) showIdle()
                if (event.resumed && lostAction) {
                    live.sendText("(The connection dropped during your last action. Read the screen, then carry on.)")
                }
                lostAction = false
            }
            is LiveEvent.Audio -> if (!takenOver) speaker.play(event.pcm)
            is LiveEvent.UserSaid -> {
                // Words from before the touch can still arrive, so wait for a new turn.
                if (turnEndedSinceTakeover) takenOver = false
                lastActivity = SystemClock.elapsedRealtime()
                said = ""
                heard += event.text
                if (!takenOver) overlay.caption(heard, isFromUser = true)
            }
            is LiveEvent.ModelSaid -> {
                lastActivity = SystemClock.elapsedRealtime()
                heard = ""
                said += event.text
                if (!takenOver) overlay.caption(said)
            }
            is LiveEvent.ToolCall -> {
                lastActivity = SystemClock.elapsedRealtime()
                calls.trySend(event)
            }
            is LiveEvent.ToolCancelled -> {
                cancelled += event.ids
                running?.takeIf { it.first.id in event.ids }?.second?.cancel()
            }
            LiveEvent.Interrupted -> {
                speaker.flush()
                said = ""
            }
            LiveEvent.TurnComplete -> {
                turnEndedSinceTakeover = true
                if (running == null) overlay.stopActing()
                if (said.isEmpty() && !takenOver) showIdle()
                heard = ""
                said = ""
            }
            LiveEvent.Reconnecting -> {
                overlay.status(R.string.status_connecting)
                dropCalls()
            }
            is LiveEvent.Closed -> end(
                event.reason?.let { service.getString(R.string.error_rejected, it) }
                    ?: service.getString(R.string.error_connection),
            )
        }
    }

    /** Gemini forgets the calls it made before a dropped connection, so none of them may still run. */
    private fun dropCalls() {
        while (calls.tryReceive().isSuccess) lostAction = true
        running?.let { (call, job) ->
            lostAction = true
            cancelled += call.id
            job.cancel()
        }
    }

    private suspend fun runActions() {
        for (call in calls) {
            if (call.id in cancelled) continue
            if (call.name == Tools.END_SESSION) {
                speaker.finish()
                return end()
            }
            val response = if (takenOver) takenOverResponse() else act(call)
            if (call.id !in cancelled) live.sendToolResponse(call, response)
        }
    }

    private suspend fun act(call: LiveEvent.ToolCall): JSONObject {
        expandLater?.cancel()
        val started = SystemClock.uptimeMillis()
        val job = scope.async { actions.run(call.name, call.args) }
        running = call to job
        try {
            return job.await()
        } catch (e: TakenOver) {
            takeOver()
            return takenOverResponse()
        } catch (e: CancellationException) {
            if (!job.isCancelled) throw e // The session itself is ending.
            return takenOverResponse()
        } catch (e: Exception) {
            Log.w(TAG, "${call.name} failed", e)
            return json("error" to "That didn't work: ${e.javaClass.simpleName}")
        } finally {
            running = null
            val ended = SystemClock.uptimeMillis()
            if (BuildConfig.DEBUG) Log.d(TAG, "${call.name} took ${ended - started} ms")
            val hasActed = call.name !in Tools.communicating
            lastActionEnd = if (hasActed) ended else 0
            expandLater = scope.launch {
                // Usually another action follows, so don't bring the panel back in between.
                if (hasActed) delay(2_000)
                overlay.stopActing()
                if (said.isEmpty() && !takenOver) showIdle()
            }
        }
    }

    private fun takenOverResponse() =
        json("error" to "The user touched the screen and took control. Stop, and wait for their next request.")

    /** Gemini Live accepts one picture a second. Unchanged ones aren't sent, since each has a price. */
    private suspend fun watchScreen() {
        withTimeoutOrNull(CONNECT_LIMIT_MS) { ready.await() } ?: return end(service.getString(R.string.error_connection))
        var lastFrame: ByteArray? = null
        var lastSent = 0L
        while (true) {
            val started = SystemClock.elapsedRealtime()
            if (started - lastActivity > IDLE_LIMIT_MS) return end(service.getString(R.string.ended_idle))
            val frame = reader.capture()
            val isNews = !frame.contentEquals(lastFrame) || started - lastSent > 10_000
            if (frame != null && isNews && live.sendFrame(frame)) {
                lastFrame = frame
                lastSent = started
            }
            delay((1_000 - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(100))
        }
    }

    private fun showIdle() {
        val status = when {
            !hasMicrophone || microphone.muted -> R.string.status_muted
            isMicrophoneBlocked -> R.string.status_mic_blocked
            else -> R.string.status_listening
        }
        overlay.status(status)
    }

    private companion object {
        const val TAG = "Superfly"
        const val CONNECT_LIMIT_MS = 15_000L
        const val IDLE_LIMIT_MS = 3 * 60_000L
    }
}
