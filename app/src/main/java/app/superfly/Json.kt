package app.superfly

import org.json.JSONArray
import org.json.JSONObject

internal fun json(vararg entries: Pair<String, Any>) = JSONObject(entries.toMap())

internal fun jsonArray(vararg items: Any) = JSONArray(items.toList())

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).map(::getJSONObject)

internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).map(::getString)
