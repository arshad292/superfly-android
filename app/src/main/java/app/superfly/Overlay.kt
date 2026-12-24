package app.superfly

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.ImageButton
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Everything Superfly puts over other apps: the bubble between sessions, and the panel and stage
 * during one. While acting, the panel shrinks to a stop button, because Android hides whatever a
 * touchable window covers from screen reading, and apps keep their main buttons at the bottom.
 *
 * The suspending functions can be called from any thread, the others only from the main one.
 */
@SuppressLint("ClickableViewAccessibility") // Drags end in performClick when they were taps.
class Overlay(private val service: Context, private val events: Events) {
    interface Events {
        fun onStart()
        fun onStop()
        fun onTyped(text: String)
        fun onMuteToggled()
        fun onTouchElsewhere()
    }

    /** What the phone's theme, text size, language and so on were when these views were made. */
    val config = Configuration(service.resources.configuration)

    /** Its theme stays as it was, since the views don't follow when the user turns on the dark one. */
    private val context = ContextThemeWrapper(service, R.style.Superfly).apply {
        applyOverrideConfiguration(Configuration().also { it.uiMode = config.uiMode })
    }
    private val windows = service.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    /** The views that currently have a window. */
    private val showing = mutableSetOf<View>()

    private val bubble = roundButton(R.drawable.ic_superfly, R.string.bubble_start) { events.onStart() }
    private val stopButton = roundButton(R.drawable.ic_close, R.string.end_session) { events.onStop() }

    /** The bubble and the stop button take turns in the same place, which the user can change. */
    private val roundParams = params(dp(ROUND_SIZE), dp(ROUND_SIZE), TOP_LEFT, 0)
    private var isRoundOnLeft = false
    private var roundHeight = 0.4f // how far down, as a share of the screen
    private var gliding: ValueAnimator? = null

    private val stage = StageView(context)
    private val stageParams = params(
        LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, TOP_LEFT,
        LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
    ).apply {
        fitInsetsTypes = 0
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    private val panel = Panel(context, events)
    private val panelParams = bottomParams(LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)

    /** How far the user has dragged the panel up. */
    private var panelLift = 0

    /** Android drops toasts from apps in the background, so messages get their own window. */
    private val notice = TextView(context).apply {
        setBackgroundResource(R.drawable.bg_panel)
        setTextAppearance(R.style.Text_BodyLarge)
        setPadding(dp(24), dp(16), dp(24), dp(16))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val hideNotice = Runnable { remove(notice) }

    init {
        dragBubble()
        dragPanel()
        panel.onTypingChanged = { typing ->
            // Focus is only borrowed while typing, so that apps underneath keep theirs.
            panelParams.setFlag(LayoutParams.FLAG_NOT_FOCUSABLE, !typing)
            placePanel()
        }
        panel.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) panel.post(::placePanel)
        }
        stage.onDrawingsChanged = ::placePanel
        val watchTouches = View.OnTouchListener { _, event ->
            // Android echoes Superfly's own clicks and gestures here too, but without a tool type.
            if (event.action == MotionEvent.ACTION_OUTSIDE &&
                event.getToolType(0) != MotionEvent.TOOL_TYPE_UNKNOWN
            ) {
                stage.clearDrawings()
                events.onTouchElsewhere()
            }
            false
        }
        panel.setOnTouchListener(watchTouches)
        stopButton.setOnTouchListener(watchTouches)
    }

    // Between sessions

    fun showBubble() {
        listOf(panel, stopButton, stage).forEach(::remove)
        roundParams.setFlag(LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, false)
        add(bubble, roundParams)
        placeRoundButtons()
        restBubble()
    }

    fun showNotice(message: String) {
        notice.text = message
        add(notice, bottomParams(LayoutParams.FLAG_NOT_TOUCHABLE).apply { y = panelBase() })
        notice.removeCallbacks(hideNotice)
        notice.postDelayed(hideNotice, 6_000)
    }

    fun removeAll() = listOf(bubble, panel, stopButton, stage, notice).forEach(::remove)

    fun onRotated() {
        panelLift = 0
        placePanel()
        placeRoundButtons()
    }

    // During a session

    fun showPanel() {
        bubble.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        remove(bubble)
        remove(notice)
        panel.reset()
        stage.clearDrawings()
        stage.isActing = false
        add(stage, stageParams)
        expand()
    }

    fun status(message: Int) = panel.showStatus(context.getString(message))

    fun caption(text: String, isFromUser: Boolean = false) = panel.showCaption(text, isFromUser)

    fun showMuted(muted: Boolean) = panel.showMuted(muted)

    /** May be called from any thread. */
    fun showLevel(level: Float) = panel.showLevel(level)

    /** The screen underneath moved, so a drawing would now be around the wrong thing. */
    fun onScreenMoved() = stage.clearDrawings()

    fun stopActing() {
        stage.isActing = false
        expand()
    }

    suspend fun startActing() = onMain {
        stage.isActing = true
        makeRoom()
    }

    /** Runs [block] with the panel out of the way, so that it can find what's underneath. */
    suspend fun <T> withPanelAside(block: suspend () -> T): T {
        onMain { makeRoom() }
        try {
            return block()
        } finally {
            withContext(NonCancellable) { onMain { if (!stage.isActing) expand() } }
        }
    }

    /** Asks for approval with a real tap. Spoken approval would have to go through the model. */
    suspend fun askToAllow(question: String): Boolean = onMain {
        expand()
        try {
            panel.ask(question)
        } finally {
            if (stage.isActing) shrink()
        }
    }

    suspend fun showText(text: String, background: Int?, color: Int?) = onMain {
        if (text.isBlank()) panel.hideCard() else panel.showCard(text, background, color)
    }

    /** Lets a gesture between two points pass through the stop button instead of pressing it. */
    suspend fun <T> passThrough(from: PointF, to: PointF, gesture: suspend () -> T): T = onMain {
        val button = Rect()
        val isInTheWay = stopButton.getGlobalVisibleRect(button) && button.let {
            val corner = IntArray(2).also(stopButton::getLocationOnScreen)
            it.offsetTo(corner[0], corner[1])
            it.intersects(
                minOf(from.x, to.x).toInt(), minOf(from.y, to.y).toInt(),
                maxOf(from.x, to.x).toInt() + 1, maxOf(from.y, to.y).toInt() + 1,
            )
        }
        if (stopButton !in showing || !isInTheWay) return@onMain gesture()
        try {
            roundParams.setFlag(LayoutParams.FLAG_NOT_TOUCHABLE, true)
            update(stopButton, roundParams)
            delay(48) // for the window manager to apply it
            gesture()
        } finally {
            roundParams.setFlag(LayoutParams.FLAG_NOT_TOUCHABLE, false)
            update(stopButton, roundParams)
        }
    }

    // Drawing

    suspend fun pulse(at: PointF) = onMain {
        stage.clearDrawings()
        stage.pulse(at)
    }

    suspend fun circle(at: PointF, note: String?, keep: Boolean = false) {
        val radius = dp(26)
        val x = at.x.toInt()
        val y = at.y.toInt()
        circle(Rect(x - radius, y - radius, x + radius, y + radius), note, keep)
    }

    suspend fun circle(bounds: Rect, note: String?, keep: Boolean = false) = onMain {
        if (!keep) stage.clearDrawings()
        stage.circle(RectF(bounds).apply { inset(-dp(6).toFloat(), -dp(6).toFloat()) }, note)
    }

    suspend fun stroke(points: List<PointF>, hasArrow: Boolean, color: Int?, note: String?) = onMain {
        stage.stroke(points, hasArrow, color, note)
    }

    suspend fun clearDrawings() = onMain { stage.clearDrawings() }

    // Windows

    private suspend fun makeRoom() {
        if (shrink()) delay(UNCOVER_MS)
    }

    /** Returns true if the panel was there until now. */
    private fun shrink(): Boolean {
        if (panel !in showing) return false
        panel.isTyping = false
        roundParams.setFlag(LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, true)
        placeRoundButtons()
        add(stopButton, roundParams)
        remove(panel)
        return true
    }

    private fun expand() {
        if (panel in showing || stage !in showing) return
        placePanel()
        add(panel, panelParams)
        remove(stopButton)
    }

    private fun roundButton(icon: Int, description: Int, onClick: () -> Unit) = ImageButton(context, null, 0, R.style.RoundButton).apply {
        setImageResource(icon)
        contentDescription = context.getString(description)
        setOnClickListener { onClick() }
    }

    // Android moves windows out of the way of its bars, but not ones that are above them, like these.
    private fun systemBars() = windows.currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.systemBars())

    /** Where the panel's lower edge is until the user drags it: just above the navigation bar. */
    private fun panelBase() = systemBars().bottom + dp(12)

    /** Puts the panel where the user wants it, or higher up if it would cover a drawing there. */
    private fun placePanel() {
        val screenHeight = windows.currentWindowMetrics.bounds.height()
        val rest = screenHeight - panelBase() - panelLift
        var bottom = rest
        // From the lowest drawing up, since moving past one may run into the next.
        for (area in stage.drawnAreas.sortedByDescending { it.bottom }) {
            val covers = area.top < bottom + dp(12) && area.bottom > bottom - panel.height - dp(12)
            if (covers) bottom = area.top.toInt() - dp(12)
        }
        if (bottom - panel.height < dp(48)) bottom = rest // There's no room anywhere above.
        panelParams.width = panelWidth()
        // While typing, Android measures from the top of the keyboard.
        panelParams.y = if (panel.isTyping) dp(12) else screenHeight - bottom
        update(panel, panelParams)
    }

    private fun placeRoundButtons() {
        gliding?.cancel()
        val place = roundPlace()
        roundParams.x = place.x
        roundParams.y = place.y
        listOf(bubble, stopButton).forEach { update(it, roundParams) }
    }

    /** Lets the bubble slide to its side from where the user dropped it. */
    private fun glideBubble() {
        val start = Point(roundParams.x, roundParams.y)
        val place = roundPlace()
        gliding = bubble.play(350) {
            roundParams.x = mix(start.x.toFloat(), place.x.toFloat(), it).toInt()
            roundParams.y = mix(start.y.toFloat(), place.y.toFloat(), it).toInt()
            update(bubble, roundParams)
        }
    }

    private fun roundPlace(): Point {
        val screen = windows.currentWindowMetrics.bounds
        val bars = systemBars()
        return Point(
            if (isRoundOnLeft) bars.left + dp(8) else screen.width() - bars.right - dp(ROUND_SIZE + 8),
            (screen.height() * roundHeight).toInt().coerceIn(bars.top, screen.height() - bars.bottom - dp(ROUND_SIZE)),
        )
    }

    /** Dims the bubble once it's been left alone for a while. */
    private fun restBubble() {
        bubble.animate().cancel()
        bubble.alpha = 1f
        bubble.animate().alpha(0.75f).setStartDelay(3_000).setDuration(400).start()
    }

    private fun dragBubble() {
        var startX = 0; var startY = 0; var downX = 0f; var downY = 0f; var dragging = false
        bubble.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    gliding?.cancel()
                    startX = roundParams.x; startY = roundParams.y
                    downX = event.rawX; downY = event.rawY
                    dragging = false
                    view.isPressed = true
                    restBubble()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > slop || abs(dy) > slop) dragging = true
                    if (dragging) {
                        roundParams.x = startX + dx.toInt()
                        roundParams.y = startY + dy.toInt()
                        update(bubble, roundParams)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    if (dragging) {
                        val screen = windows.currentWindowMetrics.bounds
                        isRoundOnLeft = roundParams.x + dp(ROUND_SIZE / 2) < screen.width() / 2
                        roundHeight = roundParams.y.toFloat() / screen.height()
                        glideBubble()
                    } else if (event.action == MotionEvent.ACTION_UP) {
                        view.performClick()
                    }
                }
            }
            event.action != MotionEvent.ACTION_OUTSIDE
        }
    }

    private fun dragPanel() {
        var startLift = 0; var downY = 0f
        panel.bar.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    // It may have been moved up already, out of the way of a drawing.
                    startLift = panelParams.y - panelBase()
                    downY = event.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    val limit = windows.currentWindowMetrics.bounds.height() * 3 / 4
                    panelLift = (startLift + (downY - event.rawY).toInt()).coerceIn(0, limit)
                    panelParams.y = panelBase() + panelLift
                    update(panel, panelParams)
                }
            }
            true
        }
    }

    private fun bottomParams(flags: Int) =
        params(panelWidth(), LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, flags).apply {
            fitInsetsTypes = WindowInsets.Type.ime()
            windowAnimations = R.style.OverlayMotion
        }

    private fun params(width: Int, height: Int, gravity: Int, flags: Int) = LayoutParams(
        width, height, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or
            LayoutParams.FLAG_LAYOUT_IN_SCREEN or flags,
        PixelFormat.TRANSLUCENT,
    ).apply { this.gravity = gravity }

    private fun LayoutParams.setFlag(flag: Int, on: Boolean) {
        flags = if (on) flags or flag else flags and flag.inv()
    }

    private fun add(view: View, params: LayoutParams) {
        if (view in showing) return
        try {
            windows.addView(view, params)
            showing += view
        } catch (_: WindowManager.BadTokenException) {
            // The user has just turned screen control off, and Android's word of it is still on its way.
        }
    }

    private fun update(view: View, params: LayoutParams) {
        if (view in showing) windows.updateViewLayout(view, params)
    }

    private fun remove(view: View) {
        if (showing.remove(view)) windows.removeViewImmediate(view)
    }

    private suspend fun <T> onMain(block: suspend () -> T): T = withContext(Dispatchers.Main.immediate) { block() }

    private fun panelWidth() = minOf(windows.currentWindowMetrics.bounds.width() - dp(24), dp(480))

    private fun dp(value: Int) = (value * density).toInt()

    private companion object {
        const val ROUND_SIZE = 56

        @SuppressLint("RtlHardcoded") // Positions on the screen are measured from its left, in every language.
        const val TOP_LEFT = Gravity.TOP or Gravity.LEFT

        /** How long Android takes to notice that something is no longer covered. */
        const val UNCOVER_MS = 120L
    }
}
