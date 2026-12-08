package com.github.ahatem.qtranslate.ui.swing.shared.theme

import com.formdev.flatlaf.util.FontUtils
import com.github.ahatem.qtranslate.core.settings.data.Configuration
import com.github.ahatem.qtranslate.ui.swing.shared.util.scaledUiFont
import java.awt.Font
import javax.swing.UIManager

/**
 * Puts the configured interface font, at the user's zoom, and the title-bar style into the
 * Look-and-Feel defaults.
 *
 * Startup and every later theme, font or title-bar change install them the same way. The caller
 * applies the theme first and refreshes the component tree afterwards when one is already showing.
 */
fun installInterfaceDefaults(config: Configuration) {
    val scaledFont = config.scaledUiFont
    UIManager.put("defaultFont", FontUtils.getCompositeFont(scaledFont.name, Font.PLAIN, scaledFont.size))
    UIManager.put("TitlePane.unifiedBackground", config.useUnifiedTitleBar)
}
