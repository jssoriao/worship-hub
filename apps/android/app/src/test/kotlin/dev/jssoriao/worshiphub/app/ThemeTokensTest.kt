package dev.jssoriao.worshiphub.app

import dev.jssoriao.worshiphub.app.ui.Contrast
import dev.jssoriao.worshiphub.app.ui.Palette
import dev.jssoriao.worshiphub.app.ui.Roles
import dev.jssoriao.worshiphub.app.ui.ThemeMode
import dev.jssoriao.worshiphub.app.ui.Tokens
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The theme's colours against `contracts/theme-tokens.json` (made from the web `index.css`): every token is equal, the same
 * contrast pairs as the web's `theme.test.ts` pass in both themes (text 4.5, non-text 3), and the Material roles built
 * from the tokens read. Gradle runs tests in `apps/android/app`; `-Dtheme=<path>` points elsewhere.
 */
class ThemeTokensTest {
    private val fixture: JsonObject = Json.parseToJsonElement(
        File(System.getProperty("theme") ?: "../../../contracts/theme-tokens.json").readText(),
    ).jsonObject

    private fun themeOf(name: String) = fixture["themes"]!!.jsonObject[name]!!.jsonObject

    private fun argb(token: JsonObject): Long {
        val hex = token["hex"]!!.jsonPrimitive.content.removePrefix("#").toLong(16)
        val alpha = Math.round(token["alpha"]!!.jsonPrimitive.double * 255)
        return (alpha shl 24) or hex
    }

    private val themes: List<Triple<String, Tokens, Tokens>> = listOf(
        Triple("dark", Palette.dark, Palette.light), Triple("light", Palette.light, Palette.dark),
    )

    @Test
    fun everyTokenEqualsTheFixture() {
        for ((name, tokens, _) in themes) {
            val expected = themeOf(name)
            assertEquals("$name: the same token names", expected.keys, tokens.byName.keys)
            for ((token, value) in expected) {
                assertEquals("$name $token", argb(value.jsonObject), tokens.byName.getValue(token))
            }
        }
    }

    // [text, on, minimum]: the web's PAIRS
    private val pairs = listOf(
        Triple("foreground", "background", 4.5), Triple("foreground", "card", 4.5), Triple("foreground", "popover", 4.5),
        Triple("foreground", "secondary", 4.5), Triple("foreground", "sidebar", 4.5),
        Triple("muted-foreground", "background", 4.5), Triple("muted-foreground", "card", 4.5), Triple("muted-foreground", "secondary", 4.5),
        Triple("highlight", "background", 4.5), Triple("highlight", "card", 4.5), Triple("ring", "background", 3.0), Triple("ring", "card", 3.0),
        Triple("brand-foreground", "brand", 4.5), Triple("destructive", "background", 4.5), Triple("destructive-foreground", "destructive", 4.5),
        Triple("accent-2", "background", 3.0), Triple("success", "background", 4.5), Triple("success", "card", 4.5),
        Triple("warning", "background", 4.5), Triple("warning", "card", 4.5), Triple("destructive", "card", 4.5),
        Triple("highlight", "secondary", 4.5), Triple("primary-foreground", "primary", 4.5),
        Triple("sidebar-primary-foreground", "sidebar-primary", 4.5), Triple("solo-foreground", "solo", 4.5),
        Triple("paper-foreground", "paper", 4.5), Triple("paper-muted", "paper", 4.5), Triple("paper-muted", "paper-hover", 4.5),
        Triple("night-foreground", "night", 4.5), Triple("night-muted", "night", 4.5), Triple("night-chord", "night", 4.5),
        // not web rules: what the native screens add (the chord colour on the cards (its colour on the sheets is in the sheet test), the Mute and Solo off state,
        // the active tab on its pill)
        Triple("highlight", "accent", 4.5),
        Triple("muted-foreground", "accent", 4.5),
    )

    @Test
    fun theWebsContrastPairsPassInBothThemes() {
        for ((name, tokens, _) in themes) for ((text, on, min) in pairs) {
            val ratio = Contrast.ratio(tokens.byName.getValue(text), tokens.byName.getValue(on))
            assertTrue("$name: $text on $on is %.2f, needs $min".format(ratio), ratio >= min)
        }
    }

    @Test
    fun theBackgroundIsThePageColour() {
        // the page colours theme.ts and the web's index.html use
        assertTrue(Contrast.ratio(Palette.dark.background, 0xFF0A162C) < 1.05)
        assertTrue(Contrast.ratio(Palette.light.background, 0xFFFBF3E6) < 1.05)
    }

    @Test
    fun goldIsNotTextOnTheLightPage() {
        // why Light has its own highlight
        assertTrue(Contrast.ratio(Palette.light.brand, Palette.light.background) < 3)
    }

    @Test
    fun theWindowColourBeforeComposeIsTheDarkPage() {
        val xml = File("src/main/res/values/colors.xml").readText()
        val hex = Regex("""<color name="page">#([0-9a-fA-F]{6})</color>""").find(xml)!!.groupValues[1]
        assertEquals(Palette.dark.background and 0xFFFFFF, hex.toLong(16))
    }

    @Test
    fun modesParseAndResolveLikeTheWeb() {
        assertEquals(listOf("Dark", "Light", "System"), ThemeMode.entries.map { it.label })
        assertEquals(ThemeMode.Dark, ThemeMode.default)
        assertEquals(ThemeMode.Dark, ThemeMode.parse(null))
        assertEquals(ThemeMode.Dark, ThemeMode.parse("blue"))
        assertEquals(ThemeMode.Light, ThemeMode.parse("light"))
        assertEquals(ThemeMode.System, ThemeMode.parse("system"))
        assertTrue(ThemeMode.Dark.isDark(systemIsDark = false))
        assertTrue(!ThemeMode.Light.isDark(systemIsDark = true))
        assertTrue(ThemeMode.System.isDark(systemIsDark = true))
        assertTrue(!ThemeMode.System.isDark(systemIsDark = false))
    }

    @Test
    fun theMaterialRolesReadInBothThemes() {
        for ((name, tokens, other) in themes) {
            val r = Roles.of(tokens, other, dark = name == "dark")
            val text = listOf(
                "primary" to (r.onPrimary to r.primary), "primaryContainer" to (r.onPrimaryContainer to r.primaryContainer),
                "secondary" to (r.onSecondary to r.secondary), "secondaryContainer" to (r.onSecondaryContainer to r.secondaryContainer),
                "tertiary" to (r.onTertiary to r.tertiary), "tertiaryContainer" to (r.onTertiaryContainer to r.tertiaryContainer),
                "error" to (r.onError to r.error), "errorContainer" to (r.onErrorContainer to r.errorContainer),
                "background" to (r.onBackground to r.background), "surface" to (r.onSurface to r.surface),
                "surfaceLowest" to (r.onSurface to r.surfaceContainerLowest), "surfaceLow" to (r.onSurface to r.surfaceContainerLow),
                "surfaceContainer" to (r.onSurface to r.surfaceContainer), "surfaceHigh" to (r.onSurface to r.surfaceContainerHigh),
                "surfaceHighest" to (r.onSurface to r.surfaceContainerHighest), "surfaceVariant" to (r.onSurfaceVariant to r.surfaceVariant),
                "variant on surface" to (r.onSurfaceVariant to r.surface), "variant on container" to (r.onSurfaceVariant to r.surfaceContainer),
                "variant on high" to (r.onSurfaceVariant to r.surfaceContainerHigh), "inverse" to (r.inverseOnSurface to r.inverseSurface),
                "inverse action" to (r.inversePrimary to r.inverseSurface),
                "error on surface" to (r.error to r.surface), "error on container" to (r.error to r.surfaceContainer),
                "error on high" to (r.error to r.surfaceContainerHigh),
            )
            for ((role, pair) in text) {
                val ratio = Contrast.ratio(pair.first, pair.second)
                assertTrue("$name: $role is %.2f, needs 4.5".format(ratio), ratio >= 4.5)
            }
            // lines and focus: non-text 3
            assertTrue("$name: outline", Contrast.ratio(r.outline, r.surface) >= 3)
        }
    }

    @Test
    fun tabletSheetTextAndLinesRead() {
        for ((name, tokens, _) in themes) {
            val sheet = if (name == "dark") tokens.night else tokens.paper
            val text = if (name == "dark") tokens.nightForeground else tokens.paperForeground
            val muted = if (name == "dark") tokens.nightMuted else tokens.paperMuted
            assertTrue("$name sheet text", Contrast.ratio(text, sheet) >= 4.5)
            assertTrue("$name sheet muted", Contrast.ratio(muted, sheet) >= 4.5)
            assertTrue("$name chord on sheet", Contrast.ratio(tokens.highlight, sheet) >= 4.5)
        }
    }
}
