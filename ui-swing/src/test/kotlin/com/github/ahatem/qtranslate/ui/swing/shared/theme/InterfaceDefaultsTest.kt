package com.github.ahatem.qtranslate.ui.swing.shared.theme

import com.github.ahatem.qtranslate.core.settings.data.Configuration
import com.github.ahatem.qtranslate.core.settings.data.FontConfig
import java.awt.Font
import javax.swing.UIManager
import kotlin.test.Test
import kotlin.test.assertEquals

/** Startup and later theme changes share [installInterfaceDefaults], so they cannot drift apart. */
class InterfaceDefaultsTest {

    private inline fun withRestoredDefaults(block: () -> Unit) {
        val font = UIManager.get("defaultFont")
        val unified = UIManager.get("TitlePane.unifiedBackground")
        try {
            block()
        } finally {
            UIManager.put("defaultFont", font)
            UIManager.put("TitlePane.unifiedBackground", unified)
        }
    }

    @Test
    fun `installs the zoomed interface font and the title bar style`() = withRestoredDefaults {
        for (unified in listOf(true, false)) {
            installInterfaceDefaults(
                Configuration.DEFAULT.copy(
                    uiFontConfig = FontConfig(name = "Dialog", size = 12),
                    uiScale = 150,
                    useUnifiedTitleBar = unified,
                )
            )
            val font = UIManager.get("defaultFont") as Font
            assertEquals(18, font.size, "the user's zoom is applied to the configured size")
            assertEquals(Font.PLAIN, font.style)
            assertEquals(unified, UIManager.get("TitlePane.unifiedBackground"))
        }
    }
}
