package app.superfly

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

/** Android's handle on the screen. It shows the bubble, and only watches the screen during a session. */
class SuperflyService : AccessibilityService(), Overlay.Events {
    @Volatile
    var lastScreenChange = 0L
        private set

    private var overlay: Overlay? = null
    private var session: Session? = null

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            session?.end()
        }
    }

    override fun onServiceConnected() {
        showBubble()
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        running = this
        if (MainActivity.isWaitingForControl) MainActivity.open(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName == packageName) return
        lastScreenChange = SystemClock.uptimeMillis()
        val moved = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED
        // The status bar reports changes too, which have nothing to do with the app below it.
        if (moved && event.windowId == rootInActiveWindow?.windowId) overlay?.onScreenMoved()
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (session == null) showBubble() else overlay?.onRotated()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        running = null
        session?.end()
        overlay?.removeAll()
        overlay = null
        unregisterReceiver(screenOff)
        return super.onUnbind(intent)
    }

    fun toggleSession() = if (session == null) onStart() else onStop()

    override fun onStart() {
        val overlay = overlay ?: return
        if (session != null) return
        val key = ApiKey.get(this)
        if (key == null) {
            overlay.showNotice(getString(R.string.error_no_key))
            MainActivity.open(this)
            return
        }
        listenForChanges(true)
        session = Session(this, overlay, key) { message ->
            session = null
            listenForChanges(false)
            showBubble()
            message?.let { this.overlay?.showNotice(it) }
        }
        session?.start()
    }

    override fun onStop() {
        session?.end()
    }

    override fun onTyped(text: String) {
        session?.type(text)
    }

    override fun onMuteToggled() {
        if (session?.toggleMute() == false) MainActivity.open(this)
    }

    override fun onTouchElsewhere() {
        session?.onUserTouch()
    }

    /** Puts the bubble up, with new views if the ones there no longer suit the phone's theme, text size or language. */
    private fun showBubble() {
        val config = resources.configuration
        val changed = config.diff(overlay?.config ?: Configuration())
        val redraw = ActivityInfo.CONFIG_UI_MODE or ActivityInfo.CONFIG_FONT_SCALE or
            ActivityInfo.CONFIG_DENSITY or ActivityInfo.CONFIG_LOCALE
        if (overlay == null || changed and redraw != 0) {
            overlay?.removeAll()
            overlay = Overlay(this, this)
        }
        overlay?.showBubble()
    }

    /** Between sessions Android tells Superfly nothing about the screen, and it costs no battery. */
    private fun listenForChanges(listen: Boolean) {
        serviceInfo = serviceInfo.apply {
            eventTypes = if (listen) SCREEN_CHANGES else 0
        }
    }

    companion object {
        /** The service, while the user has screen control turned on. */
        @SuppressLint("StaticFieldLeak") // Cleared when Android unbinds it.
        var running: SuperflyService? = null
            private set

        private const val SCREEN_CHANGES = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOWS_CHANGED or
            AccessibilityEvent.TYPE_VIEW_SCROLLED
    }
}
