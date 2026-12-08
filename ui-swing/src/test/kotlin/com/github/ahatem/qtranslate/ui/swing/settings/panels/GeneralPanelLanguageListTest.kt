package com.github.ahatem.qtranslate.ui.swing.settings.panels

import com.github.ahatem.qtranslate.api.language.LanguageCode
import com.github.ahatem.qtranslate.core.settings.data.Configuration
import com.github.ahatem.qtranslate.ui.swing.testing.onEdt
import kotlinx.coroutines.runBlocking
import java.io.File
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GeneralPanelLanguageListTest {
    private val fixture = SettingsPanelFixture()

    @AfterTest
    fun tearDown() = fixture.close()

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out waiting for $what" }
            Thread.sleep(20)
        }
    }

    private fun writeLanguage(code: String, name: String, nativeName: String) {
        File(fixture.localizer.languagesDirectory, "$code.toml").also { it.parentFile.mkdirs() }.writeText(
            "[meta]\nname = \"$name\"\nnative_name = \"$nativeName\"\nlocale = \"$code\"\ntranslators = []\nrtl = false\n",
        )
    }

    private fun languageCombo(panel: GeneralPanel): JComboBox<*> =
        descendants(panel).filterIsInstance<JComboBox<*>>().first { combo ->
            (0 until combo.itemCount).any { combo.getItemAt(it).toString().startsWith("Bengali") }
        }

    @Test
    fun `a language whose own name matches its English name is listed once, and Bengali draws`() {
        writeLanguage("en-XX", "Testish", "Testish")
        writeLanguage("bn", "Bengali", "বাংলা")
        val store = fixture.store()
        val panel = onEdt { GeneralPanel(store, fixture.localizer, fixture.newScope(), openEditor = {}) }
        waitUntil("the language list") {
            onEdt {
                descendants(panel).filterIsInstance<JComboBox<*>>().any { combo ->
                    (0 until combo.itemCount).any { combo.getItemAt(it).toString().startsWith("Bengali") }
                }
            }
        }
        val combo = onEdt { languageCombo(panel) }
        val names = onEdt { (0 until combo.itemCount).map { combo.getItemAt(it).toString() } }
        assertTrue("Testish" in names, "listed once: $names")
        assertFalse(names.any { it.startsWith("Testish (") }, "no repeated name: $names")

        val bengali = names.indexOfFirst { it.startsWith("Bengali") }
        @Suppress("UNCHECKED_CAST")
        val rendered = onEdt {
            (combo as JComboBox<Any?>).renderer.getListCellRendererComponent(
                JList<Any?>(), combo.getItemAt(bengali), bengali, false, false
            ) as JLabel
        }
        val family = Regex("face='([^']+)'").find(rendered.text)?.groupValues?.get(1)
        assertTrue(family != null, "the Bengali part gets its own face: ${rendered.text}")
        assertEquals(-1, java.awt.Font(family, java.awt.Font.PLAIN, 12).canDisplayUpTo("বাংলা"), "$family draws Bengali")
        assertTrue(rendered.text.contains("Bengali ("), "the English name stays in the interface font")
    }

    @Test
    fun `choosing a language other than the running one says a restart is needed`() {
        val localizer = fixture.localizer
        runBlocking { localizer.loadLanguage(LanguageCode.ENGLISH) }
        val running = localizer.launchLanguage!!.tag
        val store = fixture.store(Configuration.DEFAULT.copy(interfaceLanguage = running))
        val panel = onEdt { GeneralPanel(store, localizer, fixture.newScope(), openEditor = {}) }
        assertTrue(localizer.getString("settings_appearance.language_restart").startsWith("Restart QTranslate"))
        val hint = onEdt {
            descendants(panel).filterIsInstance<JLabel>().single { it.text.orEmpty().contains("Restart QTranslate") }
        }

        onEdt { panel.render(store.state.value) }
        assertFalse(onEdt { hint.parent.isVisible }, "same language as at launch")

        val other = fixture.store(Configuration.DEFAULT.copy(interfaceLanguage = "fr"))
        onEdt { panel.render(other.state.value) }
        assertTrue(onEdt { hint.parent.isVisible }, "another language needs a restart")
    }
}
