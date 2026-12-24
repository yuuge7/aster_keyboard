package app.aster.aster_keyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.os.Build
import android.widget.*
import app.aster.aster_keyboard.settings.KeyboardSettings
import java.io.File

/** Native IME: settings, photos, suggestions and emoji never start Flutter. */
@SuppressLint("ViewConstructor") // Created by the input method service, never inflated from XML.
class AsterKeyboardView(context: Context, private val listener: Listener) : LinearLayout(context) {
    interface Listener {
        fun onText(text: String)
        fun onCommand(command: String, longPress: Boolean = false)
        fun onSuggestion(word: String)
        fun onEmoji(emoji: String)
        fun onEmojiCategory(category: String) {}
        fun onEmojiSearch(query: String) {}
        fun onClipboardPaste(text: String) {}
        fun onClipboardAction(action: String, text: String) {}
        fun onCursorMove(steps: Int) {}
        /** A wallpaper finished loading or was removed, changing the keyboard's light/dark appearance. */
        fun onAppearanceChanged() {}
    }
    private companion object {
        val photoDecoder: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread(task, "AsterWallpaper").apply { isDaemon = true }
        }
    }
    private data class Key(val label: String, val value: String = label, val command: String? = null,
        val weight: Float = 1f, val alternates: List<String> = emptyList())
    private val handler = Handler(Looper.getMainLooper())
    private val touches = KeyTouchCoordinator()
    private val letters = mutableListOf<Pair<TextView, String>>()
    private var shiftKey: TextView? = null
    private var suggestions: LinearLayout? = null
    private var toolbarRow: LinearLayout? = null
    private var lastKeyTouch = -1000L
    private val suggestionVisibility = Runnable { applySuggestionVisibility() }
    private var popup: PopupWindow? = null
    private var profile = EditorProfile()
    private var settings = KeyboardSettings()
    private var shiftMode = ShiftMode.OFF
    private var drawnShift: ShiftMode? = null
    private var suggestionWords = emptyList<String>()
    private var suggestedCorrection: String? = null
    private val suggestionButtons = mutableListOf<TextView>()
    private var page = 0
    private var emojiCategory = "Recent"
    private var emojiSearch: EmojiSearchSession? = null
    private var searchLabel: TextView? = null
    private var searchResults: LinearLayout? = null
    private var searchScroller: HorizontalScrollView? = null
    // Search has its own Shift. The editor's latest state stays in shiftMode.
    private val searchShiftState = ShiftState()
    private val displayedShift get() = if (emojiSearch != null) searchShiftState.mode else shiftMode
    private var recent = emptyList<String>()
    private var clips = emptyList<ClipboardEntry>()
    private var historyEnabled = false
    val isClipboardOpen get() = page == 4
    private var photo: Bitmap? = null
    private var photoStamp = ""
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val photoBounds = RectF()
    private var dark = false
    /** Wallpapers are dimmed with black, so they use light icons like the dark theme. */
    val darkNavigationIcons get() = !dark && photo == null
    private var ink = 0; private var surface = 0; private var modifier = 0; private var accent = 0; private var keyColor = 0
    private val landscape get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private val screenHeight get() = resources.configuration.screenHeightDp
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    init {
        isMotionEventSplittingEnabled = true
        orientation = VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_LTR; setWillNotDraw(false)
        setPadding(dp(4), dp(3), dp(4), dp(6))
        setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout())
                applyKeyboardInsets(bars.left, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                applyKeyboardInsets(insets.systemWindowInsetLeft, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
    }
    private fun applyKeyboardInsets(left: Int, right: Int, bottom: Int) {
        val start = dp(4) + left; val end = dp(4) + right; val lower = dp(6) + bottom
        if (paddingLeft == start && paddingRight == end && paddingBottom == lower) return
        setPadding(start, dp(3), end, lower)
        // Insets can arrive inside the first window traversal, after its height
        // was chosen. Request a fresh traversal so the last key row stays visible.
        post { requestLayout() }
    }
    fun configure(editor: EditorProfile, shift: ShiftMode, preferences: KeyboardSettings, wallpaper: File?, recents: List<String>, lastEmojiCategory: String = "Recent") {
        emojiSearch = null
        cancelPendingTouches(); profile = editor; shiftMode = shift; settings = preferences; recent = recents; page = 0
        clips = emptyList(); historyEnabled = preferences.clipboardHistoryEnabled
        emojiCategory = lastEmojiCategory.takeIf { it == "Recent" || it in EmojiCatalog.categories } ?: "Recent"
        dark = settings.theme == "dark" || settings.theme == "system" && resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        ink = Color.parseColor(if (dark) "#E6EDF8" else "#1A273B")
        surface = Color.parseColor(if (dark) "#101826" else "#E9EFF6")
        modifier = Color.parseColor(if (dark) "#30425C" else "#D5E0EF")
        accent = Color.parseColor(if (dark) "#ADC9FF" else "#25569D")
        keyColor = Color.parseColor(if (dark) "#233249" else "#FFFFFF")
        val stamp = wallpaper?.let { "${it.absolutePath}:${it.lastModified()}" }.orEmpty()
        if (stamp != photoStamp) {
            photoStamp = stamp
            if (wallpaper == null) photo = null else decodePhoto(wallpaper, stamp)
        }
        setBackgroundColor(surface); render(); invalidate()
    }
    /** Decodes off the UI thread, sampled to the keyboard's size; the previous photo stays until then. */
    private fun decodePhoto(file: File, stamp: String) {
        val targetWidth = resources.displayMetrics.widthPixels
        val targetHeight = dp(300)
        photoDecoder.execute {
            val bitmap = runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= targetWidth && bounds.outHeight / (sample * 2) >= targetHeight) sample *= 2
                BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull()
            // View.post, not [handler]: cancelPendingTouches clears every message on [handler].
            post {
                if (stamp != photoStamp) return@post
                // Key translucency and navigation icons depend only on whether a photo exists.
                val restyle = (photo == null) != (bitmap == null)
                photo = bitmap
                if (restyle) { render(); listener.onAppearanceChanged() }
                invalidate()
            }
        }
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        photo?.takeIf { !it.isRecycled && width > 0 && height > 0 }?.let { bitmap ->
            val scale = maxOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
            val w = bitmap.width * scale; val h = bitmap.height * scale
            photoBounds.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
            canvas.drawBitmap(bitmap, null, photoBounds, paint)
            canvas.drawColor(Color.argb((settings.wallpaperDim * 255).toInt(), 0, 0, 0))
        }
    }
    fun updateShift(mode: ShiftMode) { shiftMode = mode; drawShift() }
    private fun drawShift() {
        val mode = displayedShift
        if (drawnShift == mode) return
        drawnShift = mode
        letters.forEach { (view, value) ->
            view.text = if (mode == ShiftMode.OFF) value else ShiftState.upper(value)
            (view as? KeyLabelView)?.uppercaseHint = mode != ShiftMode.OFF
        }
        shiftKey?.apply {
            text = if (mode == ShiftMode.LOCKED) "⇪" else "⇧"
            contentDescription = when (mode) { ShiftMode.OFF -> "Shift"; ShiftMode.ONCE -> "Shift on"; ShiftMode.LOCKED -> "Caps lock on" }
            background = backgroundFor(if (mode == ShiftMode.OFF) modifier else accent)
            setTextColor(if (mode == ShiftMode.OFF) ink else if (dark) surface else Color.WHITE)
        }
    }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        lastKeyTouch = SystemClock.uptimeMillis()
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) touches.finishRolling()
        val handled = super.dispatchTouchEvent(event)
        if (!settings.showToolbar && suggestions != null) {
            handler.removeCallbacks(suggestionVisibility); handler.postDelayed(suggestionVisibility, 500)
        }
        return handled
    }
    fun cancelPendingTouches() { touches.cancelAll(); handler.removeCallbacksAndMessages(null); popup?.dismiss(); popup = null }
    override fun onDetachedFromWindow() { cancelPendingTouches(); super.onDetachedFromWindow() }
    private fun render() {
        renderContent()
        if (settings.oneHanded == "off" || landscape) return
        val content = LinearLayout(context).apply { orientation = VERTICAL; isMotionEventSplittingEnabled = true }
        while (childCount > 0) {
            val child = getChildAt(0); removeView(child); content.addView(child)
        }
        val rail = LinearLayout(context).apply { orientation = VERTICAL; gravity = Gravity.CENTER }
        fun control(label: String, description: String, command: String) = panelButton(label) { listener.onCommand(command) }.apply {
            contentDescription = description
            if (Build.VERSION.SDK_INT >= 26) tooltipText = description
        }
        rail.addView(control("↔", "Use full-width keyboard", "oneHandedOff"), LayoutParams(-1, dp(48)))
        rail.addView(control(if (settings.oneHanded == "right") "‹" else "›",
            if (settings.oneHanded == "right") "Move keyboard left" else "Move keyboard right",
            if (settings.oneHanded == "right") "oneHandedLeft" else "oneHandedRight"), LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
        val container = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; isMotionEventSplittingEnabled = true }
        val railParams = LayoutParams(dp(48), -1).apply { setMargins(dp(4), 0, dp(4), 0) }
        if (settings.oneHanded == "right") container.addView(rail, railParams)
        container.addView(content, LayoutParams(0, -2, 1f))
        if (settings.oneHanded == "left") container.addView(rail, railParams)
        addView(container, LayoutParams(-1, -2))
    }
    private fun renderContent() {
        cancelPendingTouches(); removeAllViews(); letters.clear(); shiftKey = null; suggestions = null; drawnShift = null
        suggestionButtons.clear(); suggestionWords = emptyList(); suggestedCorrection = null; toolbarRow = null
        searchLabel = null; searchResults = null; searchScroller = null
        val topBar = if (settings.showToolbar && emojiSearch == null) FrameLayout(context).also { strip ->
            toolbarRow = toolbar().also { strip.addView(it, FrameLayout.LayoutParams(-1, -1)) }
            // Landscape leaves little height for the editor; portrait keeps 48dp touch targets.
            addView(strip, LayoutParams(-1, dp(if (landscape) LandscapeLayout.TOOLBAR else 48)))
        } else null
        if (emojiSearch != null) {
            emojiSearchPanel()
            if (page == 0) alphabet() else symbols()
            drawShift()
            return
        }
        if (page == 3) { emojiPanel(); return }
        if (page == 4) { clipboardPanel(); return }
        if (page == 5) { toolsPanel(); return }
        if (profile.assistedTyping && settings.suggestions && profile.kind == EditorKind.TEXT) {
            suggestions = LinearLayout(context).apply {
                gravity = Gravity.CENTER; isBaselineAligned = false; visibility = GONE
                background = backgroundFor(surface, keycap = false)
            }
            if (topBar != null) topBar.addView(suggestions, FrameLayout.LayoutParams(-1, -1))
            else addView(suggestions, LayoutParams(-1, dp(if (landscape) 32 else 40)))
            if (topBar != null) suggestions!!.addView(makeKey(Key("Tools", command = "tools"), toolbar = true), LayoutParams(dp(48), -1))
            repeat(3) {
                val button = TextView(context).apply {
                    textSize = 15f; setTextColor(ink); gravity = Gravity.CENTER; isFocusable = true
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(dp(6), 0, dp(6), 0); background = toolbarBackground(); isClickable = true
                    setOnClickListener { if (text.isNotEmpty()) { feedback(this); listener.onSuggestion(text.toString()) } }
                }
                suggestionButtons.add(button)
                suggestions!!.addView(button, LayoutParams(0, -1, 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
            }
            if (topBar != null) suggestions!!.addView(makeKey(Key("Keyboards", command = "keyboardPicker"), toolbar = true), LayoutParams(dp(48), -1))
        }
        if (profile.kind in listOf(EditorKind.NUMBER, EditorKind.PHONE)) numberPad()
        else if (profile.kind == EditorKind.DATETIME) dateTimePad()
        else if (page == 0) alphabet() else symbols()
        drawShift()
    }
    private fun toolbar(): LinearLayout {
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; isBaselineAligned = false
            background = backgroundFor(surface, keycap = false)
        }
        row.addView(makeKey(Key("Tools", command = "tools"), toolbar = true), LayoutParams(dp(48), -1))
        row.addView(makeKey(Key(if (profile.sensitive) "Private" else if (settings.language == "ro") "Română ▾" else "English ▾", command = "switch"), toolbar = true).apply {
            textSize = 13f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(4), 0, dp(4), 0)
        }, LayoutParams(0, -1, 1f))
        listOfNotNull(Key("Clipboard", command = "clipboard"), Key("Settings", command = "settings"),
            Key("Hide", command = "hide").takeIf { settings.oneHanded == "off" || landscape },
            Key("Keyboards", command = "keyboardPicker")).forEach {
            row.addView(makeKey(it, toolbar = true), LayoutParams(dp(48), -1))
        }
        return row
    }
    fun showSuggestions(words: List<String>, correction: String? = null) {
        if (suggestions == null) return
        val next = words.distinct().take(3)
        if (suggestionWords == next && suggestedCorrection == correction) return
        suggestionWords = next
        suggestedCorrection = correction
        applySuggestionVisibility()
        suggestionButtons.forEachIndexed { index, button ->
            val word = next.getOrNull(index).orEmpty()
            if (button.text.toString() != word) { button.text = word; button.contentDescription = "Insert suggestion $word" }
            val automatic = word.isNotEmpty() && word == correction
            button.background = toolbarBackground(automatic)
            button.setTextColor(if (automatic) accent else ink)
            button.typeface = Typeface.create(if (automatic) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
            button.isSelected = automatic
            if (Build.VERSION.SDK_INT >= 30) button.stateDescription = if (automatic) "Corrects on Space" else null
            if (Build.VERSION.SDK_INT >= 26) button.tooltipText = if (automatic) "Space to correct to $word" else "Insert $word"
            button.visibility = if (word.isEmpty()) INVISIBLE else VISIBLE
        }
    }
    private fun applySuggestionVisibility() {
        val row = suggestions ?: return
        val visibility = if (suggestionWords.isEmpty()) GONE else VISIBLE
        if (toolbarRow == null && row.visibility != visibility && (touches.hasTouches || SystemClock.uptimeMillis() - lastKeyTouch < 500)) {
            handler.removeCallbacks(suggestionVisibility); handler.postDelayed(suggestionVisibility, 500); return
        }
        // Suggestions replace the toolbar in the same fixed-height slot. Never
        // resize the IME for each word while fingers are already targeting keys.
        row.visibility = visibility
        toolbarRow?.visibility = if (visibility == GONE) VISIBLE else GONE
    }
    private fun alphabet() {
        if (settings.numberRow && emojiSearch == null && (!landscape || LandscapeLayout.showsNumberRow(screenHeight))) row("1234567890".map { Key(it.toString()) }, compact = true)
        row("qwertyuiop".mapIndexed { index, c -> Key(c.toString(), alternates = listOf(if (index == 9) "0" else "${index + 1}") + accents(c)) })
        row("asdfghjkl".map { Key(it.toString(), alternates = accents(it)) }, inset = 12)
        row(listOf(Key("⇧", command = "shift", weight = 1.35f)) + "zxcvbnm".map { Key(it.toString(), alternates = accents(it)) } + Key("⌫", command = "delete", weight = 1.35f))
        val contextKey = if (emojiSearch != null) "," else when (profile.kind) { EditorKind.EMAIL -> "@"; EditorKind.URL -> "/"; else -> "," }
        row(listOf(Key("?123", command = "symbols", weight = 1.3f), panelKey(),
            Key(contextKey, alternates = listOf(";", ":")), Key(if (settings.language == "ro") "Română" else "English", " ", weight = 3.2f),
            Key(".", alternates = listOf("?", "!", "…")), enterKey()))
    }
    private fun accents(char: Char): List<String> = when (char) {
        'a' -> listOf("ă", "â", "à", "á", "ä", "æ")
        'i' -> listOf("î", "í", "ì", "ï")
        's' -> listOf("ș", "ß", "ś", "š")
        't' -> listOf("ț", "ţ")
        'e' -> listOf("é", "è", "ê", "ë", "€")
        'o' -> listOf("ó", "ò", "ô", "ö", "œ")
        'u' -> listOf("ú", "ù", "û", "ü")
        'c' -> listOf("ç", "ć", "č"); 'n' -> listOf("ñ", "ń"); else -> emptyList()
    }
    private fun symbols() {
        val rows = if (page == 1) listOf("1234567890", "@#€%&-+()", "*\"':;!?/") else listOf("~`|•√π÷×¶∆", "£¥¢^°={}[]", "_\\<>$©®™")
        fun symbol(char: Char) = Key(char.toString(), alternates = when (char) {
            '"' -> listOf("„", "“", "”", "«", "»"); '\'' -> listOf("’", "‘"); '-' -> listOf("–", "—"); else -> emptyList()
        })
        row(rows[0].map(::symbol)); row(rows[1].map(::symbol), inset = 10)
        row(listOf(Key(if (page == 1) "=\\<" else "123", command = "more", weight = 1.4f)) + rows[2].map(::symbol) + Key("⌫", command = "delete", weight = 1.4f))
        row(listOf(Key("ABC", command = "alphabet", weight = 1.3f), panelKey(), Key(","), Key("space", " ", weight = 3.2f), Key("."), enterKey()))
    }
    private fun numberPad() {
        val phone = profile.kind == EditorKind.PHONE
        row(listOf(Key("1"), Key("2"), Key("3"), Key("⌫", command = "delete")))
        row(listOf(Key("4"), Key("5"), Key("6"), Key(if (phone) "+" else if (profile.signed) "−" else ",", if (phone) "+" else if (profile.signed) "-" else ",")))
        row(listOf(Key("7"), Key("8"), Key("9"), Key(if (phone) "#" else "/")))
        row(listOf(if (settings.showToolbar) Key("🌐", command = "switch") else Key("⋯", command = "tools"), Key("0", alternates = if (phone) listOf("+") else emptyList()),
            Key(if (phone) "*" else ".", alternates = if (!phone) listOf(",") else emptyList()), Key(profile.actionLabel, command = "enter")))
    }
    private fun dateTimePad() {
        row(listOf(Key("1"), Key("2"), Key("3"), Key("⌫", command = "delete")))
        row(listOf(Key("4"), Key("5"), Key("6"), Key(":")))
        row(listOf(Key("7"), Key("8"), Key("9"), Key("-")))
        row(listOf(if (settings.showToolbar) Key("🌐", command = "switch") else Key("⋯", command = "tools"),
            Key("/", alternates = listOf(".", ",")), Key("0"), Key("space", " "), Key(profile.actionLabel, command = "enter")))
    }
    private fun emojiPanel() {
        val categories = listOf("Recent") + EmojiCatalog.categories.keys
        val tabs = LinearLayout(context)
        categories.forEach { category ->
            tabs.addView(TextView(context).apply {
                text = category; textSize = 13f; setTextColor(if (category == emojiCategory) accent else ink)
                setPadding(dp(12), dp(10), dp(12), dp(10)); contentDescription = "$category emoji"
                isSelected = category == emojiCategory
                background = if (isSelected) backgroundFor(modifier) else null
                setOnClickListener { emojiCategory = category; listener.onEmojiCategory(category); render() }
            }, LayoutParams(-2, dp(42)))
        }
        val tabScroller = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(tabs) }
        val categoryBar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; isBaselineAligned = false }
        categoryBar.addView(makeKey(Key("Search emoji", command = "emojiSearch"), toolbar = true), LayoutParams(dp(48), dp(48)))
        categoryBar.addView(tabScroller, LayoutParams(0, dp(48), 1f))
        addView(categoryBar, LayoutParams(-1, dp(48)))
        tabs.getChildAt(categories.indexOf(emojiCategory))?.let { selected -> tabScroller.post { tabScroller.smoothScrollTo(selected.left, 0) } }
        val emojis = if (emojiCategory == "Recent") recent else EmojiCatalog.categories[emojiCategory].orEmpty()
        val content = LinearLayout(context).apply { orientation = VERTICAL }
        if (emojis.isEmpty()) content.addView(panelMessage("Your recently used emoji appear here.\nChoose a category above to get started."))
        val columns = if (landscape) 12 else 8
        emojis.chunked(columns).forEach { group ->
            val line = LinearLayout(context)
            group.forEach { emoji ->
                line.addView(emojiButton(emoji), LayoutParams(0, dp(48), 1f))
            }
            repeat(columns - group.size) { line.addView(View(context), LayoutParams(0, dp(48), 1f)) }
            content.addView(line)
        }
        addView(ScrollView(context).apply { addView(content); isFillViewport = true }, LayoutParams(-1, dp(if (landscape) 76 else 168)))
        panelFooter()
    }
    private fun emojiButton(emoji: String) = TextView(context).apply {
        text = emoji; textSize = 27f; gravity = Gravity.CENTER; contentDescription = EmojiCatalog.description(emoji)
        isClickable = true; isFocusable = true; background = toolbarBackground()
        setOnClickListener { feedback(this); listener.onEmoji(emoji); if (profile.assistedTyping) recent = (listOf(emoji) + recent).distinct().take(24) }
        val variants = EmojiCatalog.variants(emoji)
        if (variants.isNotEmpty()) setOnLongClickListener { showAlternates(this, variants, true); true }
    }
    private fun openEmojiSearch() {
        searchShiftState.reset()
        emojiSearch = EmojiSearchSession(); page = 0; render()
    }
    private fun closeEmojiSearch() { emojiSearch = null }
    private fun emojiSearchPanel() {
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(panelButton("Back") { closeEmojiSearch(); page = 3; render() }.apply {
            contentDescription = "Back to emoji categories"
        }, LayoutParams(dp(52), dp(44)))
        searchLabel = TextView(context).apply {
            textSize = 15f; setTextColor(ink); gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.START
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also { header.addView(it, LayoutParams(0, dp(44), 1f)) }
        header.addView(panelButton("Clear") { emojiSearch?.clear(); refreshEmojiSearch() }.apply {
            contentDescription = "Clear emoji search"
        }, LayoutParams(dp(52), dp(44)))
        addView(header)
        searchResults = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        searchScroller = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = true; isFillViewport = true; addView(searchResults)
        }.also { addView(it, LayoutParams(-1, dp(52))) }
        refreshEmojiSearch()
    }
    private fun refreshEmojiSearch() {
        val query = emojiSearch?.query ?: return
        searchLabel?.apply {
            text = query.ifEmpty { "Search emoji…" }; contentDescription = "Emoji search: $query"
        }
        searchResults?.removeAllViews(); searchScroller?.scrollTo(0, 0)
        if (query.isBlank()) showEmojiSearchResults(query, (recent + EmojiCatalog.categories.getValue("Faces")).distinct().take(24))
        else {
            searchResults?.addView(panelMessage("Searching…"))
            listener.onEmojiSearch(query)
        }
    }
    fun showEmojiSearchResults(query: String, emojis: List<String>) {
        if (emojiSearch?.query != query) return
        val results = searchResults ?: return
        results.removeAllViews()
        if (emojis.isEmpty()) results.addView(panelMessage("No emoji found. Try another word.").apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        else emojis.forEach { results.addView(emojiButton(it), LayoutParams(dp(48), dp(48))) }
    }
    private fun sendText(value: String) {
        val search = emojiSearch
        if (search == null) listener.onText(value)
        else {
            search.append(if (displayedShift == ShiftMode.OFF) value else value.uppercase(java.util.Locale.ROOT))
            searchShiftState.consume(); drawShift()
            refreshEmojiSearch()
        }
    }
    private fun sendCommand(command: String, longPress: Boolean = false) {
        val search = emojiSearch
        if (search == null) { listener.onCommand(command, longPress); return }
        when (command) {
            "delete" -> { search.backspace(); refreshEmojiSearch() }
            "shift" -> {
                if (longPress) searchShiftState.lock() else searchShiftState.tap(SystemClock.uptimeMillis())
                drawShift()
            }
            "enter" -> { closeEmojiSearch(); page = 3; render() }
            "switch" -> Unit
            else -> { closeEmojiSearch(); listener.onCommand(command, longPress) }
        }
    }
    private fun enterKey() = Key(if (emojiSearch != null) "Done" else profile.actionLabel, command = "enter", weight = 1.45f)
    private fun panelKey() = if (settings.showToolbar || emojiSearch != null) Key("☺", command = "emoji") else Key("⋯", command = "tools")
    private fun panelMessage(message: String) = TextView(context).apply {
        text = message; textSize = 14f; setTextColor(ink); gravity = Gravity.CENTER
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }
    private fun panelFooter() = row(listOf(Key("ABC", command = "alphabet", weight = 1.4f), Key("⋯", command = "tools"),
        Key("space", " ", weight = 3f), Key("⌫", command = "delete"), Key(profile.actionLabel, command = "enter", weight = 1.4f)))
    fun showClipboard(entries: List<ClipboardEntry>, enabled: Boolean) {
        if (profile.sensitive) return
        clips = entries; historyEnabled = enabled; page = 4; render()
    }
    fun refreshClipboard(entries: List<ClipboardEntry>, enabled: Boolean) {
        clips = if (profile.sensitive) emptyList() else entries; historyEnabled = enabled
        if (page == 4) render()
    }
    fun clearTransientPanels() {
        clips = emptyList()
        val searching = emojiSearch != null
        closeEmojiSearch()
        if (searching || page in 4..5) { page = 0; render() }
    }
    private fun clipboardPanel() {
        val content = LinearLayout(context).apply { orientation = VERTICAL }
        content.addView(panelMessage(if (historyEnabled) "Clipboard · unpinned clips expire after 1 hour" else "Clipboard · history is off\nOnly the current copied text is shown."))
        val actions = LinearLayout(context)
        actions.addView(panelButton(if (historyEnabled) "Turn history off" else "Turn history on") { listener.onCommand("clipboardHistory") }, LayoutParams(0, dp(44), 1f))
        if (historyEnabled && clips.isNotEmpty()) actions.addView(panelButton("Clear all") { listener.onClipboardAction("clear", "") }, LayoutParams(0, dp(44), 1f))
        content.addView(actions)
        if (clips.isEmpty()) content.addView(panelMessage("No copied text yet. Copy text in an app, then open Clipboard.\nPrivate or sensitive clips are never shown."))
        clips.forEach { clip ->
            val card = LinearLayout(context).apply { orientation = VERTICAL; background = backgroundFor(keyColor) }
            card.addView(TextView(context).apply {
                text = clip.text; setTextColor(ink); textSize = 16f; maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(12), dp(12), dp(12), dp(12)); minHeight = dp(48)
                contentDescription = "Paste clip: ${clip.text}"; isClickable = true
                setOnClickListener { feedback(this); listener.onClipboardPaste(clip.text) }
            }, LayoutParams(-1, -2))
            if (historyEnabled) {
                val controls = LinearLayout(context)
                controls.addView(panelButton(if (clip.pinned) "Unpin" else "Pin") { listener.onClipboardAction("pin", clip.text) }, LayoutParams(0, dp(44), 1f))
                controls.addView(panelButton("Delete clip") { listener.onClipboardAction("delete", clip.text) }, LayoutParams(0, dp(44), 1f))
                card.addView(controls)
            }
            content.addView(card, LayoutParams(-1, -2).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        }
        addView(ScrollView(context).apply { addView(content) }, LayoutParams(-1, dp(if (landscape) 120 else 212)))
        panelFooter()
    }
    private fun panelButton(label: String, action: () -> Unit) = TextView(context).apply {
        text = label; setTextColor(accent); textSize = 14f; gravity = Gravity.CENTER
        contentDescription = label; background = backgroundFor(modifier); isClickable = true; isFocusable = true
        setOnClickListener { feedback(this); action() }
    }
    private fun toolsPanel() {
        val firstTool = childCount
        row(listOf(Key("Emoji", command = "emoji"), Key("Clipboard", command = "clipboard"),
            Key("Keyboards", command = "keyboardPicker"), Key("Settings", command = "settings")))
        row(listOf(Key("Select all", command = "selectAll"), Key("Copy", command = "copy"), Key("Cut", command = "cut")))
        row(listOf(Key("‹", command = "left"), Key("›", command = "right"), Key("Language", command = "switch"), Key(if (settings.showToolbar) "Hide toolbar" else "Show toolbar", command = "toolbar")))
        row(listOf(Key("Home", command = "home"), Key("↑", command = "up"), Key("↓", command = "down"), Key("End", command = "end")))
        row(listOf(Key("Delete word", command = "deleteWord"), Key("Left hand", command = "oneHandedLeft"), Key("Right hand", command = "oneHandedRight")))
        val content = LinearLayout(context).apply { orientation = VERTICAL }
        while (childCount > firstTool) {
            val child = getChildAt(firstTool); removeView(child); content.addView(child)
        }
        addView(ScrollView(context).apply {
            addView(content); isFillViewport = true; contentDescription = "Keyboard tools list"
        }, LayoutParams(-1, dp(if (landscape) 120 else 240)))
        panelFooter()
    }
    private fun row(keys: List<Key>, inset: Int = 0, compact: Boolean = false) {
        val line = LinearLayout(context).apply { setPadding(dp(inset), 0, dp(inset), 0); gravity = Gravity.CENTER; isBaselineAligned = false }
        val height = if (compact) if (landscape) LandscapeLayout.NUMBER_ROW else 40
            else if (landscape) LandscapeLayout.keyHeight(screenHeight) else settings.keyHeight
        val margin = dp(if (landscape) LandscapeLayout.KEY_MARGIN else 3)
        keys.forEach { key ->
            val view = makeKey(key)
            val target = KeyTouchTarget(context, view)
            target.addView(view, FrameLayout.LayoutParams(-1, -1).apply {
                setMargins(dp(settings.keySpacing), margin, dp(settings.keySpacing), margin)
            })
            line.addView(target, LayoutParams(0, dp(height) + margin * 2, key.weight))
        }
        addView(line, LayoutParams(-1, -2))
    }
    private fun backgroundFor(color: Int, keycap: Boolean = true): RippleDrawable {
        val alpha = if (photo != null) 215 else 255
        val shape = GradientDrawable().apply {
            setColor((color and 0x00FFFFFF) or (alpha shl 24))
            cornerRadius = dp(if (keycap) settings.keyCornerRadius else 8).toFloat()
            if (keycap && settings.keyBorders) setStroke(dp(1), (ink and 0x00FFFFFF) or (100 shl 24))
        }
        return RippleDrawable(ColorStateList.valueOf(Color.argb(50, 100, 150, 230)), shape, null)
    }
    private fun toolbarBackground(highlighted: Boolean = false): RippleDrawable {
        fun shape(color: Int) = InsetDrawable(GradientDrawable().apply {
            setColor(color); cornerRadius = dp(12).toFloat()
        }, dp(4))
        return RippleDrawable(ColorStateList.valueOf(Color.argb(45, Color.red(accent), Color.green(accent), Color.blue(accent))),
            shape(if (highlighted) modifier else Color.TRANSPARENT), shape(Color.WHITE))
    }
    private fun feedback(view: View) {
        if (settings.haptics) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        // The volume overload plays even when Android's touch sounds are off; Aster's own setting chose sound.
        if (settings.sound) context.getSystemService(AudioManager::class.java).playSoundEffect(AudioManager.FX_KEY_CLICK, -1f)
    }
    private fun showAlternates(anchor: View, values: List<String>, emoji: Boolean = false) {
        popup?.dismiss()
        val line = LinearLayout(context).apply { setPadding(dp(4), dp(4), dp(4), dp(4)); setBackgroundColor(modifier) }
        values.forEach { value -> line.addView(TextView(context).apply {
            text = if (!emoji && displayedShift != ShiftMode.OFF) ShiftState.upper(value) else value
            gravity = Gravity.CENTER; textSize = if (emoji) 25f else 22f; setTextColor(ink)
            contentDescription = if (emoji) EmojiCatalog.description(value) else value
            setOnClickListener { feedback(this); if (emoji) listener.onEmoji(value) else sendText(value); popup?.dismiss() }
        }, LayoutParams(dp(44), dp(48))) }
        val scroller = HorizontalScrollView(context).apply { addView(line) }
        // The editor must keep input focus while alternatives are open. A focusable
        // popup restarts the input session and dismisses itself on recent Android.
        popup = PopupWindow(scroller, minOf(dp(44 * values.size + 8), resources.displayMetrics.widthPixels - dp(12)), dp(56), false).apply {
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setBackgroundDrawable(ColorDrawable(modifier)); isOutsideTouchable = true; elevation = dp(8).toFloat()
            showAsDropDown(anchor, -dp(12), -anchor.height - dp(56))
        }
    }
    @SuppressLint("ClickableViewAccessibility")
    private fun makeKey(key: Key, toolbar: Boolean = false): TextView {
        val command = key.command
        val secondary = key.alternates.firstOrNull()?.takeIf {
            settings.secondarySymbols && !toolbar && key.value.length == 1
        }
        val view: TextView = KeyLabelView(context, secondary).apply {
            toolbarIcon = command?.takeIf { toolbar && it in listOf("tools", "clipboard", "settings", "hide", "keyboardPicker", "emojiSearch") }
        }
        view.apply {
            text = key.label; gravity = Gravity.CENTER
            textSize = if (toolbar) 23f else if (key.label.length > 2) 13f else 22f
            setTextColor(when { command == "enter" -> if (dark) surface else Color.WHITE; toolbar && command in listOf("tools", "keyboardPicker") -> accent; else -> ink })
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            background = if (toolbar) toolbarBackground(command == "keyboardPicker")
                else backgroundFor(when { command == "enter" -> accent; command != null || key.value == " " -> modifier; else -> keyColor })
            isFocusable = true; isClickable = true
            contentDescription = when (command) {
                "delete" -> "Delete, hold to repeat"; "enter" -> if (emojiSearch != null) "Finish emoji search" else if (profile.actionLabel == "↵") "Enter" else profile.actionLabel
                "shift" -> "Shift, double tap for caps lock"; "switch" -> "Switch English and Romanian, hold to choose another keyboard"
                "keyboardPicker" -> "Change keyboard or voice input"
                "hide" -> "Hide keyboard"; "left" -> "Move cursor left, hold to select"; "right" -> "Move cursor right, hold to select"
                "up" -> "Move cursor up, hold to select"; "down" -> "Move cursor down, hold to select"
                "home" -> "Start of line, hold to select"; "end" -> "End of line, hold to select"
                "deleteWord" -> "Delete previous word"; "oneHandedLeft" -> "Use left-handed keyboard"; "oneHandedRight" -> "Use right-handed keyboard"
                "selectAll" -> "Select all"; "settings" -> "Open keyboard settings"; "symbols" -> "Numbers and symbols"
                "tools" -> "Keyboard tools"; "clipboard" -> "Clipboard"; "copy" -> "Copy selection"; "cut" -> "Cut selection"
                "toolbar" -> if (settings.showToolbar) "Hide toolbar" else "Show toolbar"
                "more" -> "More symbols"; "alphabet" -> "Letters"; "emoji" -> "Emoji"; "emojiSearch" -> "Search emoji"
                else -> if (key.value == " ") if (emojiSearch != null) "Space in emoji search" else "Space, hold to switch language" else key.label + if (key.alternates.isNotEmpty()) ", hold for alternatives" else ""
            }
        }
        if (toolbar && Build.VERSION.SDK_INT >= 26) view.tooltipText = view.contentDescription
        if (profile.sensitive && command in listOf("clipboard", "copy", "cut")) {
            view.isEnabled = false; view.alpha = .4f
            view.contentDescription = "${key.label} unavailable in private fields"
            return view
        }
        // Moving safely needs a short read, which private fields never allow.
        if (profile.sensitive && command in listOf("left", "right", "up", "down")) {
            view.alpha = .4f
            view.contentDescription = "Hold to select $command; moving is unavailable in private fields"
        }
        if (command == "shift") shiftKey = view
        if (command == null && key.value.length == 1 && key.value[0].isLetter()) letters.add(view to key.value)
        view.setOnClickListener {
            feedback(view)
            when (command) {
                "symbols" -> { page = 1; render() }; "more" -> { page = if (page == 1) 2 else 1; render() }
                "alphabet" -> { page = 0; render() }; "emoji" -> { closeEmojiSearch(); page = 3; render() }
                "emojiSearch" -> openEmojiSearch()
                "tools" -> { closeEmojiSearch(); page = 5; render() }
                null -> sendText(key.value); else -> sendCommand(command)
            }
        }
        if (key.alternates.isNotEmpty() || command in listOf("shift", "left", "right", "up", "down", "home", "end", "switch", "emoji") || key.value == " ") {
            view.setOnLongClickListener {
                feedback(view)
                when { key.alternates.isNotEmpty() -> showAlternates(view, key.alternates)
                    command == "emoji" -> { closeEmojiSearch(); page = 5; render() }
                    key.value == " " -> sendCommand("switch")
                    else -> sendCommand(command!!, true) }
                true
            }
        }
        // Private fields still recognize the drag, although it moves nothing.
        // Otherwise a slow drag would become a hold and switch the language.
        val dragsCursor = key.value == " " && emojiSearch == null
        if (dragsCursor && !profile.sensitive) {
            if (Build.VERSION.SDK_INT >= 26) view.tooltipText = "Swipe Space to move the cursor; hold to switch language"
        }
        view.setOnTouchListener(KeyTouchHandler(view, handler, touches, settings.longPressDelay.toLong(),
            rollAllowed = command == null || command in listOf("shift", "delete"),
            repeatDelete = if (command == "delete") ({ sendCommand("delete") }) else null,
            cursorMove = if (dragsCursor) ({ steps -> listener.onCursorMove(steps) }) else null,
            holdFeedback = { feedback(view) }))
        return view
    }
}
