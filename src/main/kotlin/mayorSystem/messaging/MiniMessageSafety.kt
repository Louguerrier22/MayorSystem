package mayorSystem.messaging

object MiniMessageSafety {
    private val placeholderRegex = Regex("%[^%\\s]+%")
    private val simpleTag = Regex("</?[!?#]?[a-zA-Z0-9_-]+(?::[a-zA-Z0-9!?#_.,/+=-]+)*>")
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
        if ('%' !in template || '\\' in template) return template
        val tags = simpleTag.findAll(template).map { it.range }.toList()
        var cursor = 0
        for (tag in tags) {
            if (template.indexOf('<', cursor) != tag.first) return template
            cursor = tag.last + 1
        }
        if (template.indexOf('<', cursor) >= 0) return template

        fun replaceSegment(start: Int, end: Int): String =
            placeholderRegex.replace(template.substring(start, end)) { match ->
                replacement(match.value) ?: match.value
            }

        return buildString(template.length) {
            var start = 0
            for (tag in tags) {
                append(replaceSegment(start, tag.first))
                append(template, tag.first, tag.last + 1)
                start = tag.last + 1
            }
            append(replaceSegment(start, template.length))
        }
    }

    fun sanitizeUntrustedMiniMessage(raw: String): String =
        escapeUntrustedMiniMessage(raw)

    /**
     * Escapes player-written text that is later passed through PlaceholderAPI. A fullwidth percent sign
     * keeps the text readable while stopping it from forming a `%identifier%` token.
     */
    fun escapeUntrustedPlayerText(raw: String): String =
        escapeUntrustedMiniMessage(raw).replace('%', '％')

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
