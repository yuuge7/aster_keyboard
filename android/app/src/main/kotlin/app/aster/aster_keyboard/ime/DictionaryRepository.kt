package app.aster.aster_keyboard.ime

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

class DictionaryRepository(private val context: Context) {
    private val dictionaries = ConcurrentHashMap<String, WordLexicon>()
    fun load(language: String) {
        if (!dictionaries.containsKey(language)) dictionaries[language] = read(language)
    }
    private fun read(language: String): WordLexicon {
        val files = listOf("$language.txt") + if (language == "en") listOf("en_supplement.txt") else emptyList()
        val readers = files.map { context.assets.open("dictionaries/$it").bufferedReader() }
        return try { WordLexicon.read(readers, language) } finally { readers.forEach { it.close() } }
    }
    /** Builds the slower search indexes ahead of the first word that needs them. */
    fun prepare(language: String) { dictionaries[language]?.prepare() }
    operator fun get(language: String): WordLexicon? = dictionaries[language]
}
