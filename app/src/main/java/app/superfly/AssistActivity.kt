package app.superfly

import android.app.Activity
import android.os.Bundle

/**
 * Starts or stops a session when the user holds the power button or swipes from a corner. Android
 * opens this if they made Superfly their digital assistant. It never shows anything itself.
 */
class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SuperflyService.running?.toggleSession() ?: MainActivity.open(this)
        finish()
    }
}
