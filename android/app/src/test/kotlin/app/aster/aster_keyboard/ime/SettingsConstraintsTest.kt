package app.aster.aster_keyboard.ime

import app.aster.aster_keyboard.settings.KeyboardSettings
import app.aster.aster_keyboard.settings.SettingsConstraints
import org.junit.Assert.*
import org.junit.Test

class SettingsConstraintsTest {
    @Test fun eachIntegerPreferenceUsesItsOwnRange() {
        assertEquals(66, SettingsConstraints.integer("keyHeight", 999))
        assertEquals(0, SettingsConstraints.integer("keySpacing", -1))
        assertEquals(5, SettingsConstraints.integer("keySpacing", 999))
        assertEquals(0, SettingsConstraints.integer("keyCornerRadius", -1))
        assertEquals(18, SettingsConstraints.integer("keyCornerRadius", 999))
        assertEquals(200, SettingsConstraints.integer("longPressDelay", 0))
        assertEquals(800, SettingsConstraints.integer("longPressDelay", 999))
    }
    @Test fun ordinaryValuesArePreserved() {
        assertEquals(3, SettingsConstraints.integer("keySpacing", 3))
        assertEquals(12, SettingsConstraints.integer("keyCornerRadius", 12.0))
        assertEquals(650, SettingsConstraints.integer("longPressDelay", 650L))
    }
    @Test fun nonFiniteNumbersAreRejected() {
        listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY).forEach { invalid ->
            try { SettingsConstraints.integer("keySpacing", invalid); fail("Non-finite value accepted") }
            catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun unknownIntegerKeysAreRejected() {
        try { SettingsConstraints.integer("wallpaperDim", 1); fail("Unknown integer key accepted") }
        catch (_: IllegalArgumentException) { }
    }
    @Test fun defaultsAreBackwardCompatibleAndIncludedInTheBridgeSnapshot() {
        val defaults = KeyboardSettings()
        val values = defaults.toMap()
        assertEquals(2, values["keySpacing"])
        assertEquals(8, values["keyCornerRadius"])
        assertEquals(false, values["keyBorders"])
        assertEquals(true, values["secondarySymbols"])
        assertEquals(400, values["longPressDelay"])
        assertEquals(true, values["showToolbar"])
        assertEquals(false, values["clipboardHistoryEnabled"])
    }
    private fun rejects(patch: Map<String, Any>) {
        try { SettingsConstraints.merge(KeyboardSettings().toMap(), patch); fail("Invalid patch accepted: $patch") }
        catch (_: IllegalArgumentException) { }
    }
    @Test fun mergeRejectsUnknownKeysWrongTypesAndInvalidChoices() {
        rejects(mapOf("unknown" to true))
        rejects(mapOf("haptics" to "yes"))
        rejects(mapOf("keyHeight" to "tall"))
        rejects(mapOf("wallpaperDim" to Double.NaN))
        rejects(mapOf("theme" to "sepia"))
        rejects(mapOf("oneHanded" to "up"))
        rejects(mapOf("englishEnabled" to false, "romanianEnabled" to false))
    }
    @Test fun mergeClampsNumbersAndKeepsTheLanguageEnabled() {
        val values = SettingsConstraints.merge(KeyboardSettings().toMap(),
            mapOf("keyHeight" to 999, "wallpaperDim" to 2.0, "language" to "en", "englishEnabled" to false))
        assertEquals(66, values["keyHeight"])
        assertEquals(.85, values["wallpaperDim"])
        assertEquals("ro", values["language"])
    }
    @Test fun fiveHundredValidWordsAreTheLimit() {
        fun words(count: Int) = (1..count).joinToString("\n") { n -> "w" + n.toString().map { 'a' + (it - '0') }.joinToString("") }
        SettingsConstraints.merge(KeyboardSettings().toMap(), mapOf("personalWordsEn" to words(500)))
        rejects(mapOf("personalWordsEn" to words(501)))
    }
    @Test fun mergeNormalizesPersonalWordsAndValidatesThemByCodePoint() {
        val values = SettingsConstraints.merge(KeyboardSettings().toMap(),
            mapOf("personalWordsEn" to "  Alexandra \n\nȘtefan\nAlexandra\nO'Neil\nJean-Luc\n𝒜lpha"))
        assertEquals("Alexandra\nȘtefan\nO'Neil\nJean-Luc\n𝒜lpha", values["personalWordsEn"])
        rejects(mapOf("personalWordsRo" to "two words"))
        rejects(mapOf("personalWordsRo" to "ab1"))
        rejects(mapOf("personalWordsRo" to "a".repeat(41)))
    }
    @Test fun personalWordsUseUnicodeLettersLikeTheCompanion() {
        assertTrue(SettingsConstraints.isPersonalWord("𝒜lpha")) // Outside the BMP: a surrogate pair.
        assertTrue(SettingsConstraints.isPersonalWord("mulțumesc"))
        assertFalse(SettingsConstraints.isPersonalWord(""))
        assertFalse(SettingsConstraints.isPersonalWord("😀"))
        assertFalse(SettingsConstraints.isPersonalWord("a_b"))
    }
    @Test fun maximumDimmingReachesTheCompanionAsItsSliderMaximum() {
        // 0.85f.toDouble() is 0.8500000238..., which exceeds Flutter's slider maximum.
        assertEquals(.85, KeyboardSettings(wallpaperDim = .85f).toMap()["wallpaperDim"])
        assertEquals(.35, KeyboardSettings().toMap()["wallpaperDim"])
    }
}
