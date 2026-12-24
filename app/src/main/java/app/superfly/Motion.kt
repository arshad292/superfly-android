package app.superfly

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.AnimationUtils

/**
 * Moves something in this view. Nothing here ever loops: the screen is sent to Gemini whenever it
 * changes, and every picture has a price. [onEnd] is also called if it's cancelled.
 */
fun View.play(
    ms: Long,
    from: Float = 0f,
    to: Float = 1f,
    delay: Long = 0,
    onEnd: () -> Unit = {},
    onValue: (Float) -> Unit,
): ValueAnimator = ValueAnimator.ofFloat(from, to).apply {
    duration = ms
    startDelay = delay
    interpolator = AnimationUtils.loadInterpolator(context, R.interpolator.settle)
    addUpdateListener {
        onValue(it.animatedValue as Float)
        invalidate()
    }
    addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) = onEnd()
    })
    start()
}

fun mix(from: Float, to: Float, amount: Float) = from + (to - from) * amount

/** How long Android's splash screen still covers a screen that's opening. */
const val SPLASH_MS = 300L

/** Comes in as the [place]th thing on a screen that's opening. */
fun View.enter(place: Int) {
    alpha = 0f
    translationY = 12 * resources.displayMetrics.density
    animate().alpha(1f).translationY(0f).setDuration(300).setStartDelay(SPLASH_MS + place * 100)
        .setInterpolator(AnimationUtils.loadInterpolator(context, R.interpolator.settle))
}
