package com.github.ahatem.qtranslate.ui.swing.snippingtool

import com.github.ahatem.qtranslate.core.localization.LocalizationManager
import com.github.ahatem.qtranslate.core.main.mvi.MainIntent
import com.github.ahatem.qtranslate.core.main.mvi.MainStore
import com.github.ahatem.qtranslate.core.ocr.OcrWorkflowCommand
import com.github.ahatem.qtranslate.core.ocr.ResolvedOcrWorkflow
import com.github.ahatem.qtranslate.core.ocr.resolveOcrWorkflow
import com.github.ahatem.qtranslate.core.settings.data.HotkeyAction
import com.github.ahatem.qtranslate.core.settings.data.HotkeyBinding
import com.github.ahatem.qtranslate.core.settings.data.OcrPostSelectionAction
import com.github.ahatem.qtranslate.core.settings.mvi.SettingsStore
import com.github.ahatem.qtranslate.ui.swing.shared.util.connectedUsableScreenBounds
import com.github.ahatem.qtranslate.ui.swing.shared.util.formatChord
import com.github.ahatem.qtranslate.ui.swing.shared.util.getVirtualScreenBounds
import com.github.ahatem.qtranslate.ui.swing.shared.util.toImageData
import java.awt.*
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.*
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * The screen-capture overlay.
 *
 * One dialog serves every OCR entry workflow. [command] decides what happens after the first
 * valid selection; the toolbar remains the same and every toolbar action shares the same core
 * workflow intent. Local shortcuts are installed only on this root pane and use the CAPTURE
 * scope, so they cannot collide with the main window or global registry.
 */
class SnippingToolDialog(
    private val owner: Frame,
    private val mainStore: MainStore,
    private val settingsStore: SettingsStore,
    private val localizer: LocalizationManager,
    command: OcrWorkflowCommand = OcrWorkflowCommand.DEFAULT,
    /**
     * Called when the dialog closes without starting a workflow — a genuine
     * cancel/dismiss. Used by the host to restore the window state it hid for
     * the capture. Once a workflow starts (or the image is handed to the
     * workspace), the workflow's own output owns the window state and this is
     * not called.
     */
    private val onDismissedWithoutWorkspace: () -> Unit = {},
    /**
     * Optional direct image receiver used by the Workspace's own Capture button. It bypasses the
     * main OCR workflow so a recognition failure in the ordinary path cannot leave the workspace
     * hidden. Normal OCR entry points leave this null.
     */
    private val onCapturedImage: ((BufferedImage) -> Unit)? = null,
    /**
     * Called after a Translate or Copy Text workflow has been dispatched, with the selection in
     * screen coordinates, so the host can show progress beside it while the text is recognized.
     */
    private val onRecognitionStarted: ((Rectangle) -> Unit)? = null,
) : JDialog(owner, "", true) {

    private val definition = settingsStore.state.value.originalConfiguration
    private val resolved: ResolvedOcrWorkflow = resolveOcrWorkflow(command, definition.ocr)
    private val usableDisplays: List<Rectangle> = connectedUsableScreenBounds()
    private val panel: ScreenCapturePanel
    private val controller: ScreenCaptureController

    /** True once a workflow has started; the dismiss restore must then stay out of the way. */
    private var workflowStarted = false

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        isUndecorated = true
        bounds = getVirtualScreenBounds()

        val robot = Robot()
        val screenshot = robot.createScreenCapture(bounds)
        val displayCaptures = captureScaledDisplays(robot, bounds.location)
        val initialState = ScreenCaptureState(screenshot = screenshot)

        controller = ScreenCaptureController(
            currentState = initialState,
            onStateChanged = { newState ->
                val buttonsPosition = if (newState.selection != null) {
                    panel.calculateButtonsPosition(
                        selection = newState.selection,
                        displays = usableDisplays,
                        virtualOrigin = bounds.location,
                    )
                } else null
                val stateWithButtons = newState.copy(buttonsPosition = buttonsPosition)
                panel.render(stateWithButtons)
                controller.updateState(stateWithButtons)
            },
            selectionBounds = { Dimension(bounds.width, bounds.height) },
            onSelectionCommitted = ::onSelectionCommitted,
        )

        val labels = ScreenCapturePanel.ButtonLabels(
            translate = localizer.getString("screen_capture.translate"),
            copyText = localizer.getString("screen_capture.copy_text"),
            workspace = localizer.getString("screen_capture.workspace"),
            copyImage = localizer.getString("screen_capture.copy_image"),
            saveImage = localizer.getString("screen_capture.save_image"),
            recrop = localizer.getString("screen_capture.recrop"),
            cancel = localizer.getString("screen_capture.cancel"),
            moreActions = localizer.getString("screen_capture.more_actions"),
        )
        val shortcuts = installableCaptureShortcuts(definition.effectiveHotkeys)
            .associate { (binding, _) -> binding.action to binding }
        val tooltips = ScreenCapturePanel.ButtonTooltips(
            translate = withShortcut(localizer.getString("screen_capture.translate_tooltip"), shortcuts[HotkeyAction.OCR_ACTION_TRANSLATE]),
            copyText = withShortcut(localizer.getString("screen_capture.copy_text_tooltip"), shortcuts[HotkeyAction.OCR_ACTION_COPY_TEXT]),
            workspace = localizer.getString("screen_capture.workspace_tooltip"),
            copyImage = withShortcut(localizer.getString("screen_capture.copy_image_tooltip"), shortcuts[HotkeyAction.OCR_ACTION_COPY_IMAGE]),
            saveImage = withShortcut(localizer.getString("screen_capture.save_image_tooltip"), shortcuts[HotkeyAction.OCR_ACTION_SAVE_IMAGE]),
            recrop = withShortcut(localizer.getString("screen_capture.recrop_tooltip"), shortcuts[HotkeyAction.OCR_ACTION_RECROP]),
            cancel = withShortcut(localizer.getString("screen_capture.cancel_tooltip"), shortcuts[HotkeyAction.OCR_ACTION_CANCEL]),
        )

        panel = ScreenCapturePanel(
            onTranslate = { capturedImage -> performWorkflow(OcrPostSelectionAction.TRANSLATE, capturedImage) },
            onCopyText = { capturedImage -> performWorkflow(OcrPostSelectionAction.COPY_TEXT, capturedImage) },
            onCopyImage = { capturedImage -> performWorkflow(OcrPostSelectionAction.COPY_IMAGE, capturedImage) },
            onSaveImage = { capturedImage ->
                if (saveImageToFile(capturedImage)) dispose()
            },
            onRecrop = { controller.resetToIdle() },
            onCancel = { dispose() },
            onWorkspace = { capturedImage -> performWorkflow(OcrPostSelectionAction.OPEN_WORKSPACE, capturedImage) },
            buttonLabels = labels,
            buttonTooltips = tooltips,
        )

        panel.attachController(controller)
        panel.displayCaptures = displayCaptures
        panel.hint = localizer.getString(
            if (resolved.action == OcrPostSelectionAction.SHOW_ACTIONS) "screen_capture.hint"
            else "screen_capture.hint_shift"
        )
        panel.hintArea = pointerDisplay()
        panel.setBounds(0, 0, bounds.width, bounds.height)
        contentPane.add(panel, BorderLayout.CENTER)

        // The Translate button is presented as the primary action, so Enter
        // activates it. Swing's default-button mechanism keeps Space on a
        // focused secondary button and the existing Escape binding untouched, and
        // only fires while the button is enabled (a selection exists).
        rootPane.defaultButton = panel.translateButton

        setupListeners()
        installSelectionKeys()
        installCaptureShortcuts()
        panel.render(initialState)
        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent?) {
                // windowClosed fires for every close, including after a workflow
                // started; only a genuine dismiss hands the windows back.
                if (!workflowStarted) onDismissedWithoutWorkspace()
            }
        })

        isVisible = true
    }

    /**
     * Shift is the documented one-gesture override back to the toolbar. It is checked only for
     * the selection that starts in IDLE, so adjusting an existing selection still behaves as a
     * normal move/resize.
     */
    private fun onSelectionCommitted(shiftDown: Boolean) {
        val action = resolved.action
        if (action == OcrPostSelectionAction.SHOW_ACTIONS) return
        if (shiftDown) return // The controller has already made the toolbar visible.
        val image = panel.getSelectedImage() ?: return
        performWorkflow(action, image)
    }

    private fun performWorkflow(action: OcrPostSelectionAction, image: BufferedImage) {
        if (action == OcrPostSelectionAction.SHOW_ACTIONS) return
        // From here the workflow owns the window state; a dismissed restore must
        // not run against it when the dialog closes.
        workflowStarted = true
        if (action == OcrPostSelectionAction.OPEN_WORKSPACE && onCapturedImage != null) {
            onCapturedImage.invoke(image)
            dispose()
            return
        }
        val imageData = image.toImageData("png")
        val selectionOnScreen = panel.currentStatePublic?.selection
            ?.let { Rectangle(it).apply { translate(bounds.x, bounds.y) } }
        mainStore.dispatch(
            MainIntent.OcrWorkflowImage(
                image = imageData,
                action = action,
                destinationOverride = resolved.destinationOverride,
            )
        )
        dispose()
        if (selectionOnScreen != null &&
            (action == OcrPostSelectionAction.TRANSLATE || action == OcrPostSelectionAction.COPY_TEXT)
        ) {
            onRecognitionStarted?.invoke(selectionOnScreen)
        }
    }

    private fun saveImageToFile(image: BufferedImage): Boolean {
        val chooser = JFileChooser().apply {
            dialogTitle = localizer.getString("screen_capture.save_image_title")
            fileFilter = FileNameExtensionFilter(
                localizer.getString("screen_capture.save_image_filter"),
                "png",
            )
            selectedFile = File("screenshot.png")
        }
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return false
        var file = chooser.selectedFile
        if (!file.name.endsWith(".png", ignoreCase = true)) {
            file = File("${file.absolutePath}.png")
        }
        return runCatching { ImageIO.write(image, "PNG", file) }.getOrDefault(false)
    }

    private fun setupListeners() {
        // Esc and Cancel are the only ways out. A press outside the selection draws a new one
        // (see ScreenCaptureController) rather than closing and losing the capture.
        rootPane.registerKeyboardAction(
            { dispose() },
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW
        )
    }

    /** The panel-local bounds of the display under the pointer, where the hint is centred. */
    private fun pointerDisplay(): Rectangle? {
        val pointer = runCatching { MouseInfo.getPointerInfo()?.location }.getOrNull()
        val display = usableDisplays.firstOrNull { pointer != null && it.contains(pointer) }
            ?: usableDisplays.firstOrNull()
            ?: return null
        return Rectangle(display).apply { translate(-bounds.x, -bounds.y) }
    }

    /**
     * Keyboard adjustment of a finished selection: arrows move it by one pixel (ten with Shift),
     * Ctrl+arrows resize it, and Ctrl+C copies its text. Installed before the user's capture
     * shortcuts so a binding the user chose for one of these keys still wins.
     */
    private fun installSelectionKeys() {
        val shift = java.awt.event.InputEvent.SHIFT_DOWN_MASK
        val ctrl = java.awt.event.InputEvent.CTRL_DOWN_MASK
        val directions = listOf(
            KeyEvent.VK_LEFT to Point(-1, 0),
            KeyEvent.VK_RIGHT to Point(1, 0),
            KeyEvent.VK_UP to Point(0, -1),
            KeyEvent.VK_DOWN to Point(0, 1),
        )
        directions.forEach { (key, d) ->
            bindKey(KeyStroke.getKeyStroke(key, 0), "ocrCapture_move_$key") { controller.nudge(d.x, d.y) }
            bindKey(KeyStroke.getKeyStroke(key, shift), "ocrCapture_moveFast_$key") {
                controller.nudge(d.x * FAST_STEP, d.y * FAST_STEP)
            }
            bindKey(KeyStroke.getKeyStroke(key, ctrl), "ocrCapture_resize_$key") { controller.resizeBy(d.x, d.y) }
            bindKey(KeyStroke.getKeyStroke(key, ctrl or shift), "ocrCapture_resizeFast_$key") {
                controller.resizeBy(d.x * FAST_STEP, d.y * FAST_STEP)
            }
        }
        bindKey(KeyStroke.getKeyStroke(KeyEvent.VK_C, ctrl), "ocrCapture_copyText") {
            panel.trigger(CaptureToolbarAction.COPY_TEXT)
        }
    }

    private fun bindKey(stroke: KeyStroke, key: String, action: () -> Unit) {
        rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(stroke, key)
        rootPane.actionMap.put(key, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = action()
        })
    }

    /**
     * Installs only CAPTURE-scope bindings, and only while this dialog is the focused window.
     * Enter and Escape stay reserved for the primary action and cancellation; binding either
     * would make the documented keyboard contract unpredictable.
     */
    private fun installCaptureShortcuts() {
        installableCaptureShortcuts(definition.effectiveHotkeys).forEach { (binding, toolbarAction) ->
            val stroke = binding.toKeyStroke() ?: return@forEach
            val key = "ocrCapture_${binding.action.name}"
            rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(stroke, key)
            rootPane.actionMap.put(
                key,
                object : AbstractAction() {
                    override fun actionPerformed(e: ActionEvent?) = panel.trigger(toolbarAction)
                }
            )
        }
    }

    private companion object {
        const val FAST_STEP = 10
    }

    private fun withShortcut(base: String, binding: HotkeyBinding?): String {
        if (binding == null || !binding.hasBinding) return base
        val display = formatShortcut(binding)
        return if (display.isBlank()) base else "$base ($display)"
    }

    private fun formatShortcut(binding: HotkeyBinding): String = formatChord(binding.keyCode, binding.modifiers)

}
