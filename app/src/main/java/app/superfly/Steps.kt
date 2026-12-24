package app.superfly

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.Transition
import android.transition.TransitionListenerAdapter
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * The setup steps, of which one is open at a time. Each is a header, with a mark and a title, and a
 * body. The last child isn't a step: it's there once Superfly is ready to use.
 */
class Steps(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private var done = emptySet<Int>()
    private var open: View? = null
    private val ticked = mutableSetOf<Int>()
    private lateinit var icons: Map<Int, Drawable>
    private val ready get() = getChildAt(childCount - 1)
    private val steps get() = (0 until childCount - 1).map { getChildAt(it) as ViewGroup }

    override fun onFinishInflate() {
        super.onFinishInflate()
        icons = steps.associate { it.id to it.icon.drawable }
        for (step in steps) step.header.setOnClickListener {
            when {
                step != open -> rearrange { open = step }
                ready.visibility == VISIBLE -> rearrange { open = null }
            }
        }
    }

    /** Shows what's [done], and opens [next] if that has changed. Both are the ids of steps. */
    fun update(done: Set<Int>, next: Int?, isReady: Boolean) {
        val isFirst = open == null && this.done.isEmpty()
        if (!isFirst && done == this.done) return
        rearrange {
            this.done = done
            open = next?.let { findViewById(it) }
            ready.visibility = if (isReady) VISIBLE else GONE
        }
    }

    /** One after the other, when the screen opens. */
    fun enter() {
        for (i in 0 until childCount) getChildAt(i).enter(i + 1)
    }

    /** Animates whatever [change] does to the steps. */
    fun rearrange(change: () -> Unit) {
        if (isLaidOut) TransitionManager.beginDelayedTransition(parent as ViewGroup, transition())
        change()
        for (step in steps) {
            val isDone = step.id in done
            step.isActivated = step == open
            step.getChildAt(1).visibility = if (step == open) VISIBLE else GONE
            step.header.stateDescription = context.getString(if (isDone) R.string.step_done else R.string.step_to_do)
            mark(step, isDone)
        }
    }

    /** Swaps a step's icon for a tick once it's done: the old one shrinks away and the new one grows. */
    private fun mark(step: ViewGroup, isDone: Boolean) {
        if (isDone == step.id in ticked) return
        if (isDone) ticked += step.id else ticked -= step.id
        val icon = step.icon
        val swap = Runnable { icon.setImageDrawable(if (isDone) context.getDrawable(R.drawable.ic_check) else icons[step.id]) }
        if (!isLaidOut) return swap.run()
        icon.animate().scaleX(0.25f).scaleY(0.25f).alpha(0f).setDuration(100).withEndAction {
            swap.run()
            icon.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(200)
        }
    }

    private fun transition() = TransitionSet()
        .addTransition(Fade(Fade.OUT).setDuration(100))
        .addTransition(ChangeBounds().setDuration(350))
        .addTransition(Fade(Fade.IN).setDuration(200).setStartDelay(100))
        .setInterpolator(AnimationUtils.loadInterpolator(context, R.interpolator.settle))
        .addListener(object : TransitionListenerAdapter() {
            override fun onTransitionEnd(transition: Transition) {
                open?.let { it.requestRectangleOnScreen(Rect(0, 0, it.width, it.height)) }
            }
        })

    private val ViewGroup.header get() = getChildAt(0) as ViewGroup
    private val ViewGroup.icon get() = (header.getChildAt(0) as ViewGroup).getChildAt(0) as ImageView
}

/** Keeps its lines short enough to read on a wide screen, by adding to its sides. */
class Column(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private val side = paddingStart
    private val widest = (480 * resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val spare = MeasureSpec.getSize(widthMeasureSpec) - widest
        val sides = maxOf(side, spare / 2)
        setPaddingRelative(sides, paddingTop, sides, paddingBottom)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
