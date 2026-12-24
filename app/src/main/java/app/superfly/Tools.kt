package app.superfly

import android.content.Intent
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/** The tools Superfly offers the model, in the form Gemini expects. [PhoneActions] carries them out. */
object Tools {
    /** These talk to the user rather than act on the phone, so the user's panel stays up. */
    val communicating = setOf("point_at", "draw", "show_text", "set_pace")

    const val END_SESSION = "end_session"

    val settingsPages = mapOf(
        "all" to Settings.ACTION_SETTINGS,
        "wifi" to Settings.ACTION_WIFI_SETTINGS,
        "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
        "airplane_mode" to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
        "mobile_network" to Settings.ACTION_NETWORK_OPERATOR_SETTINGS,
        "display" to Settings.ACTION_DISPLAY_SETTINGS,
        "sound" to Settings.ACTION_SOUND_SETTINGS,
        "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
        "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
        "apps" to Settings.ACTION_APPLICATION_SETTINGS,
        "default_apps" to Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
        "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
        "security" to Settings.ACTION_SECURITY_SETTINGS,
        "privacy" to Settings.ACTION_PRIVACY_SETTINGS,
        "accounts" to Settings.ACTION_SYNC_SETTINGS,
        "date_and_time" to Settings.ACTION_DATE_SETTINGS,
        "language" to Settings.ACTION_LOCALE_SETTINGS,
        "keyboard" to Settings.ACTION_INPUT_METHOD_SETTINGS,
        "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
        "about_phone" to Settings.ACTION_DEVICE_INFO_SETTINGS,
    )

    private val id = "id" to number("Element id from the latest screen")
    private val label = "label" to string("The element's name as shown on screen, instead of an id")
    private val review = "needs_review" to flag(
        "True if this sends, posts, buys, pays, deletes, or changes something hard to undo",
    )

    private val actions = listOf(
        Tool("tap", "Tap an element.", listOf(id, label, review)),
        Tool("long_press", "Press and hold an element.", listOf(id, label, review)),
        Tool(
            "type_text",
            "Replace the text in a field. Also works on search bars that open a new page. Leave out both id and " +
                "label to use the field that has the keyboard.",
            listOf(
                "text" to string("The full text the field should hold"), id, label,
                "submit" to flag("Press Enter afterwards"), review,
            ),
            required = listOf("text"),
        ),
        Tool(
            "set_slider", "Move a slider, such as brightness or volume.",
            listOf(id, label, "percent" to number("0 to 100"), review), required = listOf("percent"),
        ),
        Tool(
            "scroll", "Scroll the page or list.",
            listOf(
                "direction" to choice("up", "down", "left", "right"),
                "until" to string("Keep scrolling until something with this name is on screen"),
                "id" to number("Scroll area to use. Leave out for the main one."),
            ),
            required = listOf("direction"),
        ),
        Tool(
            "tap_at", "Tap a point seen in the video. Only for things with no name or id, such as games and maps.",
            listOf("x" to number("0 left to 1000 right"), "y" to number("0 top to 1000 bottom"), review),
            required = listOf("x", "y"),
        ),
        Tool(
            "swipe", "Drag between two points, 0 to 1000 on each axis. For maps, games and dismissing things.",
            listOf(
                "x1" to number("Start x"), "y1" to number("Start y"), "x2" to number("End x"), "y2" to number("End y"),
                "ms" to number("Duration, 50 to 2000"), review,
            ),
            required = listOf("x1", "y1", "x2", "y2"),
        ),
        Tool("open_app", "Open an installed app.", listOf("name" to string("App name")), required = listOf("name")),
        Tool(
            "open_settings", "Go straight to a page of the phone's settings.",
            listOf("page" to choice(*settingsPages.keys.toTypedArray())), required = listOf("page"),
        ),
        Tool(
            "open_link",
            "Open a link in the app it belongs to. Often the quickest way in: a web address or search, geo: and " +
                "google.navigation: for maps, tel: to fill in a number, sms: and mailto: to start a draft. The user is " +
                "asked about web addresses other than front pages, searches and maps.",
            listOf("link" to string("The full link"), review), required = listOf("link"),
        ),
        Tool(
            "navigate", "Go somewhere system-wide.",
            listOf("to" to choice("back", "home", "recents", "notifications", "quick_settings")),
            required = listOf("to"),
        ),
    )

    private val steps = Tool(
        "steps",
        "Do several actions in a row. Use it whenever you can tell what comes next, because it's much faster than " +
            "one at a time. It waits for each screen, stops at the first step that doesn't work, and returns the screen.",
        listOf(
            "steps" to json(
                "type" to "ARRAY",
                "items" to objectOf(
                    listOf("tool" to choice(*actions.map { it.name }.toTypedArray())) +
                        actions.flatMap { it.properties }.distinctBy { it.first },
                    required = listOf("tool"),
                ),
            ),
        ),
        required = listOf("steps"),
    )

    private val others = listOf(
        Tool(
            "read_screen",
            "Read the current screen as text. Actions already return it, so this is for a first look or a second one.",
            listOf(
                "wait_for" to string("Wait up to 10 seconds for something with this name to appear"),
                "whole_page" to flag("Return all the text of an article or other long page, not just what's on screen"),
            ),
        ),
        Tool(
            "point_at", "Circle something to show the user, without touching it. Use an id, a label, or x and y.",
            listOf(
                id, label, "x" to number("0 to 1000"), "y" to number("0 to 1000"),
                "note" to string("A few words shown beside it"),
                "keep" to flag("Keep what's already drawn, to show several things at once"),
            ),
        ),
        Tool(
            "draw", "Draw on top of the screen: arrows, underlines, simple sketches.",
            listOf(
                "strokes" to json(
                    "type" to "ARRAY",
                    "items" to objectOf(
                        listOf(
                            "points" to json(
                                "type" to "ARRAY", "items" to json("type" to "INTEGER"),
                                "description" to "x1, y1, x2, y2 and so on, 0 to 1000 on each axis",
                            ),
                            "arrow" to flag("End in an arrowhead"),
                            "color" to string("As #RRGGBB"),
                            "note" to string("A few words shown beside it"),
                        ),
                        required = listOf("points"),
                    ),
                ),
                "keep" to flag("Keep what's already drawn"),
            ),
            required = listOf("strokes"),
        ),
        Tool(
            "show_text", "Show text on a card the user can read and scroll. For anything longer than a sentence or two.",
            listOf(
                "text" to string("Plain text. Leave empty to take the card away."),
                "background" to string("Only if the user asks for one, as #RRGGBB"),
                "color" to string("Only if the user asks for one, as #RRGGBB"),
            ),
            required = listOf("text"),
        ),
        Tool(
            "set_pace", "Change how fast you act, when the user asks. Slow circles each thing before touching it.",
            listOf("pace" to choice("slow", "normal")), required = listOf("pace"),
        ),
        Tool(END_SESSION, "End the session, once the user says they're done.", emptyList()),
    )

    val declarations: JSONArray = JSONArray((listOf(steps) + actions + others).map { it.declaration() })

    private class Tool(
        val name: String,
        val description: String,
        val properties: List<Pair<String, JSONObject>>,
        val required: List<String> = emptyList(),
    ) {
        fun declaration() = json("name" to name, "description" to description)
            // Each action depends on the screen the last one led to.
            .put("behavior", "BLOCKING")
            .apply { if (properties.isNotEmpty()) put("parameters", objectOf(properties, required)) }
    }

    private fun objectOf(properties: List<Pair<String, JSONObject>>, required: List<String>) =
        json("type" to "OBJECT", "properties" to JSONObject(properties.toMap()))
            .apply { if (required.isNotEmpty()) put("required", JSONArray(required)) }

    private fun number(description: String) = json("type" to "INTEGER", "description" to description)
    private fun string(description: String) = json("type" to "STRING", "description" to description)
    private fun flag(description: String) = json("type" to "BOOLEAN", "description" to description)
    private fun choice(vararg values: String) = json("type" to "STRING", "enum" to JSONArray(values.toList()))
}
