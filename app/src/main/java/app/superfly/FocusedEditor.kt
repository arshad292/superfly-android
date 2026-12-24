package app.superfly

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.annotation.TargetApi
import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo

/**
 * The field that has the keyboard, reached the way a keyboard reaches it. Some apps leave their
 * text fields out of what accessibility services can see, and this still works there.
 */
@TargetApi(Build.VERSION_CODES.TIRAMISU)
class FocusedEditor private constructor(
    private val info: EditorInfo,
    private val connection: InputMethod.AccessibilityInputConnection,
) {
    val hint: String get() = (info.hintText ?: info.label)?.toString().orEmpty()
    val packageName: String get() = info.packageName.orEmpty()

    val isPassword: Boolean get() = isPasswordInput(info.inputType)

    val isSearch: Boolean get() = action == EditorInfo.IME_ACTION_SEARCH

    private val action: Int get() = info.imeOptions and EditorInfo.IME_MASK_ACTION

    fun replaceText(text: String) {
        connection.performContextMenuAction(android.R.id.selectAll)
        connection.commitText(text, 1, null)
    }

    fun submit() {
        val noAction = action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED
        if (noAction || info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) {
            connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        } else {
            connection.performEditorAction(action)
        }
    }

    companion object {
        fun of(service: AccessibilityService): FocusedEditor? {
            val method = service.inputMethod ?: return null
            if (!method.currentInputStarted) return null
            val info = method.currentInputEditorInfo?.takeIf { it.inputType != InputType.TYPE_NULL } ?: return null
            return FocusedEditor(info, method.currentInputConnection ?: return null)
        }
    }
}

internal fun isPasswordInput(inputType: Int): Boolean {
    val kind = inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
    return kind in setOf(
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
    )
}
