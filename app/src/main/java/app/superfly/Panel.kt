package app.superfly

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** What the user sees of a session: captions, controls, typed requests, approvals and longer answers. */
@SuppressLint("ViewConstructor") // Only ever created in code.
class Panel(context: Context, private val events: Overlay.Events) : LinearLayout(context) {
    private val card: View
    private val cardText: TextView
    private val review: View
    private val inputRow: View
    private val input: EditText
    private val mic: MicButton
    private val caption: TextView
    private val keyboard = context.getSystemService(InputMethodManager::class.java)
    private var isKeyboardOpen = false

    private val statusFont = Typeface.create(Typeface.DEFAULT, 500, false)
    private val spokenFont = Typeface.DEFAULT

    private val radius = resources.getDimension(R.dimen.panel_radius)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density
        color = context.getColor(R.color.outline_variant)
    }

    /**
     * How much of the top isn't drawn yet, or no longer. The window takes its new size at once, and
     * the panel then unrolls inside it, since resizing a window on every frame isn't smooth.
     */
    private var rolledUp = 0f
        set(value) {
            field = value
            invalidateOutline()
        }
    private var rolling: ValueAnimator? = null

    /** The part that's always there, and that the panel can be dragged by. */
    val bar: View

    /** Called when typing starts or stops. The window needs focus for it. */
    var onTypingChanged: (Boolean) -> Unit = {}

    var isTyping: Boolean
        get() = inputRow.visibility == VISIBLE
        set(value) {
            if (value == isTyping) return
            inputRow.visibility = if (value) VISIBLE else GONE
            onTypingChanged(value)
            if (value) input.requestFocus() else keyboard.hideSoftInputFromWindow(windowToken, 0)
        }

    init {
        LayoutInflater.from(context).inflate(R.layout.overlay_panel, this)
        orientation = VERTICAL
        setBackgroundColor(context.getColor(R.color.surface_container))
        clipToOutline = true
        clipChildren = false // The ring around the microphone reaches into the padding.
        clipToPadding = false
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, rolledUp.toInt(), width, height, radius)
        }
        val pad = resources.getDimensionPixelSize(R.dimen.panel_padding)
        setPadding(pad, pad, pad, pad)

        card = findViewById(R.id.card)
        cardText = findViewById(R.id.card_text)
        review = findViewById(R.id.review)
        inputRow = findViewById(R.id.input_row)
        input = findViewById(R.id.input)
        mic = findViewById(R.id.mic)
        caption = findViewById(R.id.caption)
        bar = findViewById(R.id.bar)

        mic.setOnClickListener { events.onMuteToggled() }
        input.setOnEditorActionListener { _, _, _ -> submit(); true }
        onClick(R.id.send) { submit() }
        onClick(R.id.keyboard) { isTyping = !isTyping }
        onClick(R.id.stop) { events.onStop() }
        onClick(R.id.card_close) { hideCard() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        super.onSizeChanged(w, h, oldW, oldH)
        // Its lower edge stays where it is, so what's new comes in at the top.
        if (w == oldW && h > oldH && !isTyping) {
            rolling?.cancel()
            rolling = play(350, rolledUp + h - oldH, 0f) { rolledUp = it }
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val inset = edge.strokeWidth / 2
        canvas.drawRoundRect(inset, rolledUp + inset, width - inset, height - inset, radius, radius, edge)
    }

    private fun unroll(part: View) {
        rolling?.cancel() // If this part was on its way out, that would still take it away.
        part.visibility = VISIBLE
    }

    /** Rolls the panel up over its topmost part, and then takes that away. */
    private fun rollUp(part: View) {
        if (part.visibility != VISIBLE) return
        rolling?.cancel()
        val margin = (part.layoutParams as MarginLayoutParams).bottomMargin
        rolling = play(150, rolledUp, (part.height + margin).toFloat(), onEnd = {
            part.visibility = GONE
            rolledUp = 0f
        }) { rolledUp = it }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        // The keyboard only opens for a window that already has focus.
        if (hasWindowFocus && isTyping) input.post { keyboard.showSoftInput(input, 0) }
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val wasOpen = isKeyboardOpen
        isKeyboardOpen = insets.isVisible(WindowInsets.Type.ime())
        // Putting the keyboard away is how people stop typing. The text is kept in case they come back.
        if (wasOpen && !isKeyboardOpen) post { isTyping = false }
        return super.onApplyWindowInsets(insets)
    }

    fun reset() {
        rolling?.cancel()
        card.visibility = GONE
        review.visibility = GONE
        input.text.clear()
        isTyping = false
    }

    /** Shows what's being said. The user's own words are dimmer. */
    fun showCaption(text: String, isFromUser: Boolean) =
        showWords(text, spokenFont, if (isFromUser) R.color.on_surface_variant else R.color.on_surface)

    /** Shows how things are, in a heavier font, so it doesn't look like something that was said. */
    fun showStatus(text: String) = showWords(text, statusFont, R.color.on_surface)

    private fun showWords(text: String, font: Typeface, color: Int) {
        caption.text = text.trim()
        val isSameSpeaker = caption.typeface == font && caption.currentTextColor == context.getColor(color)
        if (isSameSpeaker) return // Words are added several times a second, and moving each time would be restless.
        caption.typeface = font
        caption.setTextColor(context.getColor(color))
        caption.alpha = 0f
        caption.translationY = 4 * resources.displayMetrics.density
        caption.animate().alpha(1f).translationY(0f).setDuration(150)
    }

    fun showMuted(muted: Boolean) = mic.showMuted(muted)

    fun showLevel(level: Float) {
        mic.level = level
    }

    fun showCard(text: String, background: Int?, color: Int?) {
        card.backgroundTintList = ColorStateList.valueOf(background ?: Color.TRANSPARENT)
        // If only the background was asked for, the text still has to be readable on it.
        val readable = background?.let(context::readableOn) ?: context.getColor(R.color.on_surface)
        cardText.setTextColor(color ?: readable)
        findViewById<ImageButton>(R.id.card_close).imageTintList = ColorStateList.valueOf(readable)
        cardText.text = text.trim()
        findViewById<View>(R.id.card_scroll).scrollTo(0, 0)
        unroll(card)
    }

    fun hideCard() = rollUp(card)

    /** Waits for a tap on Allow or Don't allow. */
    suspend fun ask(question: String): Boolean {
        val answer = CompletableDeferred<Boolean>()
        val allow = findViewById<View>(R.id.review_allow)
        findViewById<TextView>(R.id.review_text).text = question
        allow.setOnClickListener { answer.complete(true) }
        onClick(R.id.review_deny) { answer.complete(false) }
        isTyping = false
        unroll(review)
        // The panel just grew under the user's finger, so ignore a tap that was already on its way.
        allow.isEnabled = false
        allow.postDelayed({ allow.isEnabled = true }, 500)
        try {
            return withTimeoutOrNull(60_000) { answer.await() } ?: false
        } finally {
            rollUp(review)
        }
    }

    private fun submit() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.text.clear()
        isTyping = false
        events.onTyped(text)
    }

    private fun onClick(id: Int, action: () -> Unit) = findViewById<View>(id).setOnClickListener { action() }
}

/** Grows with its text up to half the screen, then scrolls. */
class CardScroll(context: Context, attrs: AttributeSet) : ScrollView(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val limit = resources.displayMetrics.heightPixels / 2
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
    }
}
