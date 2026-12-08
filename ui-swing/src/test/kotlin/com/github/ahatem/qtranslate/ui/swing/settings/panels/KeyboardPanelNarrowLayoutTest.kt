package com.github.ahatem.qtranslate.ui.swing.settings.panels

import com.github.ahatem.qtranslate.ui.swing.testing.onEdt
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import javax.swing.AbstractButton
import javax.swing.JComboBox
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.SwingUtilities
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The hotkeys page in a settings area narrower than its rows would like.
 *
 * The page is mounted the way the settings dialog mounts it, in a scroll pane with no horizontal
 * bar. It used to be laid out at its own preferred width there and cut off at the trailing edge,
 * which hid the end of the reset button and the preset picker.
 */
class KeyboardPanelNarrowLayoutTest {
    private val fixture = SettingsPanelFixture()

    @AfterTest
    fun tearDown() = fixture.close()

    private fun descendants(root: Container): List<Component> =
        root.components.flatMap { listOf(it) + if (it is Container) descendants(it) else emptyList() }

    private fun mounted(width: Int): Pair<JScrollPane, KeyboardPanel> {
        val settings = fixture.store()
        val panel = onEdt { KeyboardPanel(settings, fixture.localizer) }
        onEdt { panel.render(settings.state.value) }
        val scroll = onEdt {
            JScrollPane(panel).apply {
                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
                verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
                size = Dimension(width, 700)
            }
        }
        // Without a native peer `validate()` does nothing, so the tree is laid out by hand. The
        // toolbar learns its width in the first pass and reports its real height in the second.
        repeat(2) {
            onEdt {
                invalidateTree(scroll)
                layoutTree(scroll)
            }
        }
        return scroll to panel
    }

    @Test
    fun `a narrow settings area shows every control of the page whole`() {
        val (scroll, panel) = mounted(width = 540)
        onEdt {
            val viewport = scroll.viewport
            assertEquals(viewport.width, panel.width, "the page takes the width it is shown in")

            val list = descendants(panel).filterIsInstance<JScrollPane>().single()
            val listContents = descendants(list).toSet()
            val controls = descendants(panel)
                .filter { it.isShowingIn(panel) && it !in listContents }
                .filter { it is AbstractButton || it is JComboBox<*> }
            assertTrue(controls.isNotEmpty())
            controls.forEach { control ->
                val bounds = SwingUtilities.convertRectangle(control.parent, control.bounds, viewport)
                assertTrue(
                    bounds.x >= 0 && bounds.x + bounds.width <= viewport.width,
                    "${control.javaClass.simpleName} '${(control as? AbstractButton)?.text}' at $bounds " +
                        "leaves the ${viewport.width}px settings area",
                )
                assertTrue(control.width >= control.preferredSize.width || control is JComboBox<*>,
                    "${(control as? AbstractButton)?.text} is narrower than its text: ${control.width} < ${control.preferredSize.width} (min ${control.minimumSize.width})")
            }

            assertTrue(list.height >= list.preferredSize.height, "the command list keeps its height")
        }
    }

    @Test
    fun `the filter and the actions share a line when there is room`() {
        val (_, panel) = mounted(width = 1100)
        onEdt {
            val reset = descendants(panel).filterIsInstance<AbstractButton>()
                .single { it.text == fixture.localizer.getString("settings_hotkeys.reset_button") }
            val toolbar = reset.parent.parent as JPanel
            val (filters, actions) = toolbar.components.toList()
            assertEquals(filters.y, actions.y, "one line")
        }
    }

    private fun invalidateTree(root: Container) {
        root.invalidate()
        root.components.forEach { if (it is Container) invalidateTree(it) else it.invalidate() }
    }

    private fun layoutTree(root: Container) {
        root.doLayout()
        root.components.forEach { if (it is Container) layoutTree(it) }
    }

    private fun Component.isShowingIn(root: Component): Boolean {
        var c: Component? = this
        while (c != null && c !== root) {
            if (!c.isVisible) return false
            c = c.parent
        }
        return c === root
    }
}
