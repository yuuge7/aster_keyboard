package app.aster.aster_keyboard.ime

/** Pure typing policy; editor access is supplied by the Android adapter. */
interface TextEditor {
    fun compose(text: String)
    fun commit(text: String)
    fun finish()
    fun before(length: Int): String
    fun after(length: Int): String = ""
    fun replaceBefore(length: Int, text: String)
}

class TypingSession(private val editor: TextEditor) {
    var word = ""
        private set
    private var automaticSpace = false
    private var lastSpace = -1000L
    private var undo: Pair<String, String>? = null
    private var correctionRejected = false
    /** The composing text continues existing characters, so it is not a whole word. */
    private var fragment = false
    /**
     * The composing text continues letters or digits already in the editor, so a
     * suggestion would replace only the end of that word.
     */
    private var partial = false
    /** Our last input ended in a separator, so the next word needs no editor read. */
    private var atWordStart = false
    /** The editor stopped composing [word], although the word is still before the cursor. */
    private var detached = false
    val correctionAllowed get() = word.isNotEmpty() && !correctionRejected && !fragment
    /** Mentions and tags may be completed; the end of an existing word may not. */
    val suggestionsAllowed get() = word.isNotEmpty() && !partial
    fun continuesWord(text: String): Boolean = text.length == 1 &&
        (text[0].isLetter() || text in listOf("'", "’") && word.isNotEmpty())
    fun reset(finish: Boolean = true) {
        if (finish && word.isNotEmpty()) editor.finish()
        word = ""; automaticSpace = false; undo = null; lastSpace = -1000L; correctionRejected = false
        fragment = false; partial = false; atWordStart = false; detached = false
    }
    /**
     * Some editors end the composition after every key, or restart input while a
     * word is typed. Keep the word, so it is still suggested and corrected.
     */
    fun detach(finish: Boolean = true) {
        if (word.isEmpty()) return
        if (finish) editor.finish()
        detached = true; undo = null
    }
    /** Takes a detached word back from the editor, or forgets it if the text has changed. */
    private fun attach() {
        if (!detached) return
        detached = false
        editor.finish() // Text still being composed would not be deleted.
        if (word.isNotEmpty() && editor.before(word.length) == word) editor.replaceBefore(word.length, "")
        else { word = ""; correctionRejected = false; fragment = false; partial = false }
    }
    /** Continues a whole existing word, so it is suggested and corrected like a new one. */
    private fun resume() {
        val before = editor.before(MAX_WORD + 1)
        val existing = before.takeLastWhile { it.isLetter() || it in "'’" }.trimStart('\'', '’')
        if (existing.isEmpty() || existing.length >= MAX_WORD) return
        // Addresses, tags and joined words keep their exact spelling.
        val previous = before.getOrNull(before.length - existing.length - 1)
        if (previous != null && !previous.isWhitespace() && previous !in openers) return
        if (editor.after(1).firstOrNull()?.let { joinsWord(it) || it in "'’-" } == true) return
        editor.finish()
        editor.replaceBefore(existing.length, "")
        word = existing; fragment = false; partial = false
    }
    fun finishWord(correction: (String) -> String?): String? {
        val typed = word
        // An unchanged detached word is already in the editor.
        val detachedCorrection = if (detached && correctionAllowed) correction(word)?.takeIf { it != word } else null
        if (detached && detachedCorrection == null) {
            word = ""; detached = false; correctionRejected = false; fragment = false; partial = false
            return null
        }
        if (detached) {
            attach()
            if (word != typed) return null
            editor.commit(checkNotNull(detachedCorrection))
            word = ""; correctionRejected = false; fragment = false; partial = false
            return detachedCorrection
        }
        val corrected = word.takeIf { correctionAllowed }?.let(correction)
        if (word.isNotEmpty()) {
            if (corrected != null && corrected != word) editor.commit(corrected) else editor.finish()
            word = ""
        }
        correctionRejected = false; fragment = false; partial = false
        return corrected
    }
    fun type(text: String, compose: Boolean, correction: (String) -> String?,
        punctuationSpace: Boolean, doubleSpacePeriod: Boolean, now: Long) {
        if (continuesWord(text) && compose) {
            undo = null; automaticSpace = false; correctionRejected = false
            attach()
            if (word.isEmpty()) {
                val before = if (atWordStart) "" else editor.before(2)
                fragment = continuesText(before); partial = continuesLetters(before)
                if (partial) resume()
            }
            if (word.length >= MAX_WORD) { editor.finish(); word = ""; fragment = true; partial = true }
            atWordStart = false
            word += text; editor.compose(word); return
        }
        atWordStart = false
        val original = word
        val corrected = finishWord(correction)
        undo = null
        var delimiter = text
        // Suggestions insert a convenient space. Punctuation belongs to the
        // accepted word, including when automatic punctuation spacing is off.
        if (automaticSpace && editor.before(1) == " " &&
            (text in attached || text in listOf("\"", "'") && closesQuote(editor.before(200), text[0]))) {
            editor.replaceBefore(1, "")
        }
        val previous = if (text in listOf(",", ";", ":")) editor.before(1).lastOrNull() else null
        val numericSeparator = text in listOf(",", ":") && previous?.isDigit() == true
        // A colon or semicolon that does not follow a word starts an emoticon.
        val emoticon = text in listOf(":", ";") && (previous == null || !previous.isLetterOrDigit() && previous !in ")]}\"”»'’")
        if (punctuationSpace && !numericSeparator && !emoticon && text in listOf(",", ";", ":", "!", "?")) {
            delimiter = "$text "; automaticSpace = true
        } else if (text == " " && automaticSpace && editor.before(1) == " ") {
            automaticSpace = false; atWordStart = true; return
        } else {
            automaticSpace = false
            if (text == " " && doubleSpacePeriod && now - lastSpace in 0..700) {
                val before = editor.before(2)
                if (before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                    editor.replaceBefore(1, ". "); lastSpace = -1000L; atWordStart = true; return
                }
            }
        }
        editor.commit(delimiter)
        atWordStart = delimiter.lastOrNull()?.let { !joinsWord(it) && it !in "'’" } == true
        lastSpace = if (text == " ") now else -1000L
        if (corrected != null && corrected != original) undo = original to (corrected + delimiter)
    }
    fun accept(candidate: String) {
        if (detached) { attach(); if (word.isEmpty()) return }
        editor.commit(candidate); editor.commit(" "); word = ""; undo = null; automaticSpace = true; correctionRejected = false
        fragment = false; partial = false; atWordStart = true
    }
    /** Returns false when the Android adapter should perform ordinary deletion. */
    fun backspace(): Boolean {
        atWordStart = false
        attach()
        if (word.isNotEmpty()) {
            correctionRejected = false
            word = word.dropLast(1); editor.compose(word)
            if (word.isEmpty()) editor.finish()
            return true
        }
        undo?.let { (original, replacement) ->
            undo = null
            if (editor.before(replacement.length) == replacement) {
                editor.replaceBefore(replacement.length, ""); word = original; editor.compose(original)
                // Undo rejects correction for this occurrence, until it is edited or finished.
                correctionRejected = true; automaticSpace = false; lastSpace = -1000L; return true
            }
        }
        automaticSpace = false; lastSpace = -1000L
        return false
    }
    companion object {
        private const val MAX_WORD = 40
        /** Characters after which existing letters are a whole word. */
        private const val openers = "([{\"'“”„«‘’—–"
        /** Characters that belong to the text before them, replacing an automatic space. */
        private val attached = setOf(".", ",", ";", ":", "!", "?", "…", ")", "]", "}", "”", "»", "’", "/", "\\", "=")
        private val correcting = setOf(".", ",", ";", ":", "!", "?", "…", ")", "]", "}", "\"", "”", "»", "–", "—")
        /** Digits and identifier symbols finish a word without changing it. */
        fun correctsAt(text: String): Boolean = text in correcting || text.isNotEmpty() && text.all { it.isWhitespace() }
        private fun joinsWord(char: Char) = char != EMOJI_STYLE && (char.isLetterOrDigit() || char in "_@#/\\" ||
            Character.getType(char) in listOf(Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt()))
        /** Ends emoji such as ❤️; Unicode calls it a mark, but it never joins letters. */
        private const val EMOJI_STYLE = '\uFE0F'
        /** An apostrophe joins only after a letter or digit; otherwise it opens a quote. */
        private fun continuesText(before: String): Boolean {
            val last = before.lastOrNull() ?: return false
            return joinsWord(last) || last in "'’" && before.length > 1 && before[before.length - 2].isLetterOrDigit()
        }
        /** Like [continuesText], but a symbol such as @, # or _ starts a new completable word. */
        private fun continuesLetters(before: String): Boolean {
            val last = before.lastOrNull() ?: return false
            return continuesText(before) && last !in "_@#/\\"
        }
        /** Whether a straight quote typed after [before] closes one opened on the same line. */
        private fun closesQuote(before: String, quote: Char): Boolean {
            val line = before.substringAfterLast('\n')
            var open = false
            line.forEachIndexed { index, char ->
                val apostrophe = quote == '\'' && line.getOrNull(index - 1)?.isLetterOrDigit() == true &&
                    line.getOrNull(index + 1)?.isLetterOrDigit() == true
                if (char == quote && !apostrophe) open = !open
            }
            return open
        }
    }
}
