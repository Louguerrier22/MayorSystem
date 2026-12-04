package mayorSystem.messaging

object MiniMessageSafety {
    private val placeholderRegex = Regex("%[^%\\s]+%")
    private val escapedTagRegex = Regex("\\\\<([^<>]+)>")
    private val colorTags = setOf(
        "black",
        "dark_blue",
        "dark_green",
        "dark_aqua",
        "dark_red",
        "dark_purple",
        "gold",
        "gray",
        "dark_gray",
        "blue",
        "green",
        "aqua",
        "red",
        "light_purple",
        "yellow",
        "white"
    )
    private val decorationTags = setOf(
        "bold",
        "b",
        "italic",
        "i",
        "underlined",
        "u",
        "strikethrough",
        "st",
        "obfuscated",
        "obf",
        "reset"
    )

    fun applyPlaceholderApiSafely(raw: String, resolver: (String) -> String): String =
        replaceTextPlaceholders(raw) { token ->
            sanitizeUntrustedMiniMessage(resolver(token))
        }

    fun replaceTextPlaceholders(template: String, replacement: (String) -> String?): String {
        var cursor = 0
        var inTag = false
        var quote: Char? = null
        var escaped = false
        return placeholderRegex.replace(template) { match ->
            while (cursor < match.range.first) {
                val ch = template[cursor++]
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    quote != null -> if (ch == quote) quote = null
                    inTag && (ch == '\'' || ch == '"') -> quote = ch
                    ch == '<' -> inTag = true
                    ch == '>' -> inTag = false
                }
            }
            if (inTag || escaped) match.value else replacement(match.value) ?: match.value
        }
    }

    fun sanitizeUntrustedMiniMessage(raw: String): String =
        escapeUntrustedMiniMessage(raw)

    fun escapeUntrustedMiniMessage(raw: String): String =
        buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '<' -> append("\\<")
                    else -> append(ch)
                }
            }
        }

    fun sanitizeTrustedFormattingMiniMessage(raw: String): String {
        val escaped = escapeUntrustedMiniMessage(raw)
        return escapedTagRegex.replace(escaped) { match ->
            val content = match.groupValues[1]
            if (isAllowedFormattingTag(content)) "<$content>" else match.value
        }
    }

    private fun isAllowedFormattingTag(content: String): Boolean {
        val body = content.removePrefix("/")
        val name = body.substringBefore(':').lowercase()
        val args = body.substringAfter(':', "")
        if (name in colorTags || name in decorationTags || isHexColor(name)) {
            return args.isBlank()
        }
        if (name == "gradient") {
            if (content.startsWith('/')) return args.isBlank()
            val colors = args.split(':').filter { it.isNotBlank() }
            return colors.size >= 2 && colors.all { it.lowercase() in colorTags || isHexColor(it) }
        }
        if (name == "rainbow") {
            return true
        }
        return false
    }

    private fun isHexColor(value: String): Boolean =
        value.length == 7 &&
            value[0] == '#' &&
            value.drop(1).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }


}
