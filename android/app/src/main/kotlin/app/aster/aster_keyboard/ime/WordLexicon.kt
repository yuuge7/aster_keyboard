package app.aster.aster_keyboard.ime

import java.text.Normalizer
import java.util.Locale
import kotlin.math.ln

/** Offline frequency dictionary; never learns, saves, or sends typed text. */
class WordLexicon private constructor(private val words: HashMap<String, Int>, private val language: String) {
    constructor(entries: List<Pair<String, Int>>, language: String) : this(HashMap<String, Int>(entries.size * 2).apply {
        entries.forEach { (word, count) -> normalize(word).let { this[it] = maxOf(this[it] ?: 0, count) } }
    }, language)
    /** The most frequent accented spelling of each plain form. Unaccented words are not repeated here. */
    private val accented = HashMap<String, String>().apply {
        for ((word, count) in words) {
            if (shape(word) == PLAIN) continue
            val key = fold(word)
            if (key == word) continue
            val previous = this[key]
            if (previous == null || count > words.getValue(previous)) this[key] = word
        }
    }
    /** The most frequent word whose letters match [plain] without accents. */
    private fun unfold(plain: String): String? {
        val accentedWord = accented[plain]
        val count = words[plain] ?: return accentedWord
        return if (accentedWord != null && words.getValue(accentedWord) > count) accentedWord else plain
    }
    // Search indexes are built by the first worker search, so known words and common
    // fixes work as soon as the list itself is read.
    private val prefixes by lazy { words.keys.groupBy { it.take(2) } }
    private val foldedPrefixes by lazy { words.keys.mapTo(HashSet(words.size * 2)) { fold(it) }.groupBy { it.take(2) } }
    // Only frequent words participate in the broader search. The full vocabulary
    // still protects known spellings and supplies exact/prefix/one-edit matches.
    private val frequent by lazy { words.keys.filter { words.getValue(it) >= 500 && it.length >= 5 } }
    private val fuzzyPrefixes by lazy { frequent.groupBy { fold(it).take(2) } }
    private val fuzzySuffixes by lazy { frequent.groupBy { fold(it).takeLast(2) } }
    private val fuzzyMiddles by lazy { frequent.groupBy { middle(fold(it)) } }
    /** Builds the search indexes before the first word needs them. */
    internal fun prepare() { prefixes; foldedPrefixes; fuzzyPrefixes; fuzzySuffixes; fuzzyMiddles }
    private val alphabet = if (language == "ro") "abcdefghijklmnopqrstuvwxyzăâîșț'" else "abcdefghijklmnopqrstuvwxyz'"
    fun contains(word: String) = normalize(word) in words
    fun isCommon(word: String) = (words[normalize(word)] ?: 0) >= 10000
    /** Common enough to be a real word. The subtitle lists also contain rarer typing mistakes. */
    fun isTrusted(word: String) = (words[normalize(word)] ?: 0) >= TRUSTED
    /** A real word of this language, typed fully or without its accents. */
    internal fun claims(word: String) = isTrusted(word) || unfold(fold(normalize(word)))?.let(::isTrusted) == true
    internal fun hasDiacriticAlternative(input: String): Boolean {
        val word = normalize(input)
        return unfold(fold(word))?.let { it != word } == true
    }
    fun suggestions(input: String, personal: Set<String> = emptySet()): List<String> {
        if (input.isBlank() || input.length > 32) return emptyList()
        val word = normalize(input)
        val candidates = nearbyWords(word)
        val completions = if (word.length >= 2) prefixes[word.take(2)].orEmpty().asSequence()
            .filter { it.startsWith(word) && it != word }.sortedByDescending { words[it] }.take(3).toList() else emptyList()
        val custom = personal.filter {
            val normalized = normalize(it)
            normalized != word && (normalized.startsWith(word) || MultilingualSuggestions.distance(word, normalized, 1) <= 1)
        }.sortedBy { normalize(it) }.take(3)
        val ranked = (candidates + completions).distinct().filter { it != word }
            .map { it to score(it, word, completion = it.startsWith(word)) }
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first }).map { it.first }
        val common = immediateCorrection(word)
        return (custom + listOfNotNull(common) + ranked).distinct().take(3).map { matchCase(input, it) }
    }
    internal data class Candidate(val word: String, val frequency: Int, val personal: Boolean = false)
    /** Keep candidates unranked across languages until the shared ranking step. */
    internal fun suggestionCandidates(input: String, personal: Set<String>): List<Candidate> {
        if (input.isBlank() || input.length > 32) return emptyList()
        val word = normalize(input); val plain = fold(word)
        val nearby = nearbyWords(word)
        val completions = if (word.length >= 2) foldedPrefixes[plain.take(2)].orEmpty().asSequence()
            .filter { it.startsWith(plain) }.mapNotNull { unfold(it) }
            .sortedWith(compareByDescending<String> { words[it] }.thenBy { it.length })
            .take(6).toList() else emptyList()
        val custom = personal.filter {
            val normalized = normalize(it); val folded = fold(normalized)
            normalized != word && (folded.startsWith(plain) || MultilingualSuggestions.distance(plain, folded) <= 1)
        }.map { Candidate(it, 0, personal = true) }
        return custom + (nearby + completions).distinct().filter { it != word }.map { Candidate(it, words.getValue(it)) }
    }
    private fun nearbyWords(word: String): Set<String> {
        val plain = fold(word)
        val neighbors = neighboringWords(word)
        val nearby = (neighbors.filter { it in words } +
            (if (plain == word) neighbors else neighboringWords(plain)).mapNotNull { unfold(it) }).toMutableSet()
        if (word.length >= 5) {
            // Matching an end or the middle tolerates errors elsewhere without
            // scanning 100k entries or generating an unbounded edits-of-edits set.
            val broader = (fuzzyPrefixes[plain.take(2)].orEmpty() + fuzzySuffixes[plain.takeLast(2)].orEmpty() +
                fuzzyMiddles[middle(plain)].orEmpty()).distinct()
            for (candidate in broader) {
                if (Thread.currentThread().isInterrupted) return emptySet()
                if (MultilingualSuggestions.distance(plain, fold(candidate), 2) <= 2) nearby.add(candidate)
            }
        }
        return nearby
    }
    private fun neighboringWords(word: String): Set<String> {
        val candidates = mutableSetOf<String>()
        unfold(fold(word))?.let { candidates.add(it) }
        for (index in word.indices) {
            if (Thread.currentThread().isInterrupted) return emptySet()
            candidates.add(word.removeRange(index, index + 1))
            if (index + 1 < word.length) candidates.add(word.substring(0, index) + word[index + 1] + word[index] + word.substring(index + 2))
            alphabet.forEach { candidates.add(word.substring(0, index) + it + word.substring(index + 1)) }
        }
        for (index in 0..word.length) {
            if (Thread.currentThread().isInterrupted) return emptySet()
            alphabet.forEach { candidates.add(word.substring(0, index) + it + word.substring(index)) }
        }
        return candidates
    }
    /** A bounded map lookup for the delimiter path; edit searches stay on the worker. */
    fun immediateCorrection(input: String, restoreDiacritics: Boolean = true): String? =
        commonCorrection(language, input, restoreDiacritics)?.takeIf { fix -> normalize(fix).split(' ').all { it in words } }
    fun correction(input: String, restoreDiacritics: Boolean = true, protected: Set<String> = emptySet()): String? {
        val word = normalize(input)
        // Correct only the word before a possessive or closing quote, and keep
        // that ending exactly as typed. Listed contractions stay whole words.
        val base = withoutQuoteEnding(input)
        if (base != input && word !in words) {
            return correction(base, restoreDiacritics, protected)?.plus(input.substring(base.length))
        }
        if (word.length !in 2..32 || input.any { !it.isLetter() && it !in "'’" } || protected.any { normalize(it) == word }) return null
        if (input.drop(1).any { it.isUpperCase() } && input != input.uppercase(Locale.ROOT)) return null
        immediateCorrection(input, restoreDiacritics)?.let { return it }
        if (word.length < 3) return null
        if (word in words) return listedMisspelling(word)?.let { matchCase(input, it) }
        // Completion ranking must not hide a spelling correction or turn a
        // partial word into an automatic completion at a delimiter.
        val choices = nearbyWords(word).filter {
            it != word && !it.startsWith(word) && (restoreDiacritics || fold(it) != fold(word))
        }.map { it to score(it, word) }
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first }).map { it.first }
        val best = choices.firstOrNull() ?: return null
        val edits = MultilingualSuggestions.distance(fold(word), fold(best), 2)
        if ((words[best] ?: 0) < if (edits >= 2) 5000 else 500) return null
        val second = choices.getOrNull(1)
        if (second != null && score(best, word) < score(second, word) + if (edits >= 2) 1.6 else .8) return null
        return matchCase(input, best)
    }
    /**
     * The likely intended word when a rare list entry is itself a typing mistake, such as
     * "waht" or "goverment". Rare real words stay unless a far more common word is one slip away.
     */
    internal fun listedMisspelling(input: String): String? {
        val word = normalize(input)
        val count = words[word] ?: return null
        if (count >= TRUSTED || word.length < 5 || word.any { !it.isLetter() }) return null
        val best = neighboringWords(word).filter { it != word && it in words && fold(it) != fold(word) }
            .maxByOrNull { score(it, word) } ?: return null
        val slip = TypingCost.slip(fold(word), fold(best))
        // Replaced letters and short words are left alone: "looting" and "odor" are real words
        // that only look like slips of "looking" and "door".
        val ratio = when {
            slip == TypingCost.Slip.SWAPPED && word.length >= 5 -> 300
            language != "en" -> return null
            slip == TypingCost.Slip.REPEATED && word.length >= 6 -> 250
            slip == TypingCost.Slip.OTHER && word.length != best.length && word.length >= 8 -> 250
            else -> return null
        }
        return best.takeIf { words.getValue(it) >= 5000 && words.getValue(it) / maxOf(count, 1) >= ratio }
    }
    private fun score(candidate: String, input: String, completion: Boolean = false): Double {
        val plain = fold(input); val target = fold(candidate)
        val cost = if (completion) 1.0 else TypingCost.of(plain, target)
        return ln((words[candidate] ?: 1).toDouble()) - cost * EDIT_WEIGHT + if (target == plain) 3.0 else 0.0
    }
    companion object {
        private const val TRUSTED = 1500
        private const val EDIT_WEIGHT = 3.2
        /** Curated fixes also work while the larger frequency lists are loading. */
        internal fun commonCorrection(language: String, input: String, restoreDiacritics: Boolean = true): String? {
            if (input.length !in 2..32 || input.any { !it.isLetter() && it !in "'’" }) return null
            if (input.drop(1).any { it.isUpperCase() } && input != input.uppercase(Locale.ROOT)) return null
            val common = when (language) {
                "en" -> englishCorrections
                "ro" -> if (restoreDiacritics) romanianCorrections else emptyMap()
                else -> emptyMap()
            }
            // A two-letter capital is an abbreviation, such as IM.
            if (input.length == 2 && input == input.uppercase(Locale.ROOT)) return null
            return common[normalize(input)]?.let { matchCase(input, it) }?.let { if ('’' in input) it.replace('\'', '’') else it }
        }
        internal fun commonDiacriticAlternative(input: String): Boolean {
            val restored = commonCorrection("ro", input) ?: return false
            return fold(normalize(restored)) == fold(normalize(input))
        }
        /** Removes one trailing possessive ('s) or closing single quote, if present. */
        fun withoutQuoteEnding(word: String): String {
            val ending = when {
                word.length > 2 && word[word.length - 2] in "'’" && word.last() in "sS" -> 2
                word.length > 1 && word.last() in "'’" -> 1
                else -> 0
            }
            return word.dropLast(ending)
        }
        private fun middle(word: String): String {
            val start = (word.length - 2) / 2
            return word.substring(start, start + 2)
        }
        private val englishCorrections = mapOf(
            "teh" to "the", "adn" to "and", "recieve" to "receive", "dont" to "don't", "doesnt" to "doesn't", "cant" to "can't", "wont" to "won't",
            "isnt" to "isn't", "arent" to "aren't", "wasnt" to "wasn't", "werent" to "weren't", "didnt" to "didn't",
            "hasnt" to "hasn't", "havent" to "haven't", "hadnt" to "hadn't", "couldnt" to "couldn't", "wouldnt" to "wouldn't", "shouldnt" to "shouldn't",
            "youre" to "you're", "theyre" to "they're", "weve" to "we've", "youve" to "you've", "theyve" to "they've", "thats" to "that's",
            "whats" to "what's", "heres" to "here's", "theres" to "there's", "whos" to "who's",
            "definately" to "definitely", "definatly" to "definitely", "definetly" to "definitely", "defintely" to "definitely",
            "seperate" to "separate", "seperately" to "separately", "occured" to "occurred", "occurence" to "occurrence",
            "becuase" to "because", "beacuse" to "because", "becasue" to "because", "beutiful" to "beautiful", "beautifull" to "beautiful",
            "tomorow" to "tomorrow", "tommorow" to "tomorrow", "tommorrow" to "tomorrow", "yesturday" to "yesterday",
            "probaly" to "probably", "probbaly" to "probably", "probablly" to "probably",
            "realy" to "really", "reallly" to "really", "finaly" to "finally", "basicly" to "basically", "actualy" to "actually",
            "usualy" to "usually", "especialy" to "especially", "exaclty" to "exactly", "absolutly" to "absolutely",
            "neccessary" to "necessary", "necesary" to "necessary", "neccessery" to "necessary", "unfortunatly" to "unfortunately",
            "wierd" to "weird", "freind" to "friend", "freinds" to "friends", "peopel" to "people", "mesage" to "message",
            "adress" to "address", "addres" to "address", "buisness" to "business", "bussiness" to "business",
            "acheive" to "achieve", "beleive" to "believe", "belive" to "believe", "remeber" to "remember", "rember" to "remember",
            "begining" to "beginning", "comming" to "coming", "runing" to "running", "writting" to "writing", "tryed" to "tried",
            "thier" to "their", "thign" to "thing", "thigns" to "things", "somthing" to "something", "everythign" to "everything",
            "intresting" to "interesting", "intrested" to "interested", "diferent" to "different", "diffrent" to "different",
            "langauge" to "language", "languge" to "language", "keybaord" to "keyboard", "keybord" to "keyboard",
            "im" to "I'm", "ive" to "I've", "i'm" to "I'm", "i've" to "I've", "i'll" to "I'll", "i'd" to "I'd",
            "hes" to "he's", "shes" to "she's", "wouldve" to "would've", "couldve" to "could've", "shouldve" to "should've",
            "alot" to "a lot", "wich" to "which", "whcih" to "which", "untill" to "until", "goverment" to "government",
            "waht" to "what", "taht" to "that", "thta" to "that", "hte" to "the", "yoru" to "your", "yuo" to "you", "konw" to "know",
            "hwo" to "how", "tiem" to "time", "theri" to "their", "nto" to "not", "nad" to "and", "ahve" to "have", "hvae" to "have",
            "hwere" to "where", "wnat" to "want", "gald" to "glad", "helo" to "hello", "jsut" to "just", "woudl" to "would",
            "shoudl" to "should", "coudl" to "could", "probly" to "probably", "allready" to "already",
            "awsome" to "awesome", "plese" to "please", "hav" to "have", "gaem" to "game", "commited" to "committed", "beatiful" to "beautiful", "calender" to "calendar", "cemetary" to "cemetery",
            "collegue" to "colleague", "commitee" to "committee", "embarass" to "embarrass", "existance" to "existence",
            "fourty" to "forty", "grammer" to "grammar", "happend" to "happened", "harrass" to "harass",
            "immediatly" to "immediately", "independant" to "independent", "lisence" to "license",
            "maintainance" to "maintenance", "mispell" to "misspell", "neice" to "niece", "persue" to "pursue",
            "prefered" to "preferred", "publically" to "publicly", "recomend" to "recommend", "refered" to "referred",
            "rythm" to "rhythm", "suprise" to "surprise", "tounge" to "tongue", "truely" to "truly", "youself" to "yourself",
            "pleae" to "please", "plase" to "please", "thansk" to "thanks", "thnaks" to "thanks", "sory" to "sorry",
        )
        private val romanianCorrections = mapOf(
            "multumesc" to "mulțumesc", "buna" to "bună", "maine" to "mâine", "romana" to "română", "intradevar" to "într-adevăr",
            "multumim" to "mulțumim", "multumeste" to "mulțumește", "multumescs" to "mulțumesc", "multumiri" to "mulțumiri",
            "dimineata" to "dimineață", "dimineatza" to "dimineață", "diseara" to "diseară", "saptamana" to "săptămână",
            "saptamani" to "săptămâni", "saptamanal" to "săptămânal", "sambata" to "sâmbătă", "duminica" to "duminică",
            "sanatate" to "sănătate", "sanatos" to "sănătos", "sanatoasa" to "sănătoasă", "sarbatori" to "sărbători",
            "fericita" to "fericită", "frumoasa" to "frumoasă", "draguta" to "drăguță", "dragut" to "drăguț", "iubita" to "iubită",
            "inteleg" to "înțeleg", "intelegi" to "înțelegi", "inteles" to "înțeles", "intelegem" to "înțelegem",
            "intrebare" to "întrebare", "intrebari" to "întrebări", "raspuns" to "răspuns", "raspunde" to "răspunde",
            "intalnire" to "întâlnire", "intalnim" to "întâlnim", "impreuna" to "împreună", "inainte" to "înainte",
            "inapoi" to "înapoi", "inceput" to "început", "incepe" to "începe", "incerc" to "încerc", "invata" to "învață",
            "acasa" to "acasă", "scoala" to "școală", "vacanta" to "vacanță", "dorinta" to "dorință", "viata" to "viață",
            "putin" to "puțin", "putina" to "puțină", "cativa" to "câțiva", "cateva" to "câteva", "niciodata" to "niciodată",
            "cateodata" to "câteodată", "intotdeauna" to "întotdeauna", "deocamdata" to "deocamdată", "bineinteles" to "bineînțeles",
            // Plain forms that are not Romanian words themselves. Ambiguous pairs, such as
            // casa/casă, sa/să or in/în beside English, are left as typed.
            "si" to "și", "asa" to "așa", "cand" to "când", "pana" to "până", "dupa" to "după", "fara" to "fără", "daca" to "dacă",
            "stiu" to "știu", "stii" to "știi", "stie" to "știe", "stim" to "știm", "stiti" to "știți", "esti" to "ești",
            "sunteti" to "sunteți", "toti" to "toți", "toata" to "toată", "multi" to "mulți", "inca" to "încă", "atat" to "atât",
            "insa" to "însă", "ramane" to "rămâne", "raman" to "rămân", "cati" to "câți", "vad" to "văd", "usor" to "ușor",
            "gresit" to "greșit", "baiat" to "băiat", "baieti" to "băieți", "parinti" to "părinți", "maini" to "mâini",
            "ati" to "ați", "iti" to "îți", "imi" to "îmi", "isi" to "își", "astazi" to "astăzi", "catre" to "către",
            "decat" to "decât", "langa" to "lângă", "asteapta" to "așteaptă", "vorbesti" to "vorbești", "vorbeste" to "vorbește",
            "gandesc" to "gândesc", "gandit" to "gândit", "gandeste" to "gândește", "jumatate" to "jumătate",
            "intamplat" to "întâmplat", "lucreaza" to "lucrează", "totusi" to "totuși", "aceeasi" to "aceeași",
            "oras" to "oraș", "orasul" to "orașul", "razboi" to "război", "batran" to "bătrân", "tanar" to "tânăr",
            "barbat" to "bărbat", "cuvant" to "cuvânt", "pamant" to "pământ", "sfarsit" to "sfârșit", "gasi" to "găsi",
            "gasesc" to "găsesc", "gaseste" to "găsește", "facut" to "făcut", "vazut" to "văzut", "cazut" to "căzut",
            "platit" to "plătit", "incercat" to "încercat", "intors" to "întors", "invatat" to "învățat", "intreb" to "întreb",
            "aratat" to "arătat", "incet" to "încet", "sapte" to "șapte", "sase" to "șase", "douazeci" to "douăzeci",
            "vreodata" to "vreodată", "odata" to "odată", "niste" to "niște", "placut" to "plăcut", "tarziu" to "târziu",
            "cumparat" to "cumpărat", "stati" to "stați", "aveti" to "aveți", "puteti" to "puteți", "vreti" to "vreți",
            "faceti" to "faceți", "credeti" to "credeți", "opreste" to "oprește", "iubesti" to "iubești", "iubeste" to "iubește",
            "traiesc" to "trăiesc", "traieste" to "trăiește", "simti" to "simți", "poti" to "poți", "fiti" to "fiți",
            "mancare" to "mâncare", "paine" to "pâine", "marti" to "marți",
            "fiindca" to "fiindcă", "anunt" to "anunț", "atentie" to "atenție", "informatii" to "informații",
            "astept" to "aștept", "asteptam" to "așteptăm", "gasit" to "găsit", "gasesti" to "găsești", "reusit" to "reușit",
        )
        private const val PLAIN = 0
        private const val ROMANIAN = 1
        private const val OTHER = 2
        /**
         * Nearly every list entry is plain or Romanian lower case already. Recognizing
         * those in one pass avoids the Normalizer, which dominated the load time.
         */
        private fun shape(word: String): Int {
            var result = PLAIN
            for (index in 0 until word.length) {
                val char = word[index]
                if (char in 'a'..'z' || char == '\'' || char == '-') continue
                if (char == 'ă' || char == 'â' || char == 'î' || char == 'ș' || char == 'ț') result = ROMANIAN else return OTHER
            }
            return result
        }
        /** Reads "word count" lines straight into the lookup table. */
        internal fun read(sources: List<java.io.BufferedReader>, language: String): WordLexicon {
            val words = HashMap<String, Int>(1 shl 18)
            for (source in sources) while (true) {
                val line = source.readLine() ?: break
                val space = line.indexOf(' ')
                if (space !in 1..40) continue
                val count = line.substring(space + 1).toIntOrNull() ?: continue
                var word = line.substring(0, space)
                if (shape(word) == OTHER) {
                    if (!word.all { it.isLetter() || it == '\'' || it == '-' || it == '’' }) continue
                    word = normalize(word)
                }
                val previous = words.put(word, count)
                if (previous != null && previous > count) words[word] = previous
            }
            return WordLexicon(words, language)
        }
        fun normalize(word: String): String = if (shape(word) != OTHER) word else Normalizer.normalize(word.replace('ş', 'ș').replace('ţ', 'ț').replace('Ş', 'Ș').replace('Ţ', 'Ț').replace('’', '\''), Normalizer.Form.NFC).lowercase(Locale.ROOT)
        fun fold(word: String): String = if (shape(word) == PLAIN) word else buildString(word.length) {
            if (shape(word) == ROMANIAN) word.forEach { append(when (it) { 'ă', 'â' -> 'a'; 'î' -> 'i'; 'ș' -> 's'; 'ț' -> 't'; else -> it }) }
            else Normalizer.normalize(word, Normalizer.Form.NFD).forEach { char ->
                val type = Character.getType(char)
                if (type != Character.NON_SPACING_MARK.toInt() && type != Character.COMBINING_SPACING_MARK.toInt() &&
                    type != Character.ENCLOSING_MARK.toInt()) append(char)
            }
        }
        fun matchCase(input: String, word: String): String = when {
            input.length > 1 && input == input.uppercase(Locale.ROOT) -> word.uppercase(Locale.ROOT)
            input.firstOrNull()?.isUpperCase() == true -> word.replaceFirstChar { it.uppercaseChar() }
            else -> word
        }
    }
}
