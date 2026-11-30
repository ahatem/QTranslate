package com.github.ahatem.qtranslate.ui.swing.main.history

import com.github.ahatem.qtranslate.core.ocr.OcrWorkflowCommand
import com.github.ahatem.qtranslate.core.settings.data.Density
import com.github.ahatem.qtranslate.ui.swing.main.layout.ChromeButtons
import com.github.ahatem.qtranslate.ui.swing.main.layout.DensityAware
import com.github.ahatem.qtranslate.ui.swing.ocr.OcrWorkspaceStart
import com.github.ahatem.qtranslate.ui.swing.shared.icon.IconManager
import com.github.ahatem.qtranslate.ui.swing.shared.util.createButtonWithIcon
import com.github.ahatem.qtranslate.ui.swing.shared.widgets.Renderable
import java.awt.BorderLayout
import java.awt.ComponentOrientation
import com.formdev.flatlaf.util.UIScale
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import com.github.ahatem.qtranslate.ui.swing.shared.icon.Icons

class TranslationHistoryBar(
    private val iconManager: IconManager,
    private val onBackward: () -> Unit,
    private val onForward: () -> Unit,
    private val onImageTranslate: (OcrWorkflowCommand) -> Unit,
    private val onOcrSettings: () -> Unit,
    private val onDocumentTranslate: () -> Unit,
    private val onOpenOcrWorkspace: (OcrWorkspaceStart) -> Unit = {},
) : JPanel(BorderLayout()), Renderable<TranslationHistoryBarState>, DensityAware {

    private val backwardButton = createButtonWithIcon(iconManager, Icons.NAV_BACK, 16)
    private val forwardButton = createButtonWithIcon(iconManager, Icons.NAV_FORWARD, 16)
    private val imageTranslateButton = OcrSplitButton(onImageTranslate, onOcrSettings, onOpenOcrWorkspace)
    private val documentTranslateButton = createButtonWithIcon(iconManager, Icons.DOCUMENT, 16)

    private val statusLabel = JLabel().apply {
        border = BorderFactory.createEmptyBorder(0, 8, 0, 8)
    }

    // Box layouts rather than flow layouts: a flow layout pads both ends of its row, which stood
    // the first and last button a pixel inside the edge the panes below share.
    private val leftGroup = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.LINE_AXIS)
        isOpaque = false
        add(backwardButton)
        add(Box.createHorizontalStrut(UIScale.scale(BUTTON_GAP)))
        add(forwardButton)
        add(Box.createHorizontalStrut(UIScale.scale(BUTTON_GAP)))
        add(statusLabel)
    }

    private val rightGroup = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.LINE_AXIS)
        isOpaque = false
        add(imageTranslateButton)
        add(Box.createHorizontalStrut(UIScale.scale(BUTTON_GAP)))
        add(documentTranslateButton)
    }

    override var density: Density = Density.COMFORTABLE
        set(value) {
            field = value
            listOf(backwardButton, forwardButton, documentTranslateButton).forEach {
                ChromeButtons.apply(it, value, ChromeButtons.Role.ICON)
            }
            imageTranslateButton.density = value
            revalidate()
            repaint()
        }

    init {
        backwardButton.addActionListener { onBackward() }
        forwardButton.addActionListener { onForward() }
        documentTranslateButton.addActionListener { onDocumentTranslate() }

        add(leftGroup, BorderLayout.LINE_START)
        add(rightGroup, BorderLayout.LINE_END)
    }

    override fun applyComponentOrientation(orientation: ComponentOrientation) {
        super.applyComponentOrientation(orientation)
        leftGroup.applyComponentOrientation(orientation)
        rightGroup.applyComponentOrientation(orientation)
        leftGroup.revalidate()
        rightGroup.revalidate()

        val isRtl = orientation == java.awt.ComponentOrientation.RIGHT_TO_LEFT
        backwardButton.icon = iconManager.getIcon(
            if (isRtl) Icons.NAV_FORWARD else Icons.NAV_BACK,
            16, 16
        )
        forwardButton.icon = iconManager.getIcon(
            if (isRtl) Icons.NAV_BACK else Icons.NAV_FORWARD,
            16, 16
        )
    }

    private companion object {
        /** The space between two buttons of a group. */
        const val BUTTON_GAP = 2
    }

    override fun render(state: TranslationHistoryBarState) {
        statusLabel.text = state.statusText
        renderControls(state)
    }

    /**
     * Hides only the redundant status sentence, keeping Back, Forward, image and
     * document controls untouched. Used by the Comparison layout, where the
     * language selectors and the primary provider header already show the same
     * information.
     */
    fun setStatusVisible(visible: Boolean) {
        if (statusLabel.isVisible != visible) {
            statusLabel.isVisible = visible
            revalidate()
            repaint()
        }
    }

    private fun renderControls(state: TranslationHistoryBarState) {
        backwardButton.isEnabled = !state.isLoading && state.canGoBackward
        forwardButton.isEnabled = !state.isLoading && state.canGoForward
        imageTranslateButton.render(state.strings.ocr, !state.isLoading)
        documentTranslateButton.isEnabled = !state.isLoading

        backwardButton.toolTipText = state.strings.backwardTooltip
        forwardButton.toolTipText = state.strings.forwardTooltip
        documentTranslateButton.toolTipText = state.strings.documentTranslateTooltip
    }
}
