package dev.jssoriao.worshiphub.app
import dev.jssoriao.worshiphub.app.audio.ControllerPolicy
import dev.jssoriao.worshiphub.app.screens.SignOutText
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
/** The app's own manifest: what is exported, backup, cleartext, and the zip-only filters. The built release APK is checked on top (see progress). */
class ManifestTest {
    private val root: Element = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
        .parse(File(System.getProperty("manifest") ?: "src/main/AndroidManifest.xml")).documentElement
    private val ns = "http://schemas.android.com/apk/res/android"
    private val app get() = root.getElementsByTagName("application").item(0) as Element
    private fun all(tag: String) = (0 until root.getElementsByTagName(tag).length).map { root.getElementsByTagName(tag).item(it) as Element }

    @Test fun onlyTheLauncherAndTheMediaServiceAreExported() {
        val components = all("activity") + all("service") + all("receiver") + all("provider")
        val exported = components.filter { it.getAttributeNS(ns, "exported") == "true" }.map { it.getAttributeNS(ns, "name") }.toSet()
        assertEquals(setOf(".app.MainActivity", ".app.audio.PlaybackService"), exported)
        // every component states it: nothing depends on the intent-filter default
        assertTrue(components.all { it.getAttributeNS(ns, "exported").isNotEmpty() })
    }
    @Test fun turningThePhoneDoesNotRecreateTheActivity() {
        val main = all("activity").first { it.getAttribute("android:name").endsWith("MainActivity") }
        val handled = main.getAttribute("android:configChanges").split('|').toSet()
        assertTrue(handled.toString(), handled.containsAll(listOf("orientation", "screenSize", "smallestScreenSize", "screenLayout")))
    }

    @Test fun noProvider() = assertTrue(all("provider").isEmpty())
    @Test fun noBackupAndNoCleartext() {
        assertEquals("false", app.getAttributeNS(ns, "allowBackup"))
        assertEquals("false", app.getAttributeNS(ns, "fullBackupContent").ifEmpty { "false" })
        assertEquals("false", app.getAttributeNS(ns, "usesCleartextTraffic"))
        assertEquals("@xml/no_backup", app.getAttributeNS(ns, "dataExtractionRules"))
    }
    @Test fun extractionRulesExcludeEverything() {
        val text = File("src/main/res/xml/no_backup.xml").readText()
        for (domain in listOf("root", "file", "database", "sharedpref", "external")) {
            assertEquals("$domain in both", 2, Regex("""<exclude domain="$domain" />""").findAll(text).count())
        }
        assertFalse(text.contains("<include"))
    }
    @Test fun intentFiltersAcceptOnlyZips() {
        val mimes = all("data").map { it.getAttributeNS(ns, "mimeType") }.filter { it.isNotEmpty() }
        assertTrue(mimes.isNotEmpty() && mimes.all { it.contains("zip") })
        // nothing sends church files out
        assertFalse(File("src/main/AndroidManifest.xml").readText().contains("ACTION_SEND_MULTIPLE"))
    }
    @Test fun controllerPolicy() {
        assertTrue(ControllerPolicy.fullAccess(true, "com.other", "dev.own"))
        assertTrue(ControllerPolicy.fullAccess(false, "dev.own", "dev.own"))
        assertFalse(ControllerPolicy.fullAccess(false, "com.other", "dev.own"))
    }
    @Test fun signOutText() {
        assertTrue(SignOutText.message(false).contains("Saved church songs are removed from this phone"))
        assertFalse(SignOutText.message(false).contains("internet"))
        assertTrue(SignOutText.message(true).contains("signing in again needs the internet"))
    }
}
