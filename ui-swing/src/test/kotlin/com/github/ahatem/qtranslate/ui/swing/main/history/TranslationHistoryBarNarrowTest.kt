package com.github.ahatem.qtranslate.ui.swing.main.history

import com.github.ahatem.qtranslate.ui.swing.shared.icon.IconManager
import java.awt.Container
import javax.swing.JLabel
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertTrue

class TranslationHistoryBarNarrowTest {

    private fun blindIconManager(): IconManager {
        val theUnsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
            .apply { isAccessible = true }.get(null)
        val allocate = theUnsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        return IconManager(allocate.invoke(theUnsafe, com.github.ahatem.qtranslate.core.plugin.PluginManager::class.java) as com.github.ahatem.qtranslate.core.plugin.PluginManager)
    }

    private fun layoutTree(root: Container) {
        root.doLayout()
        root.components.forEach { if (it is Container) layoutTree(it) }
    }

    @Test
    fun `in a narrow window the status sentence ends before the OCR button`() {
        SwingUtilities.invokeAndWait {
            val bar = TranslationHistoryBar(blindIconManager(), {}, {}, {}, {}, {})
            val labels = OcrSplitLabels("Default", "Choose action", "Translate", "Capture and translate", "Text", "Image",
                "Workspace", "Open workspace", "Open image", "Paste image", "Settings")
            bar.render(
                TranslationHistoryBarState(
                    statusText = "Using Google Translate: Auto-Detect → English",
                    canGoBackward = false, canGoForward = false, isLoading = false,
                    strings = TranslationHistoryBarStrings("Back", "Forward", labels, "Document"),
                )
            )
            val status = generateSequence(listOf<java.awt.Component>(bar)) { level ->
                level.filterIsInstance<Container>().flatMap { it.components.toList() }.takeIf { it.isNotEmpty() }
            }.flatten().filterIsInstance<JLabel>().first { it.text.startsWith("Using") }
            val ocr = generateSequence(listOf<java.awt.Component>(bar)) { level ->
                level.filterIsInstance<Container>().flatMap { it.components.toList() }.takeIf { it.isNotEmpty() }
            }.flatten().filterIsInstance<OcrSplitButton>().first()

            val tooNarrow = bar.preferredSize.width - 60
            bar.setSize(tooNarrow, bar.preferredSize.height)
            layoutTree(bar)

            val statusEnd = SwingUtilities.convertPoint(status, status.width, 0, bar).x
            val ocrStart = SwingUtilities.convertPoint(ocr, 0, 0, bar).x
            assertTrue(statusEnd <= ocrStart, "status ends at $statusEnd, OCR starts at $ocrStart")
            assertTrue(status.toolTipText == status.text, "the full sentence stays in the tooltip")
        }
    }
}
