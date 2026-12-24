package app.aster.aster_keyboard.ime

/** How likely one QWERTY typing slip is, so a neighbouring key beats a letter across the keyboard. */
internal object TypingCost {
    enum class Slip { SWAPPED, REPEATED, EDGE, OTHER }
    private val rows = listOf("qwertyuiop" to 0f, "asdfghjkl" to .35f, "zxcvbnm" to .9f)
    private val keys = HashMap<Char, Pair<Float, Int>>().apply {
        rows.forEachIndexed { y, (letters, offset) -> letters.forEachIndexed { x, char -> put(char, x + offset to y) } }
    }
    fun adjacent(first: Char, second: Char): Boolean {
        val a = keys[first] ?: return false; val b = keys[second] ?: return false
        return kotlin.math.abs(a.second - b.second) <= 1 && kotlin.math.abs(a.first - b.first) <= 1.1f
    }
    /** Weighted edit cost between folded words; 1 is an ordinary missing or extra letter. */
    fun of(typed: String, target: String): Double {
        var before = DoubleArray(target.length + 1)
        var previous = DoubleArray(target.length + 1)
        for (j in 1..target.length) previous[j] = previous[j - 1] + missing(target, j - 1)
        for (i in 1..typed.length) {
            val current = DoubleArray(target.length + 1)
            current[0] = previous[0] + extra(typed, i - 1)
            for (j in 1..target.length) {
                val same = typed[i - 1] == target[j - 1]
                var cost = previous[j - 1] + when { same -> 0.0; adjacent(typed[i - 1], target[j - 1]) -> .8; else -> 1.2 }
                cost = minOf(cost, previous[j] + extra(typed, i - 1), current[j - 1] + missing(target, j - 1))
                if (i > 1 && j > 1 && typed[i - 1] == target[j - 2] && typed[i - 2] == target[j - 1]) cost = minOf(cost, before[j - 2] + .7)
                current[j] = cost
            }
            before = previous; previous = current
        }
        // People rarely miss the first letter.
        return previous[target.length] + if (typed.firstOrNull() != target.firstOrNull()) .2 else 0.0
    }
    private fun repeated(word: String, index: Int) = index > 0 && word[index] == word[index - 1]
    private fun missing(target: String, index: Int) = if (repeated(target, index)) .7 else 1.0
    private fun extra(typed: String, index: Int) = if (repeated(typed, index)) .7 else 1.0
    /** The kind of single slip between two words exactly one edit apart. */
    fun slip(typed: String, target: String): Slip {
        val start = typed.commonPrefixWith(target).length
        if (typed.length == target.length) {
            return if (start + 1 < typed.length && typed[start] == target[start + 1] && typed[start + 1] == target[start]) Slip.SWAPPED
                else if (start == typed.length - 1) Slip.EDGE else Slip.OTHER
        }
        val longer = if (typed.length > target.length) typed else target
        // A different first or last letter is usually another real word.
        if (start == 0 || start >= longer.length - 1) return Slip.EDGE
        return if (repeated(longer, start) || longer[start] == longer[start + 1]) Slip.REPEATED else Slip.OTHER
    }
}
