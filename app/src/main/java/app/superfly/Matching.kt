package app.superfly

/** Separates the pieces of a label that was put together from several texts, such as a list row's. */
internal const val LABEL_SEPARATOR = " · "

internal class App(val name: String, val packageName: String)

/** How well a label matches what the model asked for: 0 is exact, higher is looser, null is no match. */
internal fun matchRank(label: String, wanted: String): Int? {
    val name = label.simplified()
    val query = wanted.simplified()
    return when {
        query.isEmpty() -> null
        name == query -> 0
        label.substringBefore(LABEL_SEPARATOR).simplified() == query -> 1
        name.startsWith("$query ") -> 2
        " $query " in " $name " -> 3
        // Scripts such as Chinese don't separate words, so a match inside one is as good as it gets.
        query.any { it.isIdeographic() } && query in name -> 4
        else -> null
    }
}

/** The app that a spoken name most likely means: "You Tube" is YouTube, and "Google Chrome" is Chrome. */
internal fun matchApp(apps: List<App>, wanted: String): App? {
    fun String.compact() = simplified().replace(" ", "")
    return apps.firstOrNull { it.name.compact() == wanted.compact() }
        ?: apps.filter { matchRank(it.name, wanted) != null }.minByOrNull { it.name.length }
        ?: apps.filter { matchRank(wanted, it.name) != null }.maxByOrNull { it.name.length }
}

private fun String.simplified() = lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim()

private fun Char.isIdeographic() = Character.UnicodeScript.of(code) in setOf(
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.HANGUL, Character.UnicodeScript.THAI,
)
