package app.superfly

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.widget.ImageButton
import kotlin.math.abs
import kotlin.math.exp

/**
 * The microphone. The user's voice turns it and grows a soft ring around it, so they can see they're
 * being heard.
 */
class MicButton(context: Context, attrs: AttributeSet) : ImageButton(context, attrs) {
    private val density = resources.displayMetrics.density
    private val shape = context.getDrawable(R.drawable.shape_mic)!!.mutate()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.voice)
        alpha = 0x59
    }
    private var ring = 0f
    private var turn = 0f
    private var drawnAt = 0L

    /** How loud the user is, from 0 to 1. May be set from any thread. */
    @Volatile
    var level = 0f
        set(value) {
            val voice = if (value < 0.15f) 0f else value // The hum of a room isn't a voice.
            if (abs(voice - field) < 0.02f) return
            field = voice
            postInvalidateOnAnimation()
        }

    init {
        background = null
        foreground = context.getDrawable(R.drawable.bg_icon)
        scaleType = ScaleType.CENTER
        showMuted(false)
    }

    fun showMuted(muted: Boolean) {
        level = 0f
        shape.setTintList(if (muted) ColorStateList.valueOf(context.getColor(R.color.surface_container_highest)) else null)
        invalidate()
        setImageResource(if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic)
        imageTintList = ColorStateList.valueOf(context.getColor(if (muted) R.color.on_surface_variant else R.color.ink))
        contentDescription = context.getString(if (muted) R.string.unmute else R.string.mute)
    }

    override fun onDraw(canvas: Canvas) {
        followVoice()
        val x = width / 2
        val y = height / 2
        val size = (SHAPE * density).toInt()
        if (ring > 0f) canvas.drawCircle(x.toFloat(), y.toFloat(), size + RING * density * ring, paint)
        canvas.save()
        canvas.rotate(turn, x.toFloat(), y.toFloat())
        shape.setBounds(x - size, y - size, x + size, y + size)
        shape.draw(canvas)
        canvas.restore()
        super.onDraw(canvas)
    }

    /** It grows with the voice at once and sinks slowly, so it doesn't flicker between words. */
    private fun followVoice() {
        val elapsed = (drawingTime - drawnAt).coerceIn(0, 32)
        drawnAt = drawingTime
        ring = mix(ring, level, 1 - exp(-elapsed / if (level > ring) 30f else 160f))
        if (ring < 0.02f && level == 0f) ring = 0f
        if (ring == 0f) return
        if (ValueAnimator.areAnimatorsEnabled()) turn += ring * elapsed * 0.12f
        postInvalidateOnAnimation()
    }

    private companion object {
        // Both in dp, from the middle. The ring reaches a little past this view.
        const val SHAPE = 21f
        const val RING = 10f
    }
}
