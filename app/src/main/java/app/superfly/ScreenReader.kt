package app.superfly

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/** Something on screen, as it was described to the model. */
class Target(val node: AccessibilityNodeInfo, val label: String) {
    val viewId: String? get() = node.viewIdResourceName
    val packageName: String get() = node.packageName?.toString().orEmpty()
    val bounds: Rect get() = Rect().also(node::getBoundsInScreen)
    val center: PointF get() = bounds.let { PointF(it.exactCenterX(), it.exactCenterY()) }

    /** False once the element is gone or shows something else, as happens when a list recycles rows. */
    fun isStillCurrent(): Boolean = node.refresh() && node.isVisibleToUser && labelOf(node) == label
}

/** What's on screen at one moment. [isProtected] if Android won't show it to Superfly. */
class Snapshot(val lines: List<Line>, val isProtected: Boolean = false) {
    class Line(val text: String, val target: Target? = null, val position: String = "") {
        val isActionable: Boolean get() = target != null && isActionable(target.node)
    }

    /** The same for two moments that would read the same, even while things are still moving. */
    val content: String by lazy { lines.joinToString("\n") { it.text } }

    /** True while there's nothing to see yet, and for apps that draw everything themselves, such as games. */
    val isBlank: Boolean get() = !isProtected && lines.none { it.target != null }

    /** Whether a line that wasn't in [before] has any of the words in it, other than the field they were typed in. */
    fun hasNewMention(words: String, before: String): Boolean {
        val known = before.lines().toSet()
        val wanted = words.split(' ').filter { it.isNotBlank() }
        return lines.any { line ->
            line.target?.node?.isEditable == false && line.text !in known &&
                wanted.any { line.text.contains(it, ignoreCase = true) }
        }
    }

    /**
     * The elements that best match a label. More than one means the label isn't enough to go on.
     * Plain text only counts if no button or field matches.
     */
    fun find(wanted: String, accept: (Target) -> Boolean = { true }): List<Target> {
        val (actionable, plain) = lines.filter { it.target != null && accept(it.target) }.partition { it.isActionable }
        return bestMatches(actionable, wanted).ifEmpty { bestMatches(plain, wanted) }
    }

    private fun bestMatches(lines: List<Line>, wanted: String): List<Target> {
        val ranked = lines.mapNotNull { line -> matchRank(line.target!!.label, wanted)?.let { it to line.target } }
        val best = ranked.minOfOrNull { it.first } ?: return emptyList()
        val matches = ranked.filter { it.first == best }.map { it.second }.distinctBy { it.bounds }
        // A row and the switch inside it can share a name. The inner one is what was meant.
        return matches.filter { outer -> matches.none { it !== outer && outer.bounds.contains(it.bounds) } }
    }
}

/** Describes the screen as text with numbered elements, and captures it as an image. */
class ScreenReader(private val service: AccessibilityService) {
    private var nextId = 1

    // Ids are never reused, so an old id can only mean the element it was issued for.
    private val targets = object : LinkedHashMap<Int, Target>() {
        override fun removeEldestEntry(eldest: Map.Entry<Int, Target>) = size > 600
    }

    val screenBounds: Rect
        get() = service.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds

    val activePackage: String?
        get() = service.rootInActiveWindow?.packageName?.toString()

    @Synchronized
    fun target(id: Int): Target? = targets[id]

    fun snapshot(): Snapshot {
        val lines = mutableListOf<Snapshot.Line>()
        var isProtected = false
        for (window in appWindows()) {
            val root = window.root
            if (root != null) {
                lines += Snapshot.Line("App: ${root.packageName}")
                read(root, lines, positions(root), insideActionable = false)
            } else if (window.isActive) {
                // Such as permission prompts and Wi-Fi settings, which only open up to accessibility tools.
                isProtected = true
                lines += Snapshot.Line(
                    "“${window.title}” is on screen. Android protects it, so you can't read or tap it. " +
                        "Ask the user to do this part, or find another way.",
                )
            }
        }
        focusedEditor()?.takeIf { lines.none { line -> line.text.endsWith(FOCUSED) } }?.let {
            val hint = if (it.hint.isEmpty()) "" else " (\"${it.hint}\")"
            lines += Snapshot.Line("The keyboard is open for a field with no id$hint. Use type_text without an id.")
        }
        return Snapshot(lines, isProtected)
    }

    /** Writes a snapshot out for the model, giving every element it can act on an id. */
    @Synchronized
    fun describe(snapshot: Snapshot = snapshot()): String = buildString {
        for (line in snapshot.lines) {
            if (length > MAX_CHARS) {
                append("(There's more. Scroll to see it.)\n")
                break
            }
            if (line.position.isNotEmpty()) {
                targets[nextId] = line.target!!
                append('[').append(nextId++).append("] ")
            }
            append(line.text).append(line.position).append('\n')
        }
    }

    fun focusedEditor(): FocusedEditor? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) FocusedEditor.of(service) else null

    /** The element a touch at this point would land on, so that it gets the same review as any other tap. */
    fun actionableAt(x: Int, y: Int): Target? {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (!node.isVisibleToUser || !Rect().also(node::getBoundsInScreen).contains(x, y)) return null
            for (i in node.childCount - 1 downTo 0) node.getChild(i)?.let(::find)?.let { return it }
            return node.takeIf(::isActionable)
        }
        val window = windowAt(x, y) ?: return null
        return window.root?.let(::find)?.let { Target(it, labelOf(it)) }
    }

    fun isKeyboardAt(x: Int, y: Int): Boolean = windowAt(x, y)?.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD

    private fun windowAt(x: Int, y: Int): AccessibilityWindowInfo? = service.windows.firstOrNull {
        it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
            Rect().also(it::getBoundsInScreen).contains(x, y)
    }

    /** The largest thing on screen that scrolls. */
    fun mainScrollArea(): AccessibilityNodeInfo? = snapshot().lines
        .mapNotNull { it.target?.node }
        .filter { it.isScrollable }
        .maxByOrNull { node -> Rect().also(node::getBoundsInScreen).let { it.width() * it.height() } }

    /** The page's text, including what's further down if the app has it ready, as browsers do. */
    fun pageText(): String = buildString {
        fun collect(node: AccessibilityNodeInfo) {
            if (length > MAX_PAGE_CHARS) return
            ownText(node).takeIf { it.isNotEmpty() }?.let { append(it).append('\n') }
            node.children().forEach(::collect)
        }
        mainScrollArea()?.let(::collect)
        if (length > MAX_PAGE_CHARS) append("(The page goes on. Scroll down and read the screen for the rest.)")
    }

    /** Something with this name anywhere on the page, even off screen, if the app has it ready. */
    fun findOnPage(wanted: String): AccessibilityNodeInfo? {
        var best: Pair<Int, AccessibilityNodeInfo>? = null
        fun search(node: AccessibilityNodeInfo) {
            val rank = matchRank(ownText(node).ifEmpty { nameFromPage(node) }, wanted)
            if (rank != null && rank < (best?.first ?: Int.MAX_VALUE)) best = rank to node
            node.children().forEach(::search)
        }
        mainScrollArea()?.let(::search)
        return best?.second
    }

    /**
     * The windows the user is working in: the active one and any menu it opened. Others are left
     * out, such as the page behind a dialog, or one that's still sliding away. In split screen,
     * both apps count.
     */
    private fun appWindows(): List<AccessibilityWindowInfo> {
        val windows = service.windows
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val active = windows.firstOrNull { it.isActive && it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        val isSplit = windows.any { it.type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER }
        if (active == null || isSplit) return apps
        return apps.filter { it.id != active.id && it.parent?.id == active.id } + active
    }

    private fun read(
        node: AccessibilityNodeInfo,
        lines: MutableList<Snapshot.Line>,
        position: (AccessibilityNodeInfo) -> String,
        insideActionable: Boolean,
    ) {
        if (lines.size > MAX_LINES) return
        if (!node.isVisibleToUser) {
            // Google's newer sliders say that they aren't visible, only the thumb inside them.
            if (node.className == "android.widget.SeekBar") node.children().forEach { read(it, lines, position, insideActionable) }
            return
        }
        val actionable = isActionable(node)
        if (insideActionable && isIndicator(node)) return // It's part of its row's line.
        if (actionable || node.isScrollable) {
            val label = labelOf(node)
            lines += Snapshot.Line(roleOf(node) + nameOf(node, label) + stateOf(node), Target(node, label), position(node))
        } else if (!insideActionable) {
            ownText(node).takeIf { it.isNotEmpty() }?.let { lines += Snapshot.Line(it, Target(node, it)) }
        }
        node.children().forEach { read(it, lines, position, insideActionable || actionable) }
    }

    /** The label, or what the app's developer called an element that has none, such as an icon. */
    private fun nameOf(node: AccessibilityNodeInfo, label: String): String {
        val developerName = node.viewIdResourceName?.substringAfterLast('/')
        return when {
            label.isNotEmpty() -> " \"$label\""
            isActionable(node) && developerName != null -> " ($developerName)"
            else -> ""
        }
    }

    private fun stateOf(node: AccessibilityNodeInfo) = buildString {
        if (isSecret(node)) {
            append(" password")
        } else if (node.isEditable && !node.isShowingHintText && !node.text.isNullOrEmpty()) {
            append(" value=\"").append(node.text.toString().clean(200)).append('"')
        }
        switchIn(node)?.let { append(if (isOn(it)) " on" else " off") }
        percentOf(node)?.let { append(' ').append(it).append('%') }
        if (node.isSelected) append(" selected")
        if (!node.isEnabled) append(" disabled")
        if (node.isFocused && node.isEditable) append(FOCUSED)
    }

    /** Writes where things are, or for a full-screen page that's still sliding in, where they will be. */
    private fun positions(root: AccessibilityNodeInfo): (AccessibilityNodeInfo) -> String {
        val screen = screenBounds
        val page = Rect()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) root.getBoundsInWindow(page)
        val isFullScreen = page.width() == screen.width() && page.height() == screen.height()
        val frame = if (isFullScreen) Rect().also(root::getBoundsInScreen) else screen
        val box = Rect()
        return { node ->
            node.getBoundsInScreen(box)
            val x = (box.centerX() - frame.left) * 1000 / frame.width().coerceAtLeast(1)
            val y = (box.centerY() - frame.top) * 1000 / frame.height().coerceAtLeast(1)
            " @$x,$y"
        }
    }

    /** JPEG of the screen, or null when Android won't allow one or the user is typing a password. */
    suspend fun capture(): ByteArray? {
        val isTypingPassword = focusedEditor()?.isPassword == true ||
            service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let(::isSecret) == true
        if (isTypingPassword) return null

        val shot = suspendCancellableCoroutine<Bitmap?> { done ->
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                Dispatchers.Default.asExecutor(),
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val bitmap = result.hardwareBuffer.use { buffer ->
                            Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                        }
                        done.resume(bitmap)
                    }

                    override fun onFailure(errorCode: Int) = done.resume(null)
                },
            )
        } ?: return null
        val scale = minOf(1f, MAX_IMAGE_SIDE / maxOf(shot.width, shot.height))
        val scaled = Bitmap.createScaledBitmap(
            shot, (shot.width * scale).toInt(), (shot.height * scale).toInt(), true,
        )
        return ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, 60, it) }.toByteArray()
    }

    private companion object {
        const val MAX_CHARS = 9_000
        const val MAX_LINES = 400
        const val MAX_PAGE_CHARS = 16_000
        const val MAX_IMAGE_SIDE = 1280f
        const val FOCUSED = " focused"
    }
}

private fun isActionable(node: AccessibilityNodeInfo) =
    node.isClickable || node.isEditable || node.isCheckable || node.isLongClickable || percentOf(node) != null

/** How far along a slider is, or null if the element isn't one. Progress bars look alike, but can't be moved. */
internal fun percentOf(node: AccessibilityNodeInfo): Int? {
    val range = node.rangeInfo?.takeIf { it.max > it.min } ?: return null
    if (AccessibilityAction.ACTION_SET_PROGRESS !in node.actionList) return null
    return ((range.current - range.min) * 100 / (range.max - range.min)).roundToInt()
}

/** A switch or radio button that only shows a row's state. The row is what gets tapped. */
private fun isIndicator(node: AccessibilityNodeInfo) = node.isCheckable && !node.isClickable

/** The element itself if it can be on or off, or else the indicator inside it. */
private fun switchIn(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    if (node.isCheckable) return node
    if (!isActionable(node)) return null
    return node.children().filterNot { it.isClickable }.firstNotNullOfOrNull { child ->
        child.takeIf(::isIndicator) ?: child.children().firstOrNull(::isIndicator)
    }
}

private fun AccessibilityNodeInfo.children() = (0 until childCount).asSequence().mapNotNull(::getChild)

/** Passwords count as secret even while the app is showing them. */
private fun isSecret(node: AccessibilityNodeInfo) = node.isPassword || isPasswordInput(node.inputType)

@Suppress("DEPRECATION") // Its replacement only exists on Android 16 and later.
private fun isOn(node: AccessibilityNodeInfo) = node.isChecked

private fun roleOf(node: AccessibilityNodeInfo): String {
    val type = node.className?.toString().orEmpty().substringAfterLast('.')
    return when {
        node.isEditable -> "field"
        node.isCheckable -> "switch"
        percentOf(node) != null -> "slider"
        "Button" in type -> "button"
        isActionable(node) -> "item"
        else -> "scroll area"
    }
}

private fun ownText(node: AccessibilityNodeInfo): String {
    if (isSecret(node)) return ""
    return (node.text?.takeIf { it.isNotBlank() } ?: node.contentDescription)?.toString().orEmpty().clean(2_000)
}

/** What a web page calls a field, list or checkbox. Since Android 16, browsers keep it apart from the text. */
private fun nameFromPage(node: AccessibilityNodeInfo): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) node.supplementalDescription?.toString().orEmpty() else ""

@Suppress("DEPRECATION") // labeledBy has a replacement, but only on Android 16 and later.
private fun labelOf(node: AccessibilityNodeInfo): String {
    if (node.isEditable) {
        return listOf(node.hintText, node.contentDescription, nameFromPage(node), node.labeledBy?.text)
            .firstOrNull { !it.isNullOrBlank() }?.toString().orEmpty().clean(80)
    }
    val own = listOf(nameFromPage(node), ownText(node)).filter { it.isNotBlank() }
    if (own.isNotEmpty() || !isActionable(node)) return own.distinct().joinToString(LABEL_SEPARATOR).clean(200)

    val parts = mutableListOf<String>()
    fun collect(from: AccessibilityNodeInfo) {
        for (child in from.children()) {
            // A button inside a row is listed, and named, on its own.
            val isSeparate = isActionable(child) && !isIndicator(child)
            if (parts.size >= 6 || !child.isVisibleToUser || isSeparate) continue
            ownText(child).takeIf { it.isNotEmpty() }?.let(parts::add)
            collect(child)
        }
    }
    collect(node)
    return parts.distinct().joinToString(LABEL_SEPARATOR).clean(200)
}

private fun String.clean(max: Int): String = replace(Regex("\\s+"), " ").trim().let {
    if (it.length > max) it.take(max) + "…" else it
}
