package app.glyph.library

data class Named(val title: String, val author: String?)

private val EXT = Regex("""\.(pdf|epub)$""", RegexOption.IGNORE_CASE)
private val SEPARATORS = Regex("""[_.]""")
private val SPACES = Regex("""\s+""")
private val CAMEL = Regex("""(?<=\p{Ll})(?=\p{Lu})|(?<=\p{Lu})(?=\p{Lu}\p{Ll})""")
private val AUTHOR_TITLE = Regex("""^(.+?) [-–—] (.+)$""")

/** Title (and author when the name is clearly "Author - Title") from a file name. Pure; Unicode-safe. */
fun nameFromFile(fileName: String): Named {
    val s = SPACES.replace(SEPARATORS.replace(fileName.replace(EXT, ""), " "), " ").trim()
    AUTHOR_TITLE.matchEntire(s)?.let { m ->
        val (a, t) = m.destructured
        // clearly that pattern = exactly one separator; "A - B - C" stays a plain title
        if (!AUTHOR_TITLE.matches(t)) return Named(split(t), split(a))
    }
    return Named(split(s).ifEmpty { "Untitled" }, null)
}

private fun split(s: String) = if (' ' in s) s else CAMEL.replace(s, " ")
