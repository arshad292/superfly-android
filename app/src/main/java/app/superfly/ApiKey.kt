package app.superfly

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The user's Gemini key, in this app's private storage. Backups are off in the manifest. */
object ApiKey {
    private const val MODEL_INFO = "https://generativelanguage.googleapis.com/v1beta/$MODEL"

    private fun prefs(context: Context) = context.getSharedPreferences("superfly", Context.MODE_PRIVATE)

    fun get(context: Context): String? = prefs(context).getString("gemini_api_key", null)

    fun set(context: Context, key: String) = prefs(context).edit().putString("gemini_api_key", key).apply()

    /** Gemini's reason for refusing a key, or null if it's fine or can't be checked right now. */
    suspend fun problemWith(key: String, url: String = MODEL_INFO): String? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("x-goog-api-key", key).build()
        try {
            http.newBuilder().callTimeout(8, TimeUnit.SECONDS).build().newCall(request).execute().use { response ->
                if (response.code !in setOf(400, 401, 403)) return@use null
                runCatching { JSONObject(response.body.string()).getJSONObject("error").getString("message") }
                    .getOrDefault("HTTP ${response.code}")
            }
        } catch (_: IOException) {
            null
        }
    }
}
