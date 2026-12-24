package app.superfly

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.round

/** The user touched the screen while Superfly was acting. */
class TakenOver : Exception()

/** An action that didn't happen, worded for the model so it can pick another way. */
class ActionFailed(message: String) : Exception(message)

/** Carries out the model's [Tools] on the phone, one at a time. */
class PhoneActions(
    private val service: SuperflyService,
    private val reader: ScreenReader,
    private val overlay: Overlay,
) {
    /** What an action did. If it was a search, the results will mention [query]. */
    private class Done(val result: String, val query: String? = null, val isLaunch: Boolean = false)

    /** What an action did, and the screen it led to. */
    private class Outcome(val result: String, val screen: Snapshot)

    private var isSlow = false

    /** Runs one tool. Actions return the screen they led to, which saves the model a round trip. */
    suspend fun run(name: String, args: JSONObject): JSONObject = withContext(Dispatchers.Default) {
        try {
            if (name in Tools.communicating) {
                communicate(name, args)
                return@withContext json("result" to "Done")
            }
            if (name == "read_screen" && args.optBoolean("whole_page")) {
                return@withContext json("result" to "ok", "page" to reader.pageText())
            }
            val outcome = when (name) {
                "read_screen" -> read(args.optString("wait_for"))
                "steps" -> runSteps(args.getJSONArray("steps").objects())
                else -> act(name, args)
            }
            json("result" to outcome.result, "screen" to reader.describe(outcome.screen))
        } catch (e: ActionFailed) {
            json("error" to e.message.orEmpty(), "screen" to reader.describe())
        } catch (e: JSONException) {
            json("error" to "Those arguments don't fit $name: ${e.message}")
        }
    }

    fun installedApps(): List<String> = launcherApps().map { it.name }.distinct()

    private suspend fun runSteps(steps: List<JSONObject>): Outcome {
        var screen: Snapshot? = null
        steps.forEachIndexed { index, step ->
            val name = step.getString("tool")
            try {
                screen = act(name, step).screen
            } catch (e: ActionFailed) {
                val before = if (index == 0) "" else " The steps before it are done."
                throw ActionFailed("Step ${index + 1} of ${steps.size}, $name, didn't work: ${e.message}$before")
            }
        }
        return Outcome("Did all ${steps.size} steps", screen ?: throw ActionFailed("There were no steps."))
    }

    private suspend fun act(name: String, args: JSONObject): Outcome {
        overlay.startActing()
        val before = reader.snapshot().content
        val done = try {
            perform(name, args)
        } catch (e: JSONException) {
            throw ActionFailed("Its arguments don't fit: ${e.message}")
        }
        // Results follow the typing by a moment. Without them, it would look as if there were none.
        if (done.query != null) waitUntil(1_200) { reader.snapshot().hasNewMention(done.query, before) }
        val screen = settle(before, done.isLaunch)
        return Outcome(if (screen.content == before) "${done.result}. Nothing on screen changed." else done.result, screen)
    }

    private suspend fun perform(name: String, args: JSONObject): Done {
        val leavesApp = name in setOf("open_app", "open_link", "open_settings", "navigate")
        if (!leavesApp && reader.activePackage == service.packageName) {
            throw ActionFailed("Superfly's own settings can only be changed by the user.")
        }
        val flagged = args.optBoolean("needs_review")
        return when (name) {
            "tap" -> tap(target(args), flagged)
            "long_press" -> longPress(target(args), flagged)
            "type_text" -> typeText(args, flagged)
            "set_slider" -> setSlider(target(args), args.getInt("percent").coerceIn(0, 100), flagged)
            "scroll" -> scroll(args)
            "tap_at" -> tapAt(point(args, "x", "y"), flagged)
            "swipe" -> swipe(point(args, "x1", "y1"), point(args, "x2", "y2"), args.optLong("ms", 300), flagged)
            "open_app" -> openApp(args.getString("name"))
            "open_settings" -> openSettings(args.getString("page"))
            "open_link" -> openLink(args.getString("link").trim(), flagged)
            "navigate" -> navigate(args.getString("to"))
            else -> throw ActionFailed("There is no tool called $name here.")
        }
    }

    /**
     * Waits until the screen shows the effect of the action that was just done, and has stopped
     * changing. It compares what's on screen rather than waiting for animations to end, and gives
     * slow pages time to appear, so the model isn't told that nothing happened when something was
     * about to.
     */
    private suspend fun settle(before: String, isLaunch: Boolean = false): Snapshot {
        val actedAt = SystemClock.uptimeMillis()
        val patienceMs = if (isLaunch) 1_400 else 500
        val limitMs = if (isLaunch) 4_000 else 1_500
        var latest = reader.snapshot()
        var steadySince = SystemClock.uptimeMillis()
        while (true) {
            delay(POLL_MS)
            val next = reader.snapshot()
            val now = SystemClock.uptimeMillis()
            if (next.content != latest.content) steadySince = now
            latest = next
            val hasChanged = latest.content != before
            val isSteady = !latest.isBlank && now - steadySince >= if (latest.isProtected) 300 else 120
            val nothingHappened = now - actedAt >= patienceMs && now - service.lastScreenChange >= 200
            when {
                hasChanged && isSteady -> return latest
                !hasChanged && nothingHappened -> return latest
                now - actedAt >= limitMs -> return latest
            }
        }
    }

    private suspend fun read(waitFor: String): Outcome {
        overlay.startActing()
        var screen = reader.snapshot()
        val isThere = waitFor.isEmpty() || waitUntil(10_000) {
            screen = reader.snapshot()
            screen.find(waitFor).isNotEmpty()
        }
        return Outcome(if (isThere) "ok" else "“$waitFor” didn't appear within 10 seconds", screen)
    }

    // Finding things

    /**
     * The element an action is for: by id from an earlier screen, or by a name that's on screen now.
     * If several share the name, those that fit [preferred] win.
     */
    private suspend fun target(args: JSONObject, preferred: (Target) -> Boolean = { true }): Target {
        if (args.has("id")) {
            val target = reader.target(args.getInt("id")) ?: throw ActionFailed("No element has that id.")
            ensureCurrent(target)
            return target
        }
        val label = args.optString("label").ifEmpty { throw ActionFailed("Say which element, by id or label.") }
        var matches = emptyList<Target>()
        waitUntil(2_000) {
            val screen = reader.snapshot()
            matches = screen.find(label, preferred).ifEmpty { screen.find(label) }
            matches.isNotEmpty()
        }
        return when (matches.size) {
            1 -> matches.single()
            0 -> throw ActionFailed("Nothing on screen is called “$label”.")
            else -> throw ActionFailed("${matches.size} elements match “$label”. Use an id.")
        }
    }

    private suspend fun ensureCurrent(target: Target) {
        // Something may still be covering it for a moment, such as the panel on its way out.
        if (!waitUntil(300) { target.isStillCurrent() }) {
            throw ActionFailed("The screen changed. Choose from the new screen.")
        }
    }

    private suspend fun waitUntil(limitMs: Long, isTrue: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + limitMs
        while (!isTrue()) {
            if (SystemClock.uptimeMillis() > deadline) return false
            delay(POLL_MS)
        }
        return true
    }

    /** Converts the model's 0 to 1000 coordinates to pixels. */
    private fun point(args: JSONObject, xName: String, yName: String) = point(args.getDouble(xName), args.getDouble(yName))

    private fun point(x: Double, y: Double): PointF {
        val screen = reader.screenBounds
        fun scale(value: Double, size: Int) = value.toFloat().coerceIn(0f, 999f) / 1000 * size
        return PointF(scale(x, screen.width()), scale(y, screen.height()))
    }

    // Touching things

    private suspend fun tap(target: Target, flagged: Boolean): Done {
        approach(target, flagged)
        overlay.pulse(target.center)
        if (!target.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) touch(target, 60)
        return Done("Tapped")
    }

    private suspend fun longPress(target: Target, flagged: Boolean): Done {
        approach(target, flagged, "Press and hold")
        overlay.pulse(target.center)
        if (!target.node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) touch(target, 700)
        return Done("Long-pressed")
    }

    private suspend fun setSlider(target: Target, percent: Int, flagged: Boolean): Done {
        val range = target.node.rangeInfo ?: throw ActionFailed("That isn't a slider.")
        approach(target, flagged, "Set", " to $percent%")
        overlay.pulse(target.center)
        val span = range.max - range.min
        val exact = range.min + span * percent / 100
        // Volumes and the like have whole steps and round down, which would turn 5% into silence.
        val hasSteps = range.type == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT || span >= 5
        val value = if (hasSteps) round(exact) else exact
        val moved = target.node.performAction(
            AccessibilityAction.ACTION_SET_PROGRESS.id,
            Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value) },
        )
        // A slider that's already there refuses to move, which is fine.
        target.node.refresh()
        if (!moved && target.node.rangeInfo?.current != value) throw ActionFailed("It didn't move. Try swipe.")
        return Done("Set to $percent%")
    }

    private suspend fun tapAt(at: PointF, flagged: Boolean): Done {
        if (reader.isKeyboardAt(at.x.toInt(), at.y.toInt())) {
            // Its Enter key would send without a review.
            throw ActionFailed("Don't tap the keyboard. Use type_text, with submit to press Enter.")
        }
        val under = reader.actionableAt(at.x.toInt(), at.y.toInt())
        when {
            under != null -> approach(under, flagged)
            flagged -> review("Tap the marked spot?") { overlay.circle(at, null) }
        }
        overlay.pulse(at)
        gesture(at, at, 60)
        return Done("Tapped")
    }

    private suspend fun swipe(from: PointF, to: PointF, ms: Long, flagged: Boolean): Done {
        if (flagged) review("Swipe from the marked spot?") { overlay.circle(from, null) }
        gesture(from, to, ms.coerceIn(50, 2_000))
        return Done("Swiped")
    }

    /** What comes before touching an element: the user's approval if it's risky, and time to follow at a slow pace. */
    private suspend fun approach(target: Target, flagged: Boolean, verb: String = "Tap", how: String = "") {
        if (!target.node.isEnabled) throw ActionFailed("That's disabled at the moment.")
        if (flagged || ReviewPolicy.tapNeedsReview(target.label, target.viewId, target.packageName)) {
            val what = if (target.label.isEmpty()) "the marked button" else "“${target.label.take(60)}”"
            review("$verb $what$how in ${appName(target.packageName)}?") { overlay.circle(target.bounds, null) }
            ensureCurrent(target) // The screen may have moved on while the user was deciding.
        } else {
            showIfSlow(target)
        }
    }

    private suspend fun showIfSlow(target: Target) {
        if (!isSlow) return
        overlay.circle(target.bounds, null)
        delay(900)
        ensureCurrent(target)
    }

    private suspend fun review(question: String, mark: suspend () -> Unit) {
        mark()
        val allowed = overlay.askToAllow(question)
        overlay.clearDrawings()
        if (!allowed) throw ActionFailed("The user didn't allow this. Don't retry it. Ask what they'd like instead.")
    }

    private suspend fun touch(target: Target, ms: Long) {
        // A page that's still sliding in would carry it away from under the touch.
        var last = Rect()
        waitUntil(1_000) {
            target.node.refresh()
            val isStill = target.bounds == last
            last = target.bounds
            isStill
        }
        // Something may be on top of it, and the touch would land on that instead.
        if (!target.node.isVisibleToUser) throw ActionFailed("That element is covered or off screen.")
        gesture(target.center, target.center, ms)
    }

    private suspend fun gesture(from: PointF, to: PointF, ms: Long) {
        val path = Path().apply {
            moveTo(from.x, from.y)
            if (to != from) lineTo(to.x, to.y)
        }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        val completed = overlay.passThrough(from, to) {
            suspendCancellableCoroutine { done ->
                val callback = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gesture: GestureDescription?) = done.resume(true)
                    override fun onCancelled(gesture: GestureDescription?) = done.resume(false)
                }
                if (!service.dispatchGesture(gesture, callback, null)) {
                    done.resumeWithException(ActionFailed("Android refused the gesture."))
                }
            }
        }
        // Android cancels an injected gesture when a real finger lands.
        if (!completed) throw TakenOver()
    }

    // Typing

    private suspend fun typeText(args: JSONObject, flagged: Boolean): Done {
        if (!args.has("id") && !args.has("label")) return typeIntoFocus(args, flagged)
        val target = target(args) { it.node.isEditable }
        if (target.node.isEditable) return typeInto(target, args, flagged)
        // Many search bars are really buttons that open a page with the field on it.
        tap(target, flagged = false)
        return typeIntoFocus(args, flagged)
    }

    private suspend fun typeInto(target: Target, args: JSONObject, flagged: Boolean): Done {
        val node = target.node
        val text = args.getString("text")
        if (node.isPassword || isPasswordInput(node.inputType)) throw ActionFailed(NO_PASSWORDS)
        showIfSlow(target)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val typed = node.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) },
        )
        if (!typed) throw ActionFailed("That field doesn't accept text. Tap it first, or find another one.")
        val isSearch = ReviewPolicy.isSearchField(target.label, target.viewId)
        if (!args.optBoolean("submit")) return typed(text, isSearch)

        if (flagged || !isSearch) {
            review(submitQuestion(text, target.packageName)) { overlay.circle(target.bounds, null) }
        }
        node.refresh()
        if (!node.performAction(AccessibilityAction.ACTION_IME_ENTER.id)) {
            throw ActionFailed("Typed, but this field has no Enter action. Tap its button instead.")
        }
        return Done("Typed and submitted")
    }

    private suspend fun typeIntoFocus(args: JSONObject, flagged: Boolean): Done {
        val text = args.getString("text")
        waitUntil(1_200) { reader.focusedEditor() != null } // The keyboard may still be opening.
        val editor = reader.focusedEditor() ?: throw ActionFailed("No field has the keyboard. Tap one first.")
        if (editor.isPassword) throw ActionFailed(NO_PASSWORDS)
        editor.replaceText(text)
        val isSearch = editor.isSearch || ReviewPolicy.isSearchField(editor.hint, null)
        if (!args.optBoolean("submit")) return typed(text, isSearch)

        if (flagged || !isSearch) {
            review(submitQuestion(text, editor.packageName)) {}
        }
        // The approval card may have taken focus for a moment, so look the field up again.
        (reader.focusedEditor() ?: throw ActionFailed("Typed, but the field lost focus before Enter.")).submit()
        return Done("Typed and submitted")
    }

    private fun typed(text: String, isSearch: Boolean) = Done("Typed", query = text.takeIf { isSearch })

    private fun submitQuestion(text: String, packageName: String) =
        "Submit “${text.take(80)}” in ${appName(packageName)}?"

    // Moving around

    private suspend fun scroll(args: JSONObject): Done {
        val direction = args.getString("direction")
        val area = if (args.has("id")) target(args).node else reader.mainScrollArea()
        val until = args.optString("until")
        if (until.isEmpty()) {
            scrollOnce(area, direction)
            return Done("Scrolled")
        }
        var screen = reader.snapshot()
        if (screen.find(until).isEmpty()) {
            // Browsers and some other apps already know what's further down, so go straight there.
            val jumped = reader.findOnPage(until)?.performAction(AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
            if (jumped == true) screen = settle(screen.content)
        }
        repeat(25) {
            if (screen.find(until).isNotEmpty()) return Done("Found “$until”")
            val before = screen.content
            scrollOnce(area, direction)
            screen = settle(before)
            if (screen.content == before) throw ActionFailed("Reached the end without finding “$until”.")
        }
        throw ActionFailed("Scrolled a long way without finding “$until”.")
    }

    private suspend fun scrollOnce(area: AccessibilityNodeInfo?, direction: String) {
        val (action, opposite) = when (direction) {
            "down" -> AccessibilityAction.ACTION_SCROLL_DOWN to AccessibilityAction.ACTION_SCROLL_UP
            "up" -> AccessibilityAction.ACTION_SCROLL_UP to AccessibilityAction.ACTION_SCROLL_DOWN
            "left" -> AccessibilityAction.ACTION_SCROLL_LEFT to AccessibilityAction.ACTION_SCROLL_RIGHT
            "right" -> AccessibilityAction.ACTION_SCROLL_RIGHT to AccessibilityAction.ACTION_SCROLL_LEFT
            else -> throw ActionFailed("Direction must be up, down, left or right.")
        }
        if (area != null) {
            // Asking the list to scroll is quicker than a finger swipe, which coasts to a stop.
            if (area.performAction(action.id)) return
            area.refresh()
            if (opposite in area.actionList) throw ActionFailed("Already at the end in that direction.")
        }

        val box = Rect()
        if (area != null) area.getBoundsInScreen(box) else box.set(reader.screenBounds)
        val dx = box.width() * 0.3f * when (direction) { "left" -> 1; "right" -> -1; else -> 0 }
        val dy = box.height() * 0.25f * when (direction) { "up" -> 1; "down" -> -1; else -> 0 }
        val x = box.exactCenterX()
        val y = box.exactCenterY()
        gesture(PointF(x - dx, y - dy), PointF(x + dx, y + dy), 250)
    }

    private fun openApp(name: String): Done {
        val apps = launcherApps()
        val app = matchApp(apps, name)
            ?: throw ActionFailed("No app called $name. Installed: " + apps.joinToString { it.name })
        val intent = service.packageManager.getLaunchIntentForPackage(app.packageName)
            ?: throw ActionFailed("${app.name} can't be opened.")
        return start(intent, "Opened ${app.name}")
    }

    private fun openSettings(page: String): Done {
        val action = Tools.settingsPages[page]
            ?: throw ActionFailed("No page called $page. Pages: " + Tools.settingsPages.keys.joinToString())
        // Without clearing it, Android may just bring Settings back on whatever page it was.
        return start(Intent(action).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK), "Opened $page settings")
    }

    private suspend fun openLink(link: String, flagged: Boolean): Done {
        val scheme = link.substringBefore(':').lowercase()
        val action = when (scheme) {
            "http", "https", "geo", "google.navigation", "market" -> Intent.ACTION_VIEW
            // These only fill something in. Calling or sending is still a tap, with its own review.
            "tel" -> Intent.ACTION_DIAL
            "sms", "smsto", "mailto" -> Intent.ACTION_SENDTO
            else -> throw ActionFailed("Only web, map, phone, message and email links can be opened.")
        }
        // The browser gets the address in the form that was reviewed, so that both read it the same way.
        val page = if (scheme in setOf("http", "https")) {
            link.toHttpUrlOrNull() ?: throw ActionFailed("That isn't a web address.")
        } else {
            null
        }
        val address = page?.toString() ?: link
        val isRisky = page != null && ReviewPolicy.linkNeedsReview(page, page.topPrivateDomain())
        if (flagged || isRisky) review("Open “${address.take(300)}”?") {}
        return start(Intent(action, Uri.parse(address)), "Opened the link")
    }

    private fun start(intent: Intent, result: String): Done {
        try {
            service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            throw ActionFailed("Nothing on this phone can open that.")
        }
        return Done(result, isLaunch = true)
    }

    private fun navigate(to: String): Done {
        val action = when (to) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> throw ActionFailed("Can't navigate to $to.")
        }
        if (!service.performGlobalAction(action)) throw ActionFailed("Android refused.")
        return Done("ok")
    }

    // Communicating

    private suspend fun communicate(name: String, args: JSONObject) = when (name) {
        "point_at" -> pointAt(args)
        "draw" -> draw(args)
        "show_text" -> overlay.showText(args.getString("text"), color(args, "background"), color(args, "color"))
        else -> isSlow = args.getString("pace") == "slow"
    }

    private suspend fun pointAt(args: JSONObject) {
        val note = args.optString("note").ifEmpty { null }
        val keep = args.optBoolean("keep")
        if (args.has("x") && args.has("y")) {
            overlay.circle(point(args, "x", "y"), note, keep)
        } else {
            // While a page slides in, Android is up to half a second late with where things are.
            waitUntil(1_000) { SystemClock.uptimeMillis() - service.lastScreenChange >= 500 }
            overlay.withPanelAside { overlay.circle(target(args).bounds, note, keep) }
        }
    }

    private suspend fun draw(args: JSONObject) {
        val strokes = args.getJSONArray("strokes").objects().map { stroke ->
            val numbers = stroke.getJSONArray("points")
            val points = (0 until numbers.length() - 1 step 2).map { point(numbers.getDouble(it), numbers.getDouble(it + 1)) }
            if (points.size < 2) throw ActionFailed("Each stroke needs at least two points.")
            stroke to points
        }
        if (!args.optBoolean("keep")) overlay.clearDrawings()
        for ((stroke, points) in strokes) {
            overlay.stroke(points, stroke.optBoolean("arrow"), color(stroke, "color"), stroke.optString("note").ifEmpty { null })
        }
    }

    private fun color(args: JSONObject, name: String): Int? =
        args.optString(name).ifEmpty { null }?.let { runCatching { Color.parseColor(it) }.getOrNull() }

    // Apps

    private fun launcherApps(): List<App> {
        val packages = service.packageManager
        return packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { App(it.loadLabel(packages).toString(), it.activityInfo.packageName) }
    }

    private fun appName(packageName: String): String = runCatching {
        val packages = service.packageManager
        packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault("this app")

    private companion object {
        const val POLL_MS = 40L
        const val NO_PASSWORDS = "The user has to type passwords themselves. Ask them to."
    }
}
