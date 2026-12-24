package app.superfly

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gemini refuses the whole session if one declaration is malformed, so check them all here. */
class ToolsTest {
    private val tools = Tools.declarations.objects()

    private fun check(schema: JSONObject, where: String) {
        when (val type = schema.getString("type")) {
            "OBJECT" -> {
                val properties = schema.getJSONObject("properties")
                assertTrue("$where has no properties", properties.length() > 0)
                properties.keys().forEach { check(properties.getJSONObject(it), "$where.$it") }
                schema.optJSONArray("required").strings().forEach { assertTrue("$where.$it", properties.has(it)) }
            }
            "ARRAY" -> check(schema.getJSONObject("items"), "$where[]")
            else -> assertTrue("$where is a $type", type in setOf("STRING", "INTEGER", "BOOLEAN"))
        }
    }

    @Test fun `every declaration is well formed`() {
        for (tool in tools) {
            assertTrue(tool.getString("name"), tool.getString("description").isNotBlank())
            tool.optJSONObject("parameters")?.let { check(it, tool.getString("name")) }
        }
        assertEquals(tools.size, tools.distinctBy { it.getString("name") }.size)
    }

    @Test fun `steps takes the actions, but nothing that talks to the user or ends the session`() {
        val step = tools.single { it.getString("name") == "steps" }
            .getJSONObject("parameters").getJSONObject("properties").getJSONObject("steps").getJSONObject("items")
        val names = step.getJSONObject("properties").getJSONObject("tool").getJSONArray("enum").strings()
        assertTrue("tap" in names && "open_app" in names)
        assertTrue(names.none { it in Tools.communicating || it == Tools.END_SESSION || it == "steps" })
        assertTrue(tools.map { it.getString("name") }.containsAll(names))
    }

    @Test fun `the setup names every installed app, and keeps the vocabulary within Gemini's limit`() {
        val setup = sessionSetup((1..150).map { "App $it" })
        assertTrue("App 150" in setup.getJSONObject("systemInstruction").toString())
        assertEquals(100, setup.getJSONObject("inputAudioTranscription").getJSONArray("customVocabulary").length())
        assertEquals(MODEL, setup.getString("model"))
    }
}
