package app.superfly

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Matrix
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.Build
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** The see-through layer over the whole screen: an edge while acting, taps as they land, and drawings. */
class StageView(context: Context) : View(context) {
    private class Pulse(val at: PointF, var progress: Float = 0f)

    /** A line that draws itself, with an optional note beside it. */
    private class Drawing(
        path: Path, val bounds: RectF, val color: Int, val isFreehand: Boolean, val hasArrow: Boolean, val note: Note?,
    ) {
        val measure = PathMeasure(path, false)
        var progress = 0f
    }

    private class Note(val text: StaticLayout, val box: RectF)

    private val density = resources.displayMetrics.density
    private val pointer = context.getColor(R.color.pointer)
    private val ink = context.getColor(R.color.ink)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** Smooths lines made of points. */
    private val smooth = CornerPathEffect(dp(12f))
    private val noteText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics)
    }

    /** All of Superfly's colours, around the screen. */
    private var edgeColors: SweepGradient? = null
    private val edgeTurn = Matrix()
    private val visiblePart = Path()
    private val tip = FloatArray(2)
    private val direction = FloatArray(2)

    private var corner = 0f
    private var edge = 0f
    private var edgeAnimator: ValueAnimator? = null
    private var pulse: Pulse? = null
    private val drawings = mutableListOf<Drawing>()

    var isActing = false
        set(value) {
            if (field == value) return
            field = value
            edgeAnimator?.cancel()
            edgeAnimator = play(if (value) 500 else 200, edge, if (value) 1f else 0f) { edge = it }
        }

    /** Where there are drawings and notes. */
    val drawnAreas: List<RectF>
        get() = drawings.flatMap { listOfNotNull(it.bounds, it.note?.box) }

    /** Called when drawings come or go. */
    var onDrawingsChanged: () -> Unit = {}

    fun pulse(at: PointF) {
        val next = Pulse(at).also { pulse = it }
        play(400) { next.progress = it }
    }

    fun circle(box: RectF, note: String?) {
        // Rows reach the sides of the screen, where the line would run into the one along the edge.
        val margin = dp(EDGE + 6)
        box.intersect(margin, margin, width - margin, height - margin)
        val radius = minOf(box.height() / 2, dp(20f))
        draw(Path().apply { addRoundRect(box, radius, radius, Path.Direction.CW) }, box, pointer, isFreehand = false, hasArrow = false, note)
    }

    fun stroke(points: List<PointF>, hasArrow: Boolean, color: Int?, note: String?) {
        val path = Path().apply {
            moveTo(points[0].x, points[0].y)
            for (point in points.drop(1)) lineTo(point.x, point.y)
        }
        val bounds = RectF(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
        draw(path, bounds, color ?: pointer, isFreehand = true, hasArrow, note)
    }

    fun clearDrawings() {
        if (drawings.isEmpty()) return
        drawings.clear()
        invalidate()
        onDrawingsChanged()
    }

    private fun draw(path: Path, bounds: RectF, color: Int, isFreehand: Boolean, hasArrow: Boolean, note: String?) {
        val next = Drawing(path, bounds, color, isFreehand, hasArrow, note?.let { place(it, bounds) })
        // One after the other, so that they can be followed.
        val delay = drawings.count { it.progress < 1f } * 150L
        drawings += next
        play(450, delay = delay) { next.progress = it }
        onDrawingsChanged()
    }

    /** Puts a note above what it's about, or below if there's no room or something's already there. */
    private fun place(note: String, about: RectF): Note {
        val room = minOf(width - dp(64f), dp(320f)).toInt()
        val textWidth = minOf(ceil(noteText.measureText(note)).toInt(), room)
        val text = StaticLayout.Builder.obtain(note, 0, note.length, noteText, textWidth)
            .setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).build()
        val wide = text.width + dp(32f)
        val high = text.height + dp(20f)
        val left = (about.centerX() - wide / 2).coerceIn(dp(16f), width - wide - dp(16f))
        fun boxAt(top: Float) = RectF(left, top, left + wide, top + high)

        val screen = dp(40f)..height - dp(40f)
        val above = boxAt(about.top - dp(14f) - high)
        val below = boxAt(about.bottom + dp(14f))
        val taken = drawnAreas
        val fitting = listOf(above, below).filter { it.top in screen && it.bottom in screen }
        val box = fitting.firstOrNull { box -> taken.none { RectF.intersects(it, box) } }
            ?: fitting.firstOrNull()
            ?: boxAt(screen.start)
        return Note(text, box)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            corner = insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat() ?: 0f
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        val colors = listOf(R.color.violet, R.color.coral, R.color.amber, R.color.mint, R.color.lavender, R.color.violet)
        edgeColors = SweepGradient(w / 2f, h / 2f, colors.map(context::getColor).toIntArray(), null)
    }

    override fun onDraw(canvas: Canvas) {
        if (edge > 0f) drawEdge(canvas)
        drawings.forEach { drawLine(canvas, it) }
        drawings.forEach { drawing -> drawing.note?.let { drawNote(canvas, it, drawing.progress) } }
        pulse?.takeIf { it.progress < 1f }?.let { drawPulse(canvas, it) }
    }

    private fun drawEdge(canvas: Canvas) {
        val inset = dp(EDGE) / 2
        val radius = (corner - inset).coerceAtLeast(0f)
        // The colours run half-way around as they appear, and then stay where they are.
        edgeTurn.setRotate(180 * edge, width / 2f, height / 2f)
        edgeColors?.setLocalMatrix(edgeTurn)
        line.shader = edgeColors
        style(EDGE, ink, edge)
        canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, line)
        line.shader = null
    }

    /** A ripple where Superfly taps. */
    private fun drawPulse(canvas: Canvas, pulse: Pulse) {
        fill.color = pointer
        fill.alpha = (0xE0 * (1 - pulse.progress)).toInt()
        canvas.drawCircle(pulse.at.x, pulse.at.y, dp(mix(8f, 32f, pulse.progress)), fill)
    }

    private fun drawLine(canvas: Canvas, drawing: Drawing) {
        val reached = drawing.measure.length * drawing.progress
        visiblePart.rewind()
        drawing.measure.getSegment(0f, reached, visiblePart, true)
        if (drawing.hasArrow && drawing.measure.getPosTan(reached, tip, direction)) {
            for (side in -1..1 step 2) {
                val angle = atan2(direction[1], direction[0]) + side * PI.toFloat() * 0.8f
                visiblePart.moveTo(tip[0] + cos(angle) * dp(18f), tip[1] + sin(angle) * dp(18f))
                visiblePart.lineTo(tip[0], tip[1])
            }
        }
        line.pathEffect = if (drawing.isFreehand) smooth else null
        // The outline keeps it visible on any background.
        style(8f, context.readableOn(drawing.color), 1f)
        canvas.drawPath(visiblePart, line)
        style(4f, drawing.color, 1f)
        canvas.drawPath(visiblePart, line)
        line.pathEffect = null
    }

    private fun drawNote(canvas: Canvas, note: Note, progress: Float) {
        val radius = minOf(note.box.height() / 2, dp(20f))
        val alpha = minOf(1f, progress * 2)
        style(4f, ink, alpha)
        canvas.drawRoundRect(note.box, radius, radius, line)
        fill.color = pointer
        fill.alpha = (255 * alpha).toInt()
        canvas.drawRoundRect(note.box, radius, radius, fill)
        noteText.alpha = (255 * alpha).toInt()
        canvas.save()
        canvas.translate(note.box.left + dp(16f), note.box.top + dp(10f))
        note.text.draw(canvas)
        canvas.restore()
    }

    private fun style(width: Float, color: Int, alpha: Float) {
        line.strokeWidth = dp(width)
        line.color = color
        line.alpha = (255 * alpha).toInt()
    }

    private fun dp(value: Float) = value * density

    private companion object {
        /** How wide the line around the screen is, in dp. */
        const val EDGE = 6f
    }
}

/** Ink or white, whichever shows up better on this colour. */
fun Context.readableOn(color: Int) = if (Color.luminance(color) > 0.18f) getColor(R.color.ink) else Color.WHITE
