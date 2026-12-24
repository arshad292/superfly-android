package app.superfly

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Setup: a key, the microphone and screen control. After that, everything happens in the overlay. */
class MainActivity : Activity() {
    private val scope = MainScope()
    private val keyInput by lazy { findViewById<EditText>(R.id.key_input) }
    private val keyProblem by lazy { findViewById<TextView>(R.id.key_problem) }
    private val saveButton by lazy { findViewById<Button>(R.id.key_save) }
    private val steps by lazy { findViewById<Steps>(R.id.steps) }
    private var isReplacingKey = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }

        saveButton.setOnClickListener { saveKey() }
        keyInput.setOnEditorActionListener { _, action, _ ->
            (action == EditorInfo.IME_ACTION_DONE).also { if (it) saveKey() }
        }
        onClick(R.id.key_get) { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))) }
        onClick(R.id.key_replace) {
            isReplacingKey = true
            steps.rearrange { refresh() }
            keyInput.requestFocus()
        }
        onClick(R.id.mic_allow) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 0) }
        onClick(R.id.control_open) { openAccessibilitySettings() }
        onClick(R.id.control_app_info) { openAppInfo() }
        onClick(R.id.assist_open) { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }

        if (savedInstanceState == null) {
            dropParachute()
            steps.enter()
        }
    }

    override fun onResume() {
        super.onResume()
        isWaitingForControl = false
        refresh()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        // After two refusals Android stops asking, and only its settings can grant it.
        if (results.firstOrNull() == PackageManager.PERMISSION_DENIED &&
            !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        ) {
            openAppInfo()
        }
        refresh()
    }

    /** It comes in from above and swings to rest. */
    private fun dropParachute() {
        val parachute = findViewById<View>(R.id.parachute)
        val height = 180 * resources.displayMetrics.density
        val rest = parachute.rotation
        (parachute.parent as View).clipToOutline = true // It appears at the edge of its card.
        parachute.translationY = -height
        parachute.play(900, delay = SPLASH_MS) {
            parachute.translationY = mix(-height, 0f, it)
            parachute.rotation = mix(-rest, rest, it)
        }
    }

    private fun saveKey() {
        val key = keyInput.text.toString().trim()
        if (key.isEmpty() || !saveButton.isEnabled) return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(keyInput.windowToken, 0)
        showKeyProblem(null)
        saveButton.isEnabled = false
        saveButton.setText(R.string.step_key_checking)
        scope.launch {
            val looksLikeKey = key.all { it in '!'..'~' }
            val problem = if (looksLikeKey) ApiKey.problemWith(key) else getString(R.string.step_key_malformed)
            saveButton.isEnabled = true
            saveButton.setText(R.string.step_key_save)
            if (problem != null) return@launch showKeyProblem(problem)
            ApiKey.set(this@MainActivity, key)
            keyInput.text.clear()
            isReplacingKey = false
            refresh()
        }
    }

    private fun showKeyProblem(problem: String?) {
        keyProblem.text = problem
        show(R.id.key_problem, problem != null)
    }

    private fun refresh() {
        val hasKey = ApiKey.get(this) != null
        val hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val hasControl = getSystemService(AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo.serviceInfo.packageName == packageName }

        val isAssistant = getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)

        steps.update(
            done = buildSet {
                if (hasKey) add(R.id.step_key)
                if (hasMic) add(R.id.step_mic)
                if (hasControl) add(R.id.step_control)
                if (isAssistant) add(R.id.step_assist)
            },
            next = when {
                !hasKey -> R.id.step_key
                !hasMic -> R.id.step_mic
                !hasControl -> R.id.step_control
                else -> null
            },
            isReady = hasKey && hasControl,
        )
        show(R.id.key_form, !hasKey || isReplacingKey)
        show(R.id.key_replace, hasKey && !isReplacingKey)
        show(R.id.mic_allow, !hasMic)
        show(R.id.control_form, !hasControl)
        show(R.id.assist_open, !isAssistant)
    }

    private fun openAccessibilitySettings() {
        isWaitingForControl = true
        val service = ComponentName(this, SuperflyService::class.java).flattenToString()
        startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                // Undocumented, but Android's own Settings app scrolls to this row and flashes it.
                .putExtra(":settings:fragment_args_key", service)
                .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", service) }),
        )
    }

    private fun openAppInfo() = startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
    )

    private fun onClick(id: Int, action: () -> Unit) = findViewById<View>(id).setOnClickListener { action() }

    private fun show(id: Int, visible: Boolean) {
        findViewById<View>(id).visibility = if (visible) View.VISIBLE else View.GONE
    }

    companion object {
        /** Whether the user is off in Settings to turn on screen control, and should be brought back here. */
        var isWaitingForControl = false

        /** Opens setup in a task of its own, or brings it back if it's already open somewhere. */
        fun open(from: Context) = from.startActivity(
            Intent(from, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }
}
