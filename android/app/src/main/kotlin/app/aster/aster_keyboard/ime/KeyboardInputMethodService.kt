package app.aster.aster_keyboard.ime

import android.content.Intent
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import app.aster.aster_keyboard.MainActivity
import app.aster.aster_keyboard.settings.KeyboardSettings
import app.aster.aster_keyboard.settings.SettingsStore
import app.aster.aster_keyboard.settings.ClipboardStore
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.Future

class KeyboardInputMethodService : InputMethodService(), AsterKeyboardView.Listener,
    SharedPreferences.OnSharedPreferenceChangeListener {
    private var keyboard: AsterKeyboardView? = null
    private val shift = ShiftState()
    private var profile = EditorProfile()
    private val editor = InputConnectionController { currentInputConnection }
    private val session = TypingSession(editor)
    private lateinit var store: SettingsStore
    private lateinit var clipboardStore: ClipboardStore
    private lateinit var clipboard: ClipboardManager
    // API 24-25 clips have no timestamp. Save only copies seen by this service,
    // so a restart cannot bring a deleted clip back.
    private var clipChanged = false
    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        clipChanged = true
        if (active && isInputViewShown && !profile.sensitive) {
            if (settings.clipboardHistoryEnabled || keyboard?.isClipboardOpen == true) refreshClipboard(capture = true)
        }
    }
    private var settings = KeyboardSettings()
    private lateinit var dictionaries: DictionaryRepository
    private lateinit var multilingual: MultilingualSuggestions
    private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    // Loading 100k-word lists can take seconds; suggestions must never queue behind it.
    private val loader = Executors.newSingleThreadExecutor()
    private val emojiWorker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val boundaryWorker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val inputQueue = InputDispatchQueue()
    private var boundaryTask: Future<*>? = null
    private val main = Handler(Looper.getMainLooper())
    private var suggestionTask: Future<*>? = null
    private var emojiSearchTask: Future<*>? = null
    private var emojiIndex: EmojiSearchIndex? = null // Accessed only on the worker.
    private var emojiGeneration = 0
    @Volatile private var generation = 0
    private var correctionResult: Pair<String, String?>? = null
    private var personalWords = emptyMap<String, Set<String>>()
    private var protectedWords = emptySet<String>()
    private var active = false
    private var subtypeInitialized = false
    override fun onCreate() {
        super.onCreate()
        store = SettingsStore(this); readSettings()
        clipboardStore = ClipboardStore(this)
        if (!settings.clipboardHistoryEnabled) clipboardStore.clear()
        clipboard = getSystemService(ClipboardManager::class.java)
        clipboard.addPrimaryClipChangedListener(clipboardListener)
        store.preferences.registerOnSharedPreferenceChangeListener(this)
        dictionaries = DictionaryRepository(this)
        multilingual = MultilingualSuggestions { dictionaries[it] }
        loadDictionaries()
    }
    /**
     * Loads only the lists the enabled languages use; Romanian typing also searches English.
     * Curated corrections work before the lists load; refresh once each language is ready.
     */
    private fun loadDictionaries() {
        if (!::dictionaries.isInitialized || loader.isShutdown) return
        val needed = (listOf(settings.language) + settings.enabledLanguages +
            if ("ro" in settings.enabledLanguages) listOf("en") else emptyList())
            .distinct().filter { dictionaries[it] == null }
        if (needed.isEmpty()) return
        loader.execute {
            needed.forEach { language ->
                // load() skips a language queued twice before its first load finished.
                runCatching { dictionaries.load(language) }.onFailure {
                    android.util.Log.e("AsterDictionary", "Could not load bundled $language dictionary", it)
                }
                main.post { if (active) updateSuggestions() }
            }
            // Known words and common fixes already work; ready the wider search next.
            needed.forEach(dictionaries::prepare)
        }
    }
    override fun onCreateInputView(): View = AsterKeyboardView(this, this).also {
        keyboard = it; configure()
    }
    private fun configure() {
        keyboard?.configure(profile, shift.mode, settings, store.wallpaperFile(), store.recentEmoji(), store.emojiCategory())
        updateNavigationIcons(); updateSuggestions()
    }
    override fun onAppearanceChanged() = updateNavigationIcons()
    /** Keep Android's hide and switch-keyboard icons readable on the keyboard background. */
    private fun updateNavigationIcons() {
        val darkIcons = keyboard?.darkNavigationIcons ?: return
        val imeWindow = window?.window ?: return
        if (Build.VERSION.SDK_INT >= 30) {
            val flag = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            imeWindow.insetsController?.setSystemBarsAppearance(if (darkIcons) flag else 0, flag)
        } else if (Build.VERSION.SDK_INT >= 26) {
            @Suppress("DEPRECATION")
            imeWindow.decorView.apply {
                systemUiVisibility = if (darkIcons) systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                    else systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            }
        }
    }
    override fun onStartInput(info: EditorInfo, restarting: Boolean) {
        val nextProfile = EditorProfile.from(info)
        // Some apps restart input in the same field after every change. The word and
        // held keys still belong there if neither the field's privacy nor the cursor changed.
        val sameWord = restarting && profile.assistedTyping && nextProfile.assistedTyping && session.word.isNotEmpty() &&
            info.initialSelStart == info.initialSelEnd && editor.selection.position() == info.initialSelStart to info.initialSelEnd
        // The old connection must not be queried after Android switches editors.
        if (sameWord) session.detach(finish = false) else { cancelPendingInput(); session.reset(finish = false) }
        generation++; suggestionTask?.cancel(true)
        super.onStartInput(info, restarting)
        editor.selection.reset(info.initialSelStart, info.initialSelEnd)
        active = true; readSettings(); profile = nextProfile
        shift.reset(); updateCapitalization(); configure()
    }
    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting); active = true; readSettings(); configure()
        main.post { if (active && isInputViewShown && !profile.sensitive && settings.clipboardHistoryEnabled) refreshClipboard(capture = true) }
    }
    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype?) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        val initial = !subtypeInitialized; subtypeInitialized = true
        // Android supplies its default subtype when rebinding the service. Keep
        // the language the person explicitly chose in Aster across restarts.
        if (initial && ::store.isInitialized && store.preferences.contains("language")) return
        @Suppress("DEPRECATION") val language = newSubtype?.locale?.take(2)
        if (::store.isInitialized && language in settings.enabledLanguages) store.update(mapOf("language" to language))
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig); if (::store.isInitialized) configure()
    }
    override fun onEvaluateFullscreenMode() = false
    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int,
        newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        val expected = editor.selection.position()
        val composingEnd = editor.selection.composingEnd
        val ownUpdate = editor.selection.update(newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (editor.selection.takeCompositionLost()) session.detach()
        if (!ownUpdate && session.word.isNotEmpty() && (newSelStart != candidatesEnd || newSelEnd != candidatesEnd)) {
            // Keys pressed before the cursor moved still belong after their own word.
            if (inputQueue.paused) editor.deliverAt(if (candidatesEnd >= 0) candidatesEnd else composingEnd,
                session.word, newSelStart, newSelEnd) { inputQueue.flush() }
            cancelPendingInput()
            session.reset(); updateSuggestions()
        } else if (!ownUpdate && session.word.isEmpty() && expected != newSelStart to newSelEnd) {
            // Undo, automatic spaces, and double-space periods apply only where they were typed.
            session.reset()
        }
        updateCapitalization()
    }
    private fun updateCapitalization(typedLetter: Boolean = false) {
        val allowed = settings.autoCapitalization && profile.assistedTyping
        val capitals = if (typedLetter || session.word.isNotEmpty()) profile.caps and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0
            else allowed && editor.caps(profile.caps.takeIf { it != 0 } ?: InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        shift.autoCap(allowed && capitals)
        keyboard?.updateShift(shift.mode)
    }
    private fun readSettings() {
        settings = store.read(); correctionResult = null
        personalWords = mapOf("en" to settings.personalWordsEn, "ro" to settings.personalWordsRo)
            .mapValues { (_, words) -> words.lines().filter { it.isNotBlank() }.toSet() }
        protectedWords = (settings.enabledLanguages + MultilingualSuggestions.languages(settings.language)).distinct()
            .flatMap { personalWords[it].orEmpty() }.map(WordLexicon::normalize).toSet()
        loadDictionaries() // Enabling a language later loads its list without a restart.
    }
    private fun protectedFromCorrection(word: String, preferences: KeyboardSettings, protected: Set<String>): Boolean =
        listOf(word, WordLexicon.withoutQuoteEnding(word)).distinct().any { form ->
            WordLexicon.normalize(form) in protected || form.length > 1 &&
                preferences.language != "ro" && preferences.enabledLanguages.filter { it != preferences.language }.any { dictionaries[it]?.isCommon(form) == true }
        }
    private fun correction(word: String): String? {
        if (!profile.assistedTyping || !settings.autoCorrect || !session.correctionAllowed) return null
        if (protectedFromCorrection(word, settings, protectedWords)) return null
        // Never run an edit-distance search or wait for the worker on a key event.
        val immediate = multilingual.immediateCorrection(word, settings.language, settings.restoreDiacritics)
        return immediate ?: correctionResult?.takeIf { it.first == word }?.second
    }
    private fun cancelPendingInput() { inputQueue.clear(); boundaryTask?.cancel(true); boundaryTask = null }
    private fun atWordBoundary(action: (String?) -> Unit) {
        // Held keys are being delivered now, so nothing may wait for the worker.
        if (inputQueue.flushing) { action(null); return }
        val word = session.word
        val dictionary = dictionaries[settings.language]
        val immediate = correction(word)
        if (!session.correctionAllowed || !profile.assistedTyping || !settings.autoCorrect || dictionary == null ||
            immediate != null || correctionResult?.first == word ||
            protectedFromCorrection(word, settings, protectedWords) || multilingual.trusted(word, settings.language)) {
            action(immediate); return
        }
        // Hold only editor dispatch, never the UI thread. Subsequent taps stay
        // ordered behind this boundary; no already-committed word is rewritten.
        val restore = settings.restoreDiacritics
        val language = settings.language
        val token = inputQueue.pause { action(null) }
        boundaryTask = boundaryWorker.submit {
            val corrected = runCatching { multilingual.correction(word, language, restore) }.getOrNull()
            main.post { inputQueue.resume(token) { action(corrected) } }
        }
    }
    override fun onText(text: String) = inputQueue.submit {
        val value = if (shift.uppercase && text.length == 1 && text[0].isLetter()) ShiftState.upper(text) else text
        if (profile.assistedTyping && !session.continuesWord(value) && TypingSession.correctsAt(value)) atWordBoundary { typeText(value, it) }
        else typeText(value, null)
    }
    private fun typeText(value: String, corrected: String?) {
        editor.batch {
            if (!profile.assistedTyping) {
                // No reads, composition, correction, recents, or punctuation transforms in private editors.
                editor.commit(value)
            } else {
                session.type(value, settings.suggestions || settings.autoCorrect, { corrected },
                    settings.punctuationSpace, settings.doubleSpacePeriod, SystemClock.uptimeMillis())
            }
        }
        shift.consume(); updateCapitalization(typedLetter = value.length == 1 && value[0].isLetter()); updateSuggestions()
    }
    override fun onSuggestion(word: String) {
        val token = generation
        inputQueue.submit {
            if (!profile.assistedTyping || !session.suggestionsAllowed || generation != token) return@submit
            editor.batch { session.accept(word) }; updateCapitalization(); updateSuggestions()
        }
    }
    override fun onEmoji(emoji: String) = inputQueue.submit {
        editor.batch { session.reset(); editor.commit(emoji) }
        if (profile.assistedTyping) store.rememberEmoji(emoji)
        updateSuggestions()
    }
    override fun onEmojiCategory(category: String) { store.rememberEmojiCategory(category) }
    override fun onEmojiSearch(query: String) {
        val token = ++emojiGeneration
        emojiSearchTask?.cancel(true)
        emojiSearchTask = emojiWorker.submit {
            val index = emojiIndex ?: runCatching {
                assets.open("emoji/search.tsv").bufferedReader().useLines { EmojiSearchIndex(it) }
            }.getOrElse {
                android.util.Log.e("AsterEmoji", "Could not load bundled emoji search", it)
                main.post { if (active && token == emojiGeneration) keyboard?.showEmojiSearchResults(query, emptyList()) }
                return@submit
            }.also { emojiIndex = it }
            val results = index.search(query)
            main.post { if (active && token == emojiGeneration) keyboard?.showEmojiSearchResults(query, results) }
        }
    }
    override fun onCursorMove(steps: Int) = inputQueue.submit {
        if (!active || steps == 0) return@submit
        session.reset()
        editor.moveBy(steps, profile)
        updateSuggestions(); updateCapitalization()
    }
    private fun currentClipboard(): CopiedText? {
        if (!active || profile.sensitive) return null
        return ClipboardText.read(clipboard)
    }
    private fun clipboardEntries(capture: Boolean): List<ClipboardEntry> {
        val current = if (capture) currentClipboard() else null
        if (!settings.clipboardHistoryEnabled) return current?.let { listOf(ClipboardEntry(it.text, System.currentTimeMillis())) }.orEmpty()
        if (current != null && (if (current.timestamp > 0) current.timestamp != clipboardStore.lastCopied else clipChanged)) {
            clipboardStore.record(current.text, current.timestamp); clipChanged = false
        }
        return clipboardStore.entries()
    }
    private fun refreshClipboard(capture: Boolean = false) {
        if (!active || profile.sensitive) return
        keyboard?.refreshClipboard(clipboardEntries(capture), settings.clipboardHistoryEnabled)
    }
    override fun onClipboardPaste(text: String) = inputQueue.submit {
        if (!active || profile.sensitive) return@submit
        // Paste verbatim, with no capitalization, corrections, or punctuation transforms.
        editor.batch { session.reset(); editor.commit(text) }; updateCapitalization(); updateSuggestions()
    }
    override fun onClipboardAction(action: String, text: String) {
        if (!active || profile.sensitive || !settings.clipboardHistoryEnabled) return
        when (action) {
            "pin" -> clipboardStore.togglePin(text)
            "delete" -> clipboardStore.remove(text)
            "clear" -> clipboardStore.removeAll()
        }
        refreshClipboard()
    }
    override fun onCommand(command: String, longPress: Boolean) = inputQueue.submit {
        when (command) {
            "shift" -> { if (longPress) shift.lock() else shift.tap(SystemClock.uptimeMillis()); keyboard?.updateShift(shift.mode) }
            "delete" -> {
                var handled = false
                if (profile.assistedTyping) editor.batch { handled = session.backspace() }
                if (!handled) editor.delete(profile.unreadable)
                updateSuggestions(); updateCapitalization()
            }
            "enter" -> atWordBoundary { corrected ->
                editor.batch { session.finishWord { corrected }; session.reset(); editor.enter(profile) }
                updateSuggestions(); updateCapitalization()
            }
            "left", "right" -> { session.reset(); editor.move(command == "right", longPress, profile); updateSuggestions() }
            "up", "down", "home", "end" -> { session.reset(); editor.navigate(command, longPress, profile); updateSuggestions(); updateCapitalization() }
            "deleteWord" -> { editor.batch { session.reset(); editor.deleteWord(profile.unreadable) }; updateSuggestions(); updateCapitalization() }
            "oneHandedLeft", "oneHandedRight", "oneHandedOff" -> store.update(mapOf("oneHanded" to when (command) {
                "oneHandedLeft" -> "left"; "oneHandedRight" -> "right"; else -> "off"
            }))
            "selectAll" -> { session.reset(); editor.selectAll(); updateSuggestions() }
            "copy", "cut" -> if (!profile.sensitive) {
                session.reset(); editor.contextAction(if (command == "copy") android.R.id.copy else android.R.id.cut); updateSuggestions()
            }
            "clipboard" -> if (!profile.sensitive) {
                session.reset(); keyboard?.showClipboard(clipboardEntries(capture = true), settings.clipboardHistoryEnabled); updateSuggestions()
            }
            "clipboardHistory" -> if (!profile.sensitive) {
                store.update(mapOf("clipboardHistoryEnabled" to !settings.clipboardHistoryEnabled))
                refreshClipboard(capture = true)
            }
            "toolbar" -> store.update(mapOf("showToolbar" to !settings.showToolbar))
            "hide" -> { session.reset(); requestHideSelf(0) }
            "keyboardPicker" -> {
                session.reset(); updateSuggestions()
                getSystemService(InputMethodManager::class.java).showInputMethodPicker()
            }
            "switch" -> if (longPress || settings.enabledLanguages.size == 1) {
                session.reset(); getSystemService(InputMethodManager::class.java).showInputMethodPicker()
            } else {
                session.reset()
                val languages = settings.enabledLanguages
                store.update(mapOf("language" to languages[(languages.indexOf(settings.language) + 1) % languages.size]))
            }
            "settings" -> {
                session.reset(); requestHideSelf(0)
                // CLEAR_TOP delivers the request even when another companion screen,
                // such as the native test fields, is above MainActivity in its task.
                startActivity(Intent(this, MainActivity::class.java).putExtra("openSettings", true).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
    }
    private fun updateSuggestions() {
        val token = ++generation; suggestionTask?.cancel(true)
        val word = session.word
        correctionResult = null
        // A fragment's suggestions would replace only the end of its word.
        if (!active || !profile.assistedTyping || !session.suggestionsAllowed || !settings.suggestions && !settings.autoCorrect) {
            keyboard?.showSuggestions(emptyList()); return
        }
        val preferences = settings; val custom = personalWords; val protected = protectedWords
        val allowCorrection = session.correctionAllowed
        keyboard?.showSuggestions(if (preferences.suggestions) listOf(word) else emptyList())
        suggestionTask = worker.schedule({
            if (token != generation || Thread.currentThread().isInterrupted) return@schedule
            val corrected = if (allowCorrection && preferences.autoCorrect && !protectedFromCorrection(word, preferences, protected))
                multilingual.correction(word, preferences.language, preferences.restoreDiacritics) else null
            val candidates = if (preferences.suggestions) multilingual.suggestions(word, preferences.language, custom) else emptyList()
            if (token != generation || Thread.currentThread().isInterrupted) return@schedule
            main.post {
                if (token == generation && active && profile.assistedTyping && session.word == word) {
                    correctionResult = word to corrected
                    if (preferences.suggestions) {
                        val alternatives = (listOfNotNull(corrected) + candidates).distinct().filter { it != word }
                        val display = if (corrected != null) listOf(word, corrected) + alternatives.filter { it != corrected }.take(1)
                            else listOf(word) + alternatives.take(2)
                        keyboard?.showSuggestions(display, corrected)
                    }
                }
            }
        }, 0, TimeUnit.MILLISECONDS)
    }
    override fun onSharedPreferenceChanged(preferences: SharedPreferences, key: String?) {
        if (key in listOf("recentEmoji", "emojiCategory")) return
        if (key == "clipboardHistoryEnabled") {
            readSettings()
            if (settings.clipboardHistoryEnabled) clipChanged = true // Opting in includes the current clip.
            else clipboardStore.clear()
            refreshClipboard(capture = keyboard?.isClipboardOpen == true)
            return
        }
        // Keep keys typed before and after a change; only its late correction is stale.
        inputQueue.flush(); session.reset(); readSettings(); updateCapitalization(); configure()
    }
    override fun onFinishInputView(finishingInput: Boolean) {
        // The old connection is still current here. Android ignores it once its editor closes.
        inputQueue.flush(); cancelPendingInput()
        emojiGeneration++; emojiSearchTask?.cancel(true)
        keyboard?.cancelPendingTouches(); keyboard?.clearTransientPanels(); session.reset(); active = false; generation++; suggestionTask?.cancel(true)
        keyboard?.showSuggestions(emptyList()); super.onFinishInputView(finishingInput)
    }
    override fun onFinishInput() {
        inputQueue.flush(); cancelPendingInput()
        emojiGeneration++; emojiSearchTask?.cancel(true)
        session.reset(); active = false; generation++; suggestionTask?.cancel(true); correctionResult = null; shift.reset(); super.onFinishInput()
    }
    override fun onDestroy() {
        clipboard.removePrimaryClipChangedListener(clipboardListener)
        store.preferences.unregisterOnSharedPreferenceChangeListener(this)
        keyboard?.cancelPendingTouches(); keyboard = null; generation++; emojiGeneration++
        cancelPendingInput(); loader.shutdownNow(); worker.shutdownNow(); emojiWorker.shutdownNow(); boundaryWorker.shutdownNow(); main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
