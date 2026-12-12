package app.aster.aster_keyboard.settings

/** Authoritative bounds for persisted preferences and platform-channel updates. */
object SettingsConstraints {
    private val ranges = mapOf(
        "keyHeight" to 42..66,
        "keySpacing" to 0..5,
        "keyCornerRadius" to 0..18,
        "longPressDelay" to 200..800,
    )
    fun integer(key: String, value: Number): Int {
        val range = requireNotNull(ranges[key]) { "Unknown integer setting" }
        val number = value.toDouble()
        require(number.isFinite()) { "Setting must be a finite number" }
        return number.coerceIn(range.first.toDouble(), range.last.toDouble()).toInt()
    }

    /**
     * Letters (by code point, matching Dart's `\p{L}`), apostrophes and hyphens.
     * Checking UTF-16 chars would reject letters outside the Basic Multilingual Plane.
     */
    fun isPersonalWord(word: String): Boolean = word.isNotEmpty() && word.length <= 40 &&
        word.codePoints().allMatch { Character.isLetter(it) || it == '\''.code || it == '-'.code || it == '’'.code }

    /**
     * Applies [patch] to [current], a complete [KeyboardSettings.toMap], and returns the values
     * to persist. Throws [IllegalArgumentException] for unknown keys, wrong types or invalid values.
     */
    fun merge(current: Map<String, Any>, patch: Map<*, *>): Map<String, Any> {
        val values = current.toMutableMap()
        patch.forEach { (key, value) ->
            require(key is String && key in values) { "Unknown keyboard setting" }
            values[key] = when (values[key]) {
                is Boolean -> { require(value is Boolean); value }
                is Int -> { require(value is Number); integer(key, value) }
                is Double -> { require(value is Number && value.toDouble().isFinite()); value.toDouble().coerceIn(0.0, .85) }
                else -> { require(value is String); value }
            }
        }
        require(values["theme"] in listOf("system", "light", "dark")) { "Choose a valid theme" }
        require(values["oneHanded"] in listOf("off", "left", "right")) { "Choose a valid keyboard position" }
        require(values["englishEnabled"] == true || values["romanianEnabled"] == true) { "Keep at least one language enabled" }
        val languages = listOfNotNull("en".takeIf { values["englishEnabled"] == true }, "ro".takeIf { values["romanianEnabled"] == true })
        if (values["language"] !in languages) values["language"] = languages.first()
        listOf("personalWordsEn", "personalWordsRo").forEach { key ->
            val words = (values[key] as String).lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            require(words.size <= 500 && words.all(::isPersonalWord)) {
                "Use up to 500 words per language, one word per line (letters, apostrophes and hyphens only)"
            }
            values[key] = words.joinToString("\n")
        }
        return values
    }
}
