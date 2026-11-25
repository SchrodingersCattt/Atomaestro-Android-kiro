package dev.mattervis.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

/**
 * Product label, compact header and the cool gray-blue shell palette (contrast ratios are computed from the colour
 * resources, WCAG 2.x relative luminance). Element colours are not part of the shell and must not change.
 */
class ShellThemeTest {
    private fun res(path: String) = File("src/main/res/$path").readText()
    private fun src(name: String) = File("src/main/java/dev/mattervis/android/$name").readText()

    private val colors: Map<String, Int> by lazy {
        Regex("<color name=\"([a-z_]+)\">#([0-9A-Fa-f]{6})</color>").findAll(res("values/colors.xml"))
            .associate { it.groupValues[1] to it.groupValues[2].toInt(16) }
    }

    private fun color(name: String) = colors[name] ?: error("missing color $name")

    private fun luminance(rgb: Int): Double {
        fun lin(c: Int): Double { val s = c / 255.0; return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * lin((rgb shr 16) and 0xFF) + 0.7152 * lin((rgb shr 8) and 0xFF) + 0.0722 * lin(rgb and 0xFF)
    }

    private fun contrast(a: Int, b: Int): Double {
        val la = luminance(a); val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun string(name: String) = Regex("<string name=\"$name\">(.*?)</string>").find(res("values/strings.xml"))!!.groupValues[1]

    // ---- product label ---------------------------------------------------------------------------------------------

    @Test fun launcherLabelAndHeaderAreExactlyAtomaestro() {
        assertEquals("Atomaestro", string("app_name"))
        assertEquals("Atomaestro", string("brand"))
        assertTrue(File("src/main/AndroidManifest.xml").readText().contains("android:label=\"@string/app_name\""))
        assertTrue(res("layout/view_header.xml").contains("android:text=\"@string/brand\""))
        // No visible string or layout text names the platform in the product label.
        assertFalse(res("values/strings.xml").contains("Atomaestro Android"))
        assertFalse(res("layout/view_header.xml").contains("Android"))
    }

    @Test fun applicationIdAndPackageAreUnchanged() {
        val gradle = File("build.gradle.kts").readText()
        assertTrue(gradle.contains("namespace = \"dev.mattervis.android\""))
        assertTrue(gradle.contains("applicationId = \"dev.mattervis.android\""))
        assertTrue(gradle.contains("versionCode = 6"))
        assertTrue(gradle.contains("versionName = \"1.0.5\""))
        assertTrue(File("src/main/java/dev/mattervis/android/MainActivity.kt").readText().startsWith("package dev.mattervis.android"))
        // Pinned dependencies and the existing debug setup are untouched by this change.
        assertTrue(gradle.contains("install(\"-r\", \"../requirements.txt\")"))
        assertTrue(gradle.contains("options(\"--no-deps\")"))
        assertTrue(gradle.contains("abiFilters.addAll(listOf(\"arm64-v8a\", \"x86_64\"))"))
    }

    // ---- compact header --------------------------------------------------------------------------------------------

    @Test fun headerKeepsOnlyTheProductNameAndTheOpenAction() {
        val h = res("layout/view_header.xml")
        assertEquals("one text label and one action", 1, Regex("<TextView").findAll(h).count())
        assertEquals(1, Regex("<com.google.android.material.button.MaterialButton").findAll(h).count())
        assertTrue(h.contains("@+id/openCifButton"))
        assertTrue("name is a heading for screen readers", h.contains("android:accessibilityHeading=\"true\""))
        assertTrue("action keeps its spoken description", h.contains("android:contentDescription=\"@string/open_cif_description\""))
        assertTrue(h.contains("android:minHeight=\"48dp\""))
        assertFalse(Regex("android:minHeight=\"(5[6-9]|[6-9]\\d)dp\"").containsMatchIn(h))
        // No verbose chrome: file names, candidate names, counts.
        for (word in listOf("titleView", "summary", "atoms", "bonds", "Reveal", "candidate", "preview", ".cif")) assertFalse(word, h.contains(word, ignoreCase = true))
    }

    @Test fun nothingVerboseIsPersistentAboveOrBesideTheViewer() {
        val v = res("layout/view_viewport.xml")
        val canvasStart = v.indexOf("@+id/atomView")
        // Everything before the viewer is only the explanatory comment: no TextView sits above it.
        assertFalse(v.substring(0, canvasStart).contains("<TextView"))
        val activity = src("MainActivity.kt")
        assertFalse("no visible title is composed any more", activity.contains("joinToString(\" · \")"))
        // Both orientations use the same compact header include.
        assertTrue(res("layout/activity_main.xml").contains("@layout/view_header"))
        assertTrue(res("layout-land/activity_main.xml").contains("@layout/view_header"))
        // The navigation and every control stay discoverable.
        for (id in listOf("layerDisplayButton", "layerOperateButton", "layerAnalysisButton")) assertTrue(id, res("layout/view_nav.xml").contains("@+id/$id"))
        for (id in listOf("resetViewButton", "fitViewButton", "axesToggleButton", "unitCellModeButton", "asLoadedModeButton")) {
            assertTrue(id, res("layout/view_controls.xml").contains("@+id/$id"))
        }
    }

    // ---- palette ---------------------------------------------------------------------------------------------------

    @Test fun shellColoursAreCoolGrayBlueWithDarkNavyInkAndNoGreen() {
        val shell = listOf(
            "mv_ink", "mv_muted", "mv_line", "mv_control_stroke", "mv_soft", "mv_panel", "mv_accent", "mv_accent_strong",
            "mv_accent_soft", "mv_disabled_bg", "mv_disabled_fg",
        )
        for (name in shell) {
            val c = color(name)
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            assertTrue("$name is blue-leaning", b >= r && b >= g)
            assertFalse("$name is not green", g > r && g > b)
        }
        val ink = color("mv_ink")
        assertTrue("ink is dark navy", luminance(ink) < 0.03 && (ink and 0xFF) > (ink shr 16 and 0xFF))
        assertTrue("slate background is light and muted", luminance(color("mv_soft")) > 0.7)
        assertTrue("accent is brighter than the ink and lighter than the strong blue", luminance(color("mv_accent")) > luminance(color("mv_accent_strong")))
        // The old teal / green accent is gone from every shell resource.
        val all = File("src/main/res").walkTopDown().filter { it.isFile && it.extension == "xml" }.joinToString("\n") { it.readText() }
        assertFalse(all.contains("0F766E", ignoreCase = true))
        assertFalse(all.contains("E7F4F1", ignoreCase = true))
    }

    @Test fun textAndControlsMeetWcagContrastOnTheSlateShell() {
        val soft = color("mv_soft"); val panel = color("mv_panel"); val accent = color("mv_accent")
        assertTrue("ink on slate", contrast(color("mv_ink"), soft) >= 7.0)
        assertTrue("ink on raised surface", contrast(color("mv_ink"), panel) >= 7.0)
        assertTrue("muted text on slate", contrast(color("mv_muted"), soft) >= 4.5)
        assertTrue("muted text on raised surface", contrast(color("mv_muted"), panel) >= 4.5)
        assertTrue("error text on slate", contrast(color("mv_error"), soft) >= 4.5)
        assertTrue("ink on the filled accent button", contrast(color("mv_ink"), accent) >= 4.5)
        assertTrue("ink on the selected chip", contrast(color("mv_ink"), color("mv_accent_soft")) >= 4.5)
        assertTrue("outlined button text / stroke on slate", contrast(color("mv_accent_strong"), soft) >= 4.5)
        assertTrue("progress indicator on the white canvas", contrast(color("mv_accent_strong"), 0xFFFFFF) >= 4.5)
        assertTrue("control boundary on slate (non-text)", contrast(color("mv_control_stroke"), soft) >= 3.0)
        assertTrue("selected chip boundary on slate (non-text)", contrast(color("mv_accent_strong"), soft) >= 3.0)
        assertTrue("filled accent is distinguishable from the slate (non-text)", contrast(accent, soft) >= 1.5)
    }

    @Test fun controlStatesUseTheNewTokens() {
        assertTrue(res("color/mv_button_bg.xml").contains("@color/mv_accent\""))
        assertTrue(res("color/mv_button_text.xml").contains("@color/mv_ink"))
        assertFalse("no white-on-light-blue button text", res("color/mv_button_text.xml").contains("@android:color/white"))
        assertTrue(res("color/mv_outline_text.xml").contains("@color/mv_accent_strong"))
        assertTrue(res("color/mv_outline_stroke.xml").contains("@color/mv_accent_strong"))
        assertTrue(res("color/mv_chip_stroke.xml").contains("@color/mv_accent_strong"))
        assertTrue(res("color/mv_chip_stroke.xml").contains("@color/mv_control_stroke"))
        assertTrue(res("color/mv_chip_bg.xml").contains("@color/mv_accent_soft"))
        val themes = res("values/themes.xml")
        assertTrue(themes.contains("<item name=\"colorPrimary\">@color/mv_accent_strong</item>"))
        assertTrue(themes.contains("<item name=\"android:colorBackground\">@color/mv_soft</item>"))
        assertTrue("theme name is internal and unchanged", themes.contains("name=\"Theme.MatterVisAndroid\""))
        assertTrue("shell surfaces are slate", res("layout/activity_main.xml").contains("android:background=\"@color/mv_soft\""))
        assertTrue(res("layout/view_header.xml").contains("android:background=\"@color/mv_soft\""))
        assertTrue("the structure canvas stays white", res("layout/view_viewport.xml").contains("android:background=\"@android:color/white\""))
    }

    @Test fun elementColoursAreNotRecolouredByTheShellPalette() {
        val style = src("ElementStyle.kt")
        assertFalse("ElementStyle does not depend on shell resources", style.contains("R.color") || style.contains("mv_"))
        assertEquals(0x5E5E5E, ElementStyle.styleFor("C").color and 0xFFFFFF)
        assertEquals(0xB85060, ElementStyle.styleFor("O").color and 0xFFFFFF)
        assertEquals(0xDDDDDD, ElementStyle.styleFor("H").color and 0xFFFFFF)
        assertEquals(0x2C61AF, ElementStyle.styleFor("N").color and 0xFFFFFF)
        assertNull(Regex("R\\.color").find(src("SceneModel.kt")))
    }
}
