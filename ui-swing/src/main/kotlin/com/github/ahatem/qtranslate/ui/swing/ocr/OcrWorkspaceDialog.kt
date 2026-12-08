package com.github.ahatem.qtranslate.ui.swing.ocr

import com.formdev.flatlaf.ui.FlatLineBorder
import com.formdev.flatlaf.util.UIScale
import com.github.ahatem.qtranslate.api.language.LanguageCode
import com.github.ahatem.qtranslate.api.ocr.ImageData
import com.github.ahatem.qtranslate.api.ocr.OCRTextRegion
import com.github.ahatem.qtranslate.core.localization.LocalizationManager
import com.github.ahatem.qtranslate.core.localization.getDisplayName
import com.github.ahatem.qtranslate.core.main.mvi.MainIntent
import com.github.ahatem.qtranslate.core.main.mvi.MainStore
import com.github.ahatem.qtranslate.core.settings.data.TextSource
import com.github.ahatem.qtranslate.core.ocr.OcrExtractionUseCase
import com.github.ahatem.qtranslate.core.ocr.OcrProviderInfo
import com.github.ahatem.qtranslate.core.ocr.OcrServiceCatalog
import com.github.ahatem.qtranslate.core.ocr.workspace.OcrWorkspaceError
import com.github.ahatem.qtranslate.core.ocr.workspace.OcrWorkspaceState
import com.github.ahatem.qtranslate.core.ocr.workspace.OcrWorkspaceStore
import com.github.ahatem.qtranslate.core.ocr.workspace.OcrWorkspaceTranslator
import com.github.ahatem.qtranslate.core.settings.data.Position
import com.github.ahatem.qtranslate.core.settings.data.Size
import com.github.ahatem.qtranslate.core.settings.mvi.SettingsIntent
import com.github.ahatem.qtranslate.core.settings.mvi.SettingsStore
import com.github.ahatem.qtranslate.ui.swing.main.layout.BorderSplitPaneUI
import com.github.ahatem.qtranslate.ui.swing.main.layout.MirroredSplitPane
import com.github.ahatem.qtranslate.ui.swing.main.layout.UISpacing
import com.github.ahatem.qtranslate.ui.swing.shared.icon.IconSet
import com.github.ahatem.qtranslate.ui.swing.shared.icon.Icons
import com.github.ahatem.qtranslate.ui.swing.shared.util.ThemeIcon
import com.github.ahatem.qtranslate.ui.swing.shared.util.DroppedContentClassifier
import com.github.ahatem.qtranslate.ui.swing.shared.util.connectedScreenBounds
import com.github.ahatem.qtranslate.ui.swing.shared.util.clearBorder
import com.github.ahatem.qtranslate.ui.swing.shared.util.copyToClipboard
import com.github.ahatem.qtranslate.ui.swing.shared.util.isPositionReachable
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import java.awt.*
import java.awt.datatransfer.DataFlavor
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.*
import javax.swing.event.CaretEvent
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * The dedicated OCR utility window.
 *
 * It is intentionally compact: image and recognition on the left, editable text and translation
 * on the right. [OcrWorkspaceStore] owns both recognition and translation, so working on a capture
 * never rewrites the main window's input, languages or history. "Open in main window" is the one
 * explicit hand-over to the canonical [MainStore].
 */
class OcrWorkspaceDialog(
    /**
     * Deliberately nullable and normally null: the main frame is hidden/iconified while a
     * capture is in flight, and an owned dialog can be suppressed or pull that owner back.
     * The workspace is an independent utility window; MainAppFrame disposes it explicitly.
     */
    owner: Frame?,
    private val mainStore: MainStore,
    private val settingsStore: SettingsStore,
    private val localizer: LocalizationManager,
    extraction: OcrExtractionUseCase,
    catalog: OcrServiceCatalog,
    private val onCaptureRequested: () -> Unit,
    private val onShowMainWindow: () -> Unit,
    private val onOpenSettings: () -> Unit,
    private val onClosed: () -> Unit = {},
    /** Translates the workspace's text. Null only in harnesses without translation services. */
    translator: OcrWorkspaceTranslator? = null,
) : JDialog(owner, localizer.getString("ocr_workspace.title"), false) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineName("OcrWorkspaceDialog"))
    private val store = OcrWorkspaceStore(
        scope = scope,
        extraction = extraction,
        catalog = catalog,
        configuration = { settingsStore.state.value.workingConfiguration },
        ocrSettings = { settingsStore.state.value.workingConfiguration.ocr },
        translationSource = { mainStore.state.value.sourceLanguage },
        translationTarget = mainStore.state.value.targetLanguage,
        translator = translator ?: OcrWorkspaceTranslator { _, _, _ ->
            com.github.michaelbull.result.Err(
                com.github.ahatem.qtranslate.api.plugin.ServiceError.ConfigurationError("No translator")
            )
        },
    )

    private val imagePanel = OcrImagePanel()
    private val imageScroll = JScrollPane(imagePanel)
    /** "empty" (one drop target) until there is an image, then "work" (image beside text). */
    private val contentCards = JPanel(CardLayout())
    private lateinit var imageControls: JPanel
    private val providerCombo = JComboBox<OcrProviderInfo>()
    private val languageCombo = JComboBox<LanguageCode>()
    /** Recognized language, edited or recognizing, beside the text heading. */
    private val textStatusLabel = JLabel(" ")
    private val busySpinner = com.github.ahatem.qtranslate.ui.swing.shared.widgets.LoadingSpinner()
    private val busyLabel = JLabel(" ")
    private val cancelBusyButton = JButton()
    /** "Recognizing text..." with Cancel, floating over the image while it is busy. */
    private lateinit var busyCard: JPanel
    private val bannerLabel = JLabel(" ")
    private val bannerFixes = JPanel(FlowLayout(FlowLayout.TRAILING, UIScale.scale(4), 0))
    private val bannerPanel = JPanel(BorderLayout(UIScale.scale(8), 0))
    private val retryTranslationButton = JButton()
    private val openInMainButton = JButton()
    private val moreDestinationsButton = JButton()
    /** A short-lived message, such as "Image saved.", shown in the banner instead of the state's. */
    private var notice: Pair<String, Boolean>? = null
    private val noticeTimer = Timer(NOTICE_MILLIS) {
        notice = null
        lastOcrState?.let(::renderBanner)
    }.apply { isRepeats = false }
    /**
     * Fixed width so 67% / 100% / 200% do not make the floating bar jump sideways, with the
     * height the look and feel computes for the current text. Freezing the whole preferred size
     * while the label was still empty clipped the percentage vertically.
     */
    private val zoomLabel = object : JButton() {
        override fun getPreferredSize(): Dimension = super.getPreferredSize().apply { width = UIScale.scale(52) }
        override fun getMinimumSize(): Dimension = preferredSize
        override fun getMaximumSize(): Dimension = preferredSize
    }
    private val annotationsCheck = JCheckBox()
    private val ocrTextArea = HintTextArea()
    private val translationArea = HintTextArea()
    private val sourceCombo = JComboBox<LanguageCode>()
    private val targetCombo = JComboBox<LanguageCode>()
    private val swapButton = JButton("⇄")
    private val copyOcrButton = JButton()
    private val copyTranslationButton = JButton()
    private val listenOcrButton = JButton()
    private val listenTranslationButton = JButton()
    private lateinit var acquisitionBar: OcrAcquisitionBar

    private var updatingOcrText = false
    private var updatingCombos = false
    private var lastOcrState: OcrWorkspaceState? = null
    private var availableLanguages: List<LanguageCode> = emptyList()
    /** OCR capture identity from the OpenOcrWorkspace event, filed with "Open in main window". */
    private var currentOcrToken: Long? = null
    private var regionRanges: List<IntRange> = emptyList()

    @Volatile
    private var closed = false

    @Volatile
    private var shutdownComplete = false
    private var closeNotified = false

    /** The last image actually shown, restored when a newer materialization fails. */
    private var lastGoodPanelImage: BufferedImage? = null

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        minimumSize = Dimension(760, 460)
        size = Dimension(900, 600)
        buildUi()
        bindEvents()
        registerShortcuts()
        observeState()
        restoreBounds()

        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent?) {
                shutdownNow()
                if (!closeNotified) {
                    closeNotified = true
                    persistBounds()
                    onClosed()
                }
            }
        })
    }

    /**
     * Opens [image]. With [initialText] it adopts that recognition result; otherwise it recognizes
     * the image, unless [initialError] says why recognition already failed for it.
     */
    fun openImage(
        image: ImageData,
        label: String,
        initialText: String? = null,
        initialRegions: List<OCRTextRegion> = emptyList(),
        initialLanguage: LanguageCode? = null,
        ocrToken: Long? = null,
        initialError: OcrWorkspaceError? = null,
    ) {
        currentOcrToken = ocrToken
        // Claim input ownership before any decoding. A second open/paste/capture immediately
        // supersedes this one even while its bytes are still being materialized.
        val token = claimImageInput() ?: return
        scope.launch {
            val decoded = OcrImageMaterializer.decode(image)
            withContext(Dispatchers.Swing) {
                if (decoded == null) {
                    failMaterialization(token, OcrWorkspaceError.ImageOpenFailed)
                    return@withContext
                }
                finishMaterialization(
                    token = token,
                    decoded = decoded,
                    image = image,
                    label = label,
                    initialText = initialText,
                    initialRegions = initialRegions,
                    initialLanguage = initialLanguage,
                    initialError = initialError,
                )
            }
        }
    }

    /** Opens a screenshot captured by this workspace, encoding it off the EDT. */
    fun openCapturedImage(image: BufferedImage, label: String) {
        currentOcrToken = null
        val token = claimImageInput() ?: return
        scope.launch {
            val materialized = OcrImageMaterializer.encode(image)
            withContext(Dispatchers.Swing) {
                if (materialized == null) {
                    failMaterialization(token, OcrWorkspaceError.ImageOpenFailed)
                    return@withContext
                }
                finishMaterialization(
                    token = token,
                    decoded = materialized.image,
                    image = materialized.data,
                    label = label,
                )
            }
        }
    }

    /**
     * Shows the workspace without a capture, then starts [start]: nothing more, the file chooser,
     * or a paste. The current image, if any, stays until a new one replaces it.
     */
    fun present(start: OcrWorkspaceStart) {
        if (closed) return
        if (!isVisible) isVisible = true
        toFront()
        when (start) {
            OcrWorkspaceStart.EMPTY -> Unit
            OcrWorkspaceStart.OPEN_IMAGE -> SwingUtilities.invokeLater { if (!closed) chooseImageFile() }
            OcrWorkspaceStart.PASTE_IMAGE -> pasteImage()
        }
    }

    fun isWorkspaceClosed(): Boolean = closed

    fun closeWorkspace() {
        dispatchEvent(WindowEvent(this, WindowEvent.WINDOW_CLOSING))
    }

    override fun dispose() {
        // WINDOW_CLOSED is queued only after peer disposal. Stop reuse synchronously, including
        // direct dispose() and application-exit paths, before that delayed notification exists.
        shutdownNow()
        super.dispose()
    }

    /** Synchronous teardown for application exit, before AWT posts WINDOW_CLOSED. */
    fun shutdownNow() {
        if (shutdownComplete) return
        shutdownComplete = true
        closed = true
        busySpinner.isRunning = false
        noticeTimer.stop()
        store.close()
        scope.cancel()
    }

    /** Claims the visible input slot synchronously, before any file or clipboard work starts. */
    private fun claimImageInput(): Long? {
        if (closed) return null
        imagePanel.currentImage()?.let { lastGoodPanelImage = it }
        // The store drops the old text's translation along with the old image.
        val token = store.beginImageInput() ?: return null
        imagePanel.setImage(null)
        return token
    }

    private fun failMaterialization(token: Long, error: OcrWorkspaceError) {
        if (store.failImageInput(token, error)) {
            imagePanel.setImage(lastGoodPanelImage)
            lastGoodPanelImage?.let { imagePanel.fitToWindow(imageScroll.viewport.extentSize) }
            showNotice(errorText(error), isError = true)
            updateInfo()
        }
    }

    /**
     * Publishes materialized bytes only when [token] still owns the input. The image panel, OCR
     * auto-run and translation all follow that same decision, so text and geometry from image A
     * can never attach to an image B shown later.
     */
    private fun finishMaterialization(
        token: Long,
        decoded: BufferedImage,
        image: ImageData,
        label: String,
        initialText: String? = null,
        initialRegions: List<OCRTextRegion> = emptyList(),
        initialLanguage: LanguageCode? = null,
        initialError: OcrWorkspaceError? = null,
    ) {
        val accepted = store.completeImageInput(
            token = token,
            image = image,
            label = label,
            autoRun = initialText == null,
            initialText = initialText,
            initialRegions = initialRegions,
            recognizedLanguage = initialLanguage,
            initialError = initialError,
        )
        if (!accepted) return

        imagePanel.setImage(decoded)
        lastGoodPanelImage = decoded
        updateInfo()
        if (!isVisible) {
            isVisible = true
        }
        toFront()
        SwingUtilities.invokeLater {
            if (!store.isImageInputCurrent(token)) return@invokeLater
            imagePanel.fitToWindow(imageScroll.viewport.extentSize)
            zoomLabel.text = "${(imagePanel.zoomScale() * 100).toInt()}%"
            ocrTextArea.requestFocusInWindow()
        }
    }

    private fun buildUi() {
        contentPane.layout = BorderLayout()
        contentPane.add(JPanel(BorderLayout()).apply {
            add(buildAcquisitionBar(), BorderLayout.CENTER)
            add(JPanel(BorderLayout()).apply {
                add(JSeparator(), BorderLayout.NORTH)
                add(buildBanner(), BorderLayout.CENTER)
            }, BorderLayout.SOUTH)
        }, BorderLayout.NORTH)
        val split = MirroredSplitPane(JSplitPane.HORIZONTAL_SPLIT, true, buildImageSide(), buildTextSide()).apply {
            leadingResizeWeight = 0.46
            isMirrored = localizer.isRtl
            // Dictionary dock's border line, not the grip: image and text are separate
            // regions, so the seam reads as a border like the dock's.
            setUI(BorderSplitPaneUI())
            dividerSize = UISpacing.DOCK_DIVIDER_HIT_WIDTH
            clearBorder()
            setLeadingProportion(0.46)
        }
        contentCards.add(buildEmptyState(), "empty")
        contentCards.add(split, "work")
        (contentCards.layout as CardLayout).show(contentCards, "empty")
        contentPane.add(contentCards, BorderLayout.CENTER)
    }

    /**
     * The message about the current problem and the buttons that fix it, right under the header.
     * Hidden whenever there is nothing to say; there is no status bar to hunt through.
     */
    private fun buildBanner(): JPanel {
        bannerFixes.isOpaque = false
        bannerLabel.border = BorderFactory.createEmptyBorder(0, UIScale.scale(4), 0, 0)
        return bannerPanel.apply {
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, UIManager.getColor("Component.borderColor") ?: Color.GRAY),
                BorderFactory.createEmptyBorder(UIScale.scale(4), UIScale.scale(8), UIScale.scale(4), UIScale.scale(6)),
            )
            add(bannerLabel, BorderLayout.CENTER)
            add(bannerFixes, BorderLayout.LINE_END)
            isVisible = false
        }
    }

    /** The engine and recognition language, side by side in the header. */
    private fun buildEnginePicker(): JPanel {
        providerCombo.renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(list: JList<*>?, value: Any?, index: Int, selected: Boolean, focused: Boolean): Component =
                super.getListCellRendererComponent(list, (value as? OcrProviderInfo)?.name ?: localizer.getString("settings_ocr.provider_automatic"), index, selected, focused)
        }
        languageCombo.renderer = languageRenderer()
        providerCombo.toolTipText = localizer.getString("ocr_workspace.provider")
        providerCombo.accessibleContext.accessibleName = providerCombo.toolTipText
        languageCombo.toolTipText = localizer.getString("ocr_workspace.language")
        languageCombo.accessibleContext.accessibleName = languageCombo.toolTipText
        // Readable names without letting a long one push Capture, Open and Paste away. The
        // grid shares a narrower width evenly when the header has to give some up.
        // The dialog has no font of its own yet while it is being built.
        val comboWidth = (providerCombo.font ?: UIManager.getFont("Label.font"))
            ?.let { providerCombo.getFontMetrics(it).height * 8 } ?: UIScale.scale(128)
        for (combo in listOf(providerCombo, languageCombo)) {
            combo.prototypeDisplayValue = null
            combo.preferredSize = Dimension(comboWidth, combo.preferredSize.height)
            combo.minimumSize = Dimension(comboWidth / 2, combo.preferredSize.height)
        }
        return JPanel(GridLayout(1, 2, UIScale.scale(4), 0)).apply {
            isOpaque = false
            add(providerCombo)
            add(languageCombo)
        }
    }

    private fun buildAcquisitionBar(): JPanel {
        acquisitionBar = OcrAcquisitionBar(
            OcrAcquisitionBar.Labels(
                capture = localizer.getString("ocr_workspace.capture"),
                open = localizer.getString("ocr_workspace.open_image"),
                paste = localizer.getString("ocr_workspace.paste_image"),
                copy = localizer.getString("ocr_workspace.copy_image"),
                save = localizer.getString("ocr_workspace.save_image"),
                settings = localizer.getString("ocr_workspace.settings"),
                more = localizer.getString("screen_capture.more_actions"),
            ), onCaptureRequested, ::chooseImageFile, ::pasteImage, ::copyCurrentImage, ::saveCurrentImage, onOpenSettings,
            trailing = buildEnginePicker(),
        )
        acquisitionBar.open.toolTipText = withShortcut(acquisitionBar.open.text, shortcutStroke(KeyEvent.VK_O))
        acquisitionBar.paste.toolTipText = withShortcut(acquisitionBar.paste.text, shortcutStroke(KeyEvent.VK_V))
        return acquisitionBar
    }

    private fun buildImageSide(): JPanel {
        imagePanel.accessibleContext.accessibleName = localizer.getString("ocr_workspace.image_group")
        imagePanel.emptyMessage = localizer.getString("ocr_workspace.empty_image")
        imagePanel.accessibleContext.accessibleDescription = imagePanel.emptyMessage
        imageScroll.clearBorder()
        imageScroll.viewport.background = imagePanel.background
        annotationsCheck.text = localizer.getString("ocr_workspace.show_boxes")
        annotationsCheck.isOpaque = false
        annotationsCheck.isEnabled = false
        annotationsCheck.addActionListener { store.toggleAnnotations() }
        zoomLabel.toolTipText = localizer.getString("ocr_workspace.actual_size")
        zoomLabel.accessibleContext.accessibleName = zoomLabel.toolTipText
        fun zoomChanged() { zoomLabel.text = "${(imagePanel.zoomScale() * 100).toInt()}%" }
        zoomLabel.addActionListener { imagePanel.actualSize(); zoomChanged() }
        zoomLabel.putClientProperty("JButton.buttonType", "toolBarButton")
        zoomLabel.toolTipText = withShortcut(zoomLabel.toolTipText, shortcutStroke(KeyEvent.VK_1))
        zoomChanged()
        val more = compactButton("⋯", "screen_capture.more_actions") {}
        val fit = actionButton("ocr_workspace.fit") { imagePanel.fitToWindow(imageScroll.viewport.extentSize); zoomChanged() }.apply {
            putClientProperty("JButton.buttonType", "toolBarButton")
            toolTipText = withShortcut(text, shortcutStroke(KeyEvent.VK_0))
        }
        more.addActionListener {
            JPopupMenu().apply {
                add(JMenuItem(fit.text).apply { addActionListener { fit.doClick() } })
                add(JCheckBoxMenuItem(annotationsCheck.text, annotationsCheck.isSelected).apply {
                    isEnabled = annotationsCheck.isEnabled
                    addActionListener { annotationsCheck.doClick() }
                })
            }.let { it.show(more, 0, -it.preferredSize.height) }
        }
        val zoomOut = compactButton("−", "ocr_workspace.zoom_out") { imagePanel.zoomOut(); zoomChanged() }
        val zoomIn = compactButton("+", "ocr_workspace.zoom_in") { imagePanel.zoomIn(); zoomChanged() }
        val zoom = JPanel(FlowLayout(FlowLayout.LEADING, UIScale.scale(2), UIScale.scale(1))).apply {
            add(zoomOut); add(zoomLabel); add(zoomIn); add(fit); add(annotationsCheck); add(more)
            // Floating card above the image: opaque so the image does not show through the
            // controls, rounded with the same arc the toolbar buttons use.
            isOpaque = true
            border = object : FlatLineBorder(Insets(1, 1, 1, 1), null, 1f, -1) {
                override fun getLineColor() = UIManager.getColor("Component.borderColor") ?: Color.GRAY
                override fun getArc(): Int = UIManager.getInt("Button.arc")
            }
            background = UIManager.getColor("Panel.background") ?: Color.DARK_GRAY
        }
        imageControls = zoom
        imageControls.isVisible = false
        cancelBusyButton.text = localizer.getString("ocr_workspace.cancel")
        cancelBusyButton.toolTipText = withShortcut(cancelBusyButton.text, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0))
        cancelBusyButton.putClientProperty("JButton.buttonType", "toolBarButton")
        cancelBusyButton.isRequestFocusEnabled = false
        val spinnerSize = UIScale.scale(16)
        busySpinner.preferredSize = Dimension(spinnerSize, spinnerSize)
        busyCard = JPanel(FlowLayout(FlowLayout.CENTER, UIScale.scale(8), UIScale.scale(6))).apply {
            add(busySpinner); add(busyLabel); add(cancelBusyButton)
            isOpaque = true
            border = object : FlatLineBorder(Insets(2, 6, 2, 2), null, 1f, -1) {
                override fun getLineColor() = UIManager.getColor("Component.borderColor") ?: Color.GRAY
                override fun getArc(): Int = UIManager.getInt("Button.arc")
            }
            background = UIManager.getColor("Panel.background") ?: Color.DARK_GRAY
            isVisible = false
        }

        // The zoom controls float in the bottom centre *over the image*
        // instead of taking a strip underneath it. A layered pane with
        // explicit layers (not add order) keeps the opaque image from
        // covering the card, and doLayout() positions both children
        // declaratively — no listeners to chase pointer movement.
        var overflow = false
        val overlay = object : FloatingControlsPane() {
            init {
                addOnLayer(imageScroll, JLayeredPane.DEFAULT_LAYER)
                addOnLayer(zoom, JLayeredPane.POPUP_LAYER)
                addOnLayer(busyCard, JLayeredPane.POPUP_LAYER)
            }

            override fun doLayout() {
                imageScroll.setBounds(0, 0, width, height)
                if (busyCard.isVisible) {
                    val card = busyCard.preferredSize
                    val cardWidth = card.width.coerceAtMost(width)
                    // Near the top, so the middle of the image stays readable while it is read.
                    busyCard.setBounds((width - cardWidth) / 2, UIScale.scale(12), cardWidth, card.height)
                }
                if (!zoom.isVisible) return
                val margin = UIScale.scale(8)
                val available = width - 2 * margin
                val essential = listOf(zoomOut, zoomLabel, zoomIn).sumOf { it.preferredSize.width }
                val fullWidth = essential + fit.preferredSize.width + annotationsCheck.preferredSize.width + UIScale.scale(24)
                val fitWidth = essential + fit.preferredSize.width + more.preferredSize.width + UIScale.scale(20)
                // Hysteresis: once overflowing, need extra room before going
                // full again, so a pixel of scrollbar/hover jitter cannot flip it.
                val hysteresis = UIScale.scale(24)
                overflow = if (overflow) available < fullWidth - hysteresis else available < fullWidth
                val full = !overflow
                if (annotationsCheck.isVisible != full) {
                    annotationsCheck.isVisible = full
                }
                val fitVisible = full || available >= fitWidth
                if (fit.isVisible != fitVisible) {
                    fit.isVisible = fitVisible
                }
                if (more.isVisible == full) {
                    more.isVisible = !full
                }
                if (annotationsCheck.isVisible != full || fit.isVisible != fitVisible) {
                    invalidate()
                }
                val barSize = zoom.preferredSize
                val x = (width - barSize.width) / 2
                val y = height - barSize.height - margin
                zoom.setBounds(x, y, barSize.width, barSize.height)
            }
        }
        return JPanel(BorderLayout()).apply {
            // The essential controls must fit on one line even when the divider is dragged.
            val essentialWidth = listOf(zoomOut, zoomLabel, zoomIn, more).sumOf { it.preferredSize.width } + UIScale.scale(12)
            minimumSize = Dimension(essentialWidth, 0)
            add(overlay, BorderLayout.CENTER)
        }
    }

    /**
     * The whole window before an image arrives: one drop target with Capture, Open and Paste.
     * The text column joins only once there is something to show in it.
     */
    private fun buildEmptyState(): JPanel = object : JPanel(GridBagLayout()) {
        override fun updateUI() {
            super.updateUI()
            background = UIManager.getColor("TextArea.background") ?: UIManager.getColor("Panel.background")
        }
    }.apply {
        val c = GridBagConstraints().apply { gridx = 0; fill = GridBagConstraints.NONE; anchor = GridBagConstraints.CENTER }
        add(JLabel(IconSet.load(Icons.OCR, 28, 28)).apply {
            foreground = UIManager.getColor("Label.disabledForeground")
        }, c)
        c.gridy = 1; c.insets = Insets(8, 12, 2, 12)
        add(JLabel(localizer.getString("ocr_workspace.empty_title")).apply {
            font = font.deriveFont(Font.BOLD)
            border = BorderFactory.createEmptyBorder(0, 8, 0, 8)
        }, c)
        c.gridy = 2; c.insets = Insets(4, 0, 0, 0)
        add(actionButton("ocr_workspace.capture") { onCaptureRequested() }, c)
        c.gridy = 3; c.insets = Insets(14, 12, 2, 12)
        add(JLabel(localizer.getString("ocr_workspace.empty_hint")).apply {
            foreground = UIManager.getColor("Label.disabledForeground")
            border = BorderFactory.createEmptyBorder(0, 8, 0, 8)
        }, c)
        // The hint names two actions, so offer them here instead of only in the toolbar.
        c.gridy = 4; c.insets = Insets(0, 0, 0, 0)
        add(JPanel(FlowLayout(FlowLayout.CENTER, UIScale.scale(4), 0)).apply {
            isOpaque = false
            add(actionButton("ocr_workspace.open_image") { chooseImageFile() }.apply {
                putClientProperty("JButton.buttonType", "toolBarButton")
                toolTipText = withShortcut(text, shortcutStroke(KeyEvent.VK_O))
            })
            add(actionButton("ocr_workspace.paste_image") { pasteImage() }.apply {
                putClientProperty("JButton.buttonType", "toolBarButton")
                toolTipText = withShortcut(text, shortcutStroke(KeyEvent.VK_V))
            })
        }, c)
        // Dropping a file works where the hint is shown, not only once an image exists.
        transferHandler = imagePanel.transferHandler
    }

    private fun buildTextSide(): JScrollPane {
        val sections = JPanel(GridLayout(2, 1, 0, 4)).apply {
            border = BorderFactory.createEmptyBorder(6, 10, 6, 10)
            add(buildOcrTextPanel()); add(buildTranslationPanel())
        }
        // The column, not the grid, is the viewport's view: it must track the width so the
        // sections fill the side in both directions instead of keeping their preferred width.
        val column = object : JPanel(BorderLayout()), Scrollable {
            override fun getPreferredScrollableViewportSize() = preferredSize
            override fun getScrollableTracksViewportWidth() = true
            override fun getScrollableTracksViewportHeight(): Boolean =
                (parent as? JViewport)?.height?.let { it >= preferredSize.height } == true
            override fun getScrollableUnitIncrement(r: Rectangle, orientation: Int, direction: Int) = getFontMetrics(font).height
            override fun getScrollableBlockIncrement(r: Rectangle, orientation: Int, direction: Int) = r.height
        }.apply {
            add(sections, BorderLayout.CENTER)
            add(buildOpenRow(), BorderLayout.SOUTH)
        }
        return JScrollPane(column).apply {
            clearBorder()
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            minimumSize = Dimension(0, 0)
        }
    }

    private fun sectionHeader(key: String, status: JComponent?, vararg buttons: JButton): JPanel = JPanel(BorderLayout()).apply {
        val title = JLabel(localizer.getString(key)).apply {
            font = font.deriveFont(Font.BOLD)
            border = BorderFactory.createEmptyBorder(0, if (localizer.isRtl) 12 else 2, 0, if (localizer.isRtl) 12 else 2)
        }
        status?.border = BorderFactory.createEmptyBorder(0, UIScale.scale(4), 0, UIScale.scale(4))
        add(HeadingRow(title, status), BorderLayout.CENTER)
        add(JPanel(FlowLayout(FlowLayout.TRAILING, 0, 0)).apply { buttons.forEach(::add) }, BorderLayout.LINE_END)
    }

    private fun compactButton(glyph: String, key: String, action: () -> Unit): JButton = JButton(glyph).apply {
        toolTipText = localizer.getString(key)
        accessibleContext.accessibleName = toolTipText
        putClientProperty("JButton.buttonType", "toolBarButton")
        addActionListener { action() }
    }

    private fun configureSecondary(button: JButton, iconPath: String, key: String) {
        button.icon = IconSet.load(iconPath, 16, 16)
        button.toolTipText = localizer.getString(key)
        button.accessibleContext.accessibleName = button.toolTipText
        button.putClientProperty("JButton.buttonType", "toolBarButton")
    }

    private fun buildOcrTextPanel(): JPanel {
        ocrTextArea.lineWrap = true
        ocrTextArea.wrapStyleWord = true
        ocrTextArea.border = BorderFactory.createEmptyBorder(UIScale.scale(8), UIScale.scale(10), UIScale.scale(8), UIScale.scale(10))
        ocrTextArea.background = UIManager.getColor("TextArea.background")
        ocrTextArea.hint = localizer.getString("ocr_workspace.no_text")
        textStatusLabel.labelFor = ocrTextArea
        textStatusLabel.foreground = UIManager.getColor("Label.disabledForeground")
        configureSecondary(copyOcrButton, Icons.COPY, "ocr_workspace.copy_text")
        configureSecondary(listenOcrButton, Icons.SPEAK, "ocr_workspace.listen")
        return JPanel(BorderLayout(0, 2)).apply {
            // Based on the current font, so the editor remains useful at every UI scale.
            preferredSize = Dimension(1, getFontMetrics(font).height * 7)
            add(sectionHeader("ocr_workspace.text_group", textStatusLabel, copyOcrButton, listenOcrButton), BorderLayout.NORTH)
            add(JScrollPane(ocrTextArea).apply {
                isFocusable = false
                viewport.background = ocrTextArea.background
            }, BorderLayout.CENTER)
        }
    }

    private fun buildTranslationPanel(): JPanel {
        translationArea.isEditable = false
        translationArea.lineWrap = true
        translationArea.wrapStyleWord = true
        translationArea.border = BorderFactory.createEmptyBorder(UIScale.scale(8), UIScale.scale(10), UIScale.scale(8), UIScale.scale(10))
        translationArea.hint = localizer.getString("ocr_workspace.translation_empty")
        translationArea.accessibleContext.accessibleDescription = translationArea.hint
        sourceCombo.renderer = languageRenderer(); targetCombo.renderer = languageRenderer()
        sourceCombo.minimumSize = Dimension(0, sourceCombo.preferredSize.height)
        targetCombo.minimumSize = Dimension(0, targetCombo.preferredSize.height)
        sourceCombo.toolTipText = localizer.getString("ocr_workspace.source_language")
        targetCombo.toolTipText = localizer.getString("ocr_workspace.target_language")
        configureSecondary(copyTranslationButton, Icons.COPY, "ocr_workspace.copy_translation")
        configureSecondary(listenTranslationButton, Icons.SPEAK, "ocr_workspace.listen")
        swapButton.toolTipText = localizer.getString("main_window_language_bar.swap_languages_tooltip")
        swapButton.accessibleContext.accessibleName = swapButton.toolTipText
        swapButton.putClientProperty("JButton.buttonType", "toolBarButton")
        swapButton.isRequestFocusEnabled = false
        // GridBagLayout mirrors column order in RTL; the swap glyph is symmetric so it needs no flip.
        val direction = JPanel(GridBagLayout()).apply {
            val c = GridBagConstraints().apply { weightx = 1.0; fill = GridBagConstraints.HORIZONTAL }
            add(sourceCombo, c)
            c.weightx = 0.0; c.fill = GridBagConstraints.NONE
            add(swapButton, c)
            c.weightx = 1.0; c.fill = GridBagConstraints.HORIZONTAL
            add(targetCombo, c)
            c.weightx = 0.0; c.fill = GridBagConstraints.NONE
            add(JPanel(FlowLayout(FlowLayout.TRAILING, 0, 0)).apply {
                add(copyTranslationButton); add(listenTranslationButton)
            }, c)
        }
        val heading = JPanel(BorderLayout(0, 4)).apply {
            add(JSeparator(), BorderLayout.NORTH)
            add(direction, BorderLayout.CENTER)
        }
        translationArea.background = UIManager.getColor("TextArea.background")
        return JPanel(BorderLayout(0, 2)).apply {
            preferredSize = Dimension(1, getFontMetrics(font).height * 7)
            add(heading, BorderLayout.NORTH)
            add(JScrollPane(translationArea).apply {
                isFocusable = false
                viewport.background = translationArea.background
            }, BorderLayout.CENTER)
        }
    }

    /**
     * Under the translation: "Try again" when it failed, and the explicit hand-over to the main
     * window, which is where the text joins the history. Quick Translate sits in its menu.
     */
    private fun buildOpenRow(): JPanel {
        retryTranslationButton.text = localizer.getString("ocr_workspace.try_again")
        retryTranslationButton.toolTipText = withShortcut(retryTranslationButton.text, shortcutStroke(KeyEvent.VK_ENTER))
        retryTranslationButton.putClientProperty("JButton.buttonType", "toolBarButton")
        retryTranslationButton.isVisible = false
        openInMainButton.text = localizer.getString("ocr_workspace.open_in_main")
        openInMainButton.putClientProperty("JButton.buttonType", "toolBarButton")
        moreDestinationsButton.icon = ThemeIcon("Table.descendingSortIcon")
        moreDestinationsButton.toolTipText = localizer.getString("ocr_workspace.more_destinations")
        moreDestinationsButton.accessibleContext.accessibleName = moreDestinationsButton.toolTipText
        moreDestinationsButton.putClientProperty("JButton.buttonType", "toolBarButton")
        moreDestinationsButton.isRequestFocusEnabled = false
        moreDestinationsButton.addActionListener {
            val menu = JPopupMenu().apply {
                add(JMenuItem(localizer.getString("ocr_workspace.send_quick")).apply { addActionListener { sendCurrentToQuick() } })
            }
            // Anchor by the menu, not the button: a menu wider than the button at the trailing
            // edge would otherwise be pushed sideways to stay on screen and read as detached.
            val menuSize = menu.preferredSize
            val x = if (moreDestinationsButton.componentOrientation.isLeftToRight) moreDestinationsButton.width - menuSize.width else 0
            menu.show(moreDestinationsButton, x, -menuSize.height)
        }
        return JPanel(BorderLayout()).apply {
            border = BorderFactory.createEmptyBorder(0, 6, 4, 6)
            add(JPanel(FlowLayout(FlowLayout.LEADING, 0, 0)).apply { add(retryTranslationButton) }, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.TRAILING, 0, 0)).apply {
                add(openInMainButton); add(moreDestinationsButton)
            }, BorderLayout.LINE_END)
        }
    }

    private fun bindEvents() {
        providerCombo.addActionListener {
            if (updatingCombos) return@addActionListener
            store.selectProvider((providerCombo.selectedItem as? OcrProviderInfo)?.id)
        }
        languageCombo.addActionListener {
            if (updatingCombos) return@addActionListener
            (languageCombo.selectedItem as? LanguageCode)?.let(store::selectLanguage)
        }
        cancelBusyButton.addActionListener { store.cancelOcr() }
        retryTranslationButton.addActionListener { store.translateNow() }
        openInMainButton.addActionListener { sendCurrentToMain() }
        copyOcrButton.addActionListener { copyText(selectedOrAll(ocrTextArea)) }
        copyTranslationButton.addActionListener { copyText(shownTranslation()) }
        listenOcrButton.addActionListener { listenOcrText() }
        listenTranslationButton.addActionListener { listen(shownTranslation(), TextSource.Output) }
        swapButton.addActionListener { store.swapTranslationLanguages() }
        // The workspace keeps its own From and To; the main window's language bar is untouched.
        sourceCombo.addActionListener {
            if (updatingCombos) return@addActionListener
            (sourceCombo.selectedItem as? LanguageCode)?.let(store::selectTranslationSource)
        }
        targetCombo.addActionListener {
            if (updatingCombos) return@addActionListener
            (targetCombo.selectedItem as? LanguageCode)?.let(store::selectTranslationTarget)
        }

        ocrTextArea.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = textChanged()
            override fun removeUpdate(e: DocumentEvent) = textChanged()
            override fun changedUpdate(e: DocumentEvent) = textChanged()
            private fun textChanged() {
                if (!updatingOcrText) store.updateText(ocrTextArea.text)
            }
        })
        ocrTextArea.addCaretListener(::highlightRegionForCaret)
        imagePanel.onRegionClicked = ::selectRegion
        imagePanel.onZoomChanged = { zoomLabel.text = "${(it * 100).toInt()}%" }
        imagePanel.onFileDropped = ::openImageFile
        imageScroll.viewport.addComponentListener(object : java.awt.event.ComponentAdapter() {
            override fun componentResized(e: java.awt.event.ComponentEvent?) {
                // A fitted image stays fitted when the window is resized; manual zoom is left alone.
                if (lastOcrState?.image != null) {
                    imagePanel.refitIfFitted(imageScroll.viewport.extentSize)
                    zoomLabel.text = "${(imagePanel.zoomScale() * 100).toInt()}%"
                }
            }
        })
    }

    private fun registerShortcuts() {
        fun bind(code: Int, modifiers: Int, action: () -> Unit) {
            rootPane.registerKeyboardAction(
                { action() },
                KeyStroke.getKeyStroke(code, modifiers),
                JComponent.WHEN_IN_FOCUSED_WINDOW,
            )
        }
        // Focus ownership is explicit: text editing never loses its chords
        // (notably Ctrl+V for pasting text) to destructive actions. The workspace usually
        // opens with focus in the recognized text, so which chords stay usable while typing
        // is decided per shortcut by ocrShortcutAllowed.
        fun isEditingText(): Boolean = focusOwner is JTextArea

        fun bindGuarded(shortcut: OcrShortcut, code: Int, modifiers: Int, action: () -> Unit) {
            bind(code, modifiers) {
                if (ocrShortcutAllowed(shortcut, isEditingText(), lastOcrState?.isEdited == true)) action()
            }
        }

        val mask = Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx
        // Esc stops work before it closes: recognition first, then this window's translation.
        bind(KeyEvent.VK_ESCAPE, 0) {
            when (resolveOcrEscape(lastOcrState?.isRecognizing == true, lastOcrState?.isTranslating == true)) {
                OcrEscapeAction.CANCEL_RECOGNITION -> store.cancelOcr()
                OcrEscapeAction.CANCEL_TRANSLATION -> store.cancelTranslation()
                OcrEscapeAction.CLOSE -> closeWorkspace()
            }
        }
        // Ctrl/Cmd+Enter mirrors the main window's TRANSLATE binding; safe while editing
        // (plain Enter still inserts a newline).
        bind(KeyEvent.VK_ENTER, mask) { if (lastOcrState?.canTranslate == true) store.translateNow() }
        bindGuarded(OcrShortcut.RECOGNIZE, KeyEvent.VK_R, mask) { if (lastOcrState?.canRunOcr == true) store.runOcr() }
        bindGuarded(OcrShortcut.OPEN_IMAGE, KeyEvent.VK_O, mask) { if (!closed) chooseImageFile() }
        bindGuarded(OcrShortcut.SAVE_IMAGE, KeyEvent.VK_S, mask) { if (imagePanel.currentImage() != null) saveCurrentImage() }
        bindGuarded(OcrShortcut.PASTE_IMAGE, KeyEvent.VK_V, mask) { if (!closed) pasteImage() }
        installImageAwarePaste(mask)
        bind(KeyEvent.VK_0, mask) { imagePanel.fitToWindow(imageScroll.viewport.extentSize) }
        bind(KeyEvent.VK_1, mask) { imagePanel.actualSize() }
        bind(KeyEvent.VK_EQUALS, mask) { imagePanel.zoomIn() }
        bind(KeyEvent.VK_MINUS, mask) { imagePanel.zoomOut() }
    }

    /**
     * Ctrl+V in the recognized text pastes text as before, but a clipboard holding only an image
     * (or an image file) opens it in the workspace instead of silently doing nothing. Clipboard
     * contents are inspected for their flavors only; nothing is read or logged here.
     */
    private fun installImageAwarePaste(mask: Int) {
        val key = ocrTextArea.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(KeyEvent.VK_V, mask)) ?: return
        val textPaste = ocrTextArea.actionMap.get(key) ?: return
        ocrTextArea.actionMap.put(key, object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent) {
                val contents = runCatching { Toolkit.getDefaultToolkit().systemClipboard.getContents(null) }.getOrNull()
                val hasText = contents?.isDataFlavorSupported(DataFlavor.stringFlavor) == true
                val hasImage = contents != null && DroppedContentClassifier.canAccept(contents)
                when (resolveOcrPaste(hasText, hasImage)) {
                    OcrPasteTarget.IMAGE -> pasteImage()
                    OcrPasteTarget.TEXT -> textPaste.actionPerformed(e)
                }
            }
        })
    }

    private fun shortcutStroke(code: Int): KeyStroke =
        KeyStroke.getKeyStroke(code, Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx)

    private fun observeState() {
        scope.launch {
            store.state.collect { state ->
                withContext(Dispatchers.Swing) { renderOcr(state) }
            }
        }
        // Only the list of languages comes from the main window; the choice is the workspace's.
        scope.launch(Dispatchers.Swing) {
            mainStore.state.collect { main ->
                if (main.availableLanguages != availableLanguages) {
                    availableLanguages = main.availableLanguages
                    lastOcrState?.let(::renderTranslation)
                }
            }
        }
    }

    private fun renderOcr(state: OcrWorkspaceState) {
        val previous = lastOcrState
        lastOcrState = state
        (contentCards.layout as CardLayout).show(contentCards, if (ocrShowsWorkArea(state)) "work" else "empty")
        imageControls.isVisible = state.hasImage

        val busy = state.isRecognizing || state.isLoadingImage
        updatingCombos = true
        providerCombo.syncItems(state.providers, state.providers.firstOrNull { it.id == state.providerId })
        providerCombo.isEnabled = state.providers.isNotEmpty() && !busy
        val shownLanguages = if (state.language == LanguageCode.AUTO &&
            LanguageCode.AUTO !in state.languages
        ) {
            // Providers such as System OCR accept AUTO as their default even when their
            // advertised list only names concrete recognition languages.
            state.languages + LanguageCode.AUTO
        } else {
            state.languages
        }
        languageCombo.syncItems(shownLanguages, state.language.takeIf { it in shownLanguages })
        languageCombo.isEnabled = state.languages.isNotEmpty() && !busy
        updatingCombos = false

        copyOcrButton.isEnabled = state.hasText
        listenOcrButton.isEnabled = state.hasText
        acquisitionBar.setImageAvailable(state.hasImage)
        renderTranslation(state)
        annotationsCheck.isEnabled = state.regions.isNotEmpty()
        annotationsCheck.isSelected = state.showAnnotations && state.regions.isNotEmpty()
        imagePanel.setRegions(state.regions)
        imagePanel.setAnnotationsVisible(state.showAnnotations && state.regions.isNotEmpty())

        // Progress belongs on the image being worked on, not in a status bar.
        val busyKey = ocrBusyKey(state)
        busySpinner.isRunning = busyKey != null
        if (busyCard.isVisible != (busyKey != null)) {
            busyCard.isVisible = busyKey != null
            busyCard.parent?.revalidate()
        }
        busyKey?.let { busyLabel.text = localizer.getString(it) }
        cancelBusyButton.isVisible = state.isRecognizing
        busyCard.parent?.doLayout()
        renderBanner(state)

        val status = ocrStatus(state)
        val statusText = status.language
            ?.let { localizer.getString(status.key, it.getDisplayName(autoDetectLabel = localizer.getString("common.auto_detect"))) }
            ?: localizer.getString(status.key)
        // Errors live in the banner; the heading only notes the result's language or edits.
        textStatusLabel.text = if (state.hasText && status.tone == OcrStatusTone.MUTED) statusText else " "
        // The banner already explains a failure; the empty box does not repeat it.
        ocrTextArea.hint = if (busy) statusText else localizer.getString("ocr_workspace.no_text")
        ocrTextArea.accessibleContext.accessibleDescription = ocrTextArea.hint

        if (ocrTextArea.text != state.recognizedText) {
            val caret = ocrTextArea.caretPosition
            updatingOcrText = true
            ocrTextArea.text = state.recognizedText
            ocrTextArea.caretPosition = caret.coerceAtMost(ocrTextArea.text.length)
            updatingOcrText = false
        }
        ocrTextArea.autoOrient()
        updateInfo()
        regionRanges = buildRegionRanges(state.recognizedText, state.regions)

        if (previous != null && previous.isRecognizing && !state.isRecognizing && state.hasText) {
            ocrTextArea.requestFocusInWindow()
        }
    }

    /** The banner: a short-lived notice when there is one, otherwise the state's problem and fixes. */
    private fun renderBanner(state: OcrWorkspaceState) {
        val shown = notice
        val banner = if (shown == null) ocrBanner(state) else null
        val message = shown?.first ?: banner?.let { localizer.getString(it.key) }
        bannerPanel.isVisible = message != null
        if (message == null) return
        bannerLabel.text = message
        val isError = shown?.second ?: (banner?.tone == OcrStatusTone.ERROR)
        bannerLabel.foreground = if (isError) errorColor() else UIManager.getColor("Label.foreground")
        val fixes = banner?.fixes.orEmpty()
        if (bannerFixes.getClientProperty(FIXES_KEY) != fixes) {
            bannerFixes.putClientProperty(FIXES_KEY, fixes)
            bannerFixes.removeAll()
            fixes.forEach { fix -> bannerFixes.add(fixButton(fix)) }
            bannerPanel.revalidate()
            bannerPanel.repaint()
        }
    }

    private fun fixButton(fix: OcrFix): JButton {
        val key = when (fix) {
            OcrFix.TRY_AGAIN -> "ocr_workspace.try_again"
            OcrFix.RECOGNIZE_AGAIN -> "ocr_workspace.recognize_again"
            OcrFix.CHANGE_LANGUAGE -> "ocr_workspace.change_language"
            OcrFix.CHANGE_SERVICE -> "ocr_workspace.change_service"
            OcrFix.OPEN_SETTINGS -> "ocr_workspace.settings"
        }
        return JButton(localizer.getString(key)).apply {
            if (fix == OcrFix.TRY_AGAIN || fix == OcrFix.RECOGNIZE_AGAIN) {
                toolTipText = withShortcut(text, shortcutStroke(KeyEvent.VK_R))
            }
            addActionListener {
                when (fix) {
                    OcrFix.TRY_AGAIN, OcrFix.RECOGNIZE_AGAIN -> store.runOcr()
                    OcrFix.CHANGE_LANGUAGE -> openPicker(languageCombo)
                    OcrFix.CHANGE_SERVICE -> openPicker(providerCombo)
                    OcrFix.OPEN_SETTINGS -> onOpenSettings()
                }
            }
        }
    }

    /** Opens a header picker as the fix for a problem; choosing from it recognizes again. */
    private fun openPicker(combo: JComboBox<*>) {
        if (!combo.isShowing || !combo.isEnabled) return
        combo.requestFocusInWindow()
        combo.showPopup()
    }

    /** The translation half: From/To, the result and its actions, all from the workspace store. */
    private fun renderTranslation(state: OcrWorkspaceState) {
        updatingCombos = true
        sourceCombo.syncItems(availableLanguages, state.translationSource.takeIf { it in availableLanguages })
        sourceCombo.isEnabled = availableLanguages.isNotEmpty()
        val targets = availableLanguages.filter { it != LanguageCode.AUTO }
        targetCombo.syncItems(targets, state.translationTarget.takeIf { it in targets })
        targetCombo.isEnabled = targets.isNotEmpty()
        updatingCombos = false
        // With From on Auto, a swap needs the recognized language to put in To.
        swapButton.isEnabled = targets.isNotEmpty() &&
            (state.translationSource != LanguageCode.AUTO || state.recognizedLanguage != null)

        val view = ocrTranslationView(state)
        translationArea.text = view.messageKey?.let(localizer::getString) ?: view.text
        translationArea.foreground = when {
            view.isError -> errorColor()
            view.dimmed || view.messageKey != null -> UIManager.getColor("Label.disabledForeground")
            else -> UIManager.getColor("TextArea.foreground")
        }
        translationArea.autoOrient()
        copyTranslationButton.isEnabled = view.hasTranslation
        listenTranslationButton.isEnabled = view.hasTranslation
        retryTranslationButton.isVisible = view.canRetry
        openInMainButton.isEnabled = state.hasText
        moreDestinationsButton.isEnabled = state.hasText
    }

    /** The translation of the current text, or empty while there is none to copy or speak. */
    private fun shownTranslation(): String =
        lastOcrState?.let(::ocrTranslationView)?.takeIf { it.hasTranslation }?.text.orEmpty()

    /**
     * Hands the workspace's text to the main window with the workspace's languages and translates
     * it there, where it joins the history. This is the only path from here into the main window.
     */
    private fun sendCurrentToMain() {
        val state = lastOcrState ?: return
        val text = ocrTextArea.text
        if (text.isBlank()) return
        mainStore.dispatch(MainIntent.SelectSourceLanguage(state.translationSource))
        mainStore.dispatch(MainIntent.SelectTargetLanguage(state.translationTarget))
        mainStore.dispatch(MainIntent.UpdateInputText(text))
        val prepared = mainStore.state.value.inputText
        if (prepared.isNotBlank()) {
            // Filed under the capture that opened the workspace, so a newer capture supersedes it.
            mainStore.dispatch(MainIntent.Translate(text = prepared, ocrWorkspaceToken = currentOcrToken))
        }
        onShowMainWindow()
    }

    private fun sendCurrentToQuick() {
        // Quick Translate always receives the recognized/edited source text. Sending the
        // workspace's translation here would feed an English target into the same
        // Japanese->English pair and translate it a second time.
        val text = ocrTextArea.text
        if (text.isBlank()) return
        mainStore.dispatch(MainIntent.ShowQuickTranslate(text))
    }

    private fun selectRegion(index: Int) {
        val region = lastOcrState?.regions?.getOrNull(index) ?: return
        val range = regionRanges.getOrNull(index) ?: return
        imagePanel.setHighlightedRegion(index)
        ocrTextArea.requestFocusInWindow()
        ocrTextArea.select(range.first, range.last + 1)
    }

    private fun highlightRegionForCaret(event: CaretEvent) {
        val index = regionRanges.indexOfFirst { event.dot in it }
        if (index >= 0) imagePanel.setHighlightedRegion(index, reveal = true)
    }

    private fun chooseImageFile() {
        val chooser = JFileChooser().apply {
            dialogTitle = localizer.getString("ocr_workspace.open_image_title")
            fileFilter = FileNameExtensionFilter(
                localizer.getString("ocr_workspace.image_filter"),
                "png", "jpg", "jpeg", "bmp", "gif", "tif", "tiff", "webp",
            )
        }
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            ocrTextArea.requestFocusInWindow()
            return
        }
        openImageFile(chooser.selectedFile)
    }

    /** Shared by the file chooser and drag & drop. */
    private fun openImageFile(file: File) {
        currentOcrToken = null
        val token = claimImageInput() ?: return
        scope.launch {
            val materialized = OcrImageMaterializer.readFile(file)
            withContext(Dispatchers.Swing) {
                if (materialized == null) {
                    failMaterialization(token, OcrWorkspaceError.ImageOpenFailed)
                } else {
                    finishMaterialization(
                        token = token,
                        decoded = materialized.image,
                        image = materialized.data,
                        label = file.name,
                    )
                }
            }
        }
    }

    private fun pasteImage() {
        // Clipboard access stays on the EDT; classification, file reads and decoding do not.
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        val transferable = runCatching { clipboard.getContents(null) }.getOrNull()
        if (transferable == null) {
            showNotice(localizer.getString("ocr_workspace.clipboard_empty"), isError = true)
            return
        }
        if (!DroppedContentClassifier.canAccept(transferable)) {
            // Plain text and other unsupported contents must not discard the current image.
            showNotice(localizer.getString("ocr_workspace.clipboard_empty"), isError = true)
            return
        }
        currentOcrToken = null
        val token = claimImageInput() ?: return
        scope.launch {
            val materialized = OcrImageMaterializer.readClipboard(transferable)
            withContext(Dispatchers.Swing) {
                if (materialized == null) {
                    failMaterialization(token, OcrWorkspaceError.ClipboardEmpty)
                } else {
                    finishMaterialization(
                        token = token,
                        decoded = materialized.image,
                        image = materialized.data,
                        label = localizer.getString("ocr_workspace.clipboard_label"),
                    )
                }
            }
        }
    }

    private fun copyCurrentImage() {
        val image = imagePanel.currentImage() ?: return
        val transferable = object : java.awt.datatransfer.Transferable {
            override fun getTransferDataFlavors() = arrayOf(DataFlavor.imageFlavor)
            override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == DataFlavor.imageFlavor
            override fun getTransferData(flavor: DataFlavor): Any {
                if (!isDataFlavorSupported(flavor)) {
                    throw java.awt.datatransfer.UnsupportedFlavorException(flavor)
                }
                return image
            }
        }
        runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(transferable, null) }
        mainStore.dispatch(MainIntent.NotifyTextCopied)
    }

    private fun saveCurrentImage() {
        val image = imagePanel.currentImage() ?: return
        val chooser = JFileChooser().apply {
            dialogTitle = localizer.getString("ocr_workspace.save_image_title")
            fileFilter = FileNameExtensionFilter(localizer.getString("ocr_workspace.save_image_filter"), "png")
            selectedFile = File("ocr-image.png")
        }
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return
        var file = chooser.selectedFile
        if (!file.name.endsWith(".png", ignoreCase = true)) file = File("${file.absolutePath}.png")
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { ImageIO.write(image, "PNG", file) }.getOrDefault(false)
            }
            withContext(Dispatchers.Swing) {
                if (saved) {
                    showNotice(localizer.getString("ocr_workspace.image_saved"), isError = false)
                } else {
                    showNotice(localizer.getString("ocr_workspace.image_save_failed"), isError = true)
                }
            }
        }
    }

    private fun copyText(text: String) {
        if (text.isBlank()) return
        text.copyToClipboard()
        mainStore.dispatch(MainIntent.NotifyTextCopied)
    }

    private fun listenOcrText() {
        if (ocrTextArea.text.isBlank()) return
        // The recognized text's own provenance, not the dropdown for the next OCR run and not
        // an unrelated main-window detection.
        val ocrLanguage = lastOcrState?.recognizedLanguage ?: LanguageCode.AUTO
        mainStore.dispatch(
            MainIntent.ListenToText(
                textSource = TextSource.Input,
                text = ocrTextArea.text,
                language = ocrLanguage,
            )
        )
    }

    private fun listen(text: String, source: TextSource) {
        if (text.isBlank()) return
        mainStore.dispatch(
            MainIntent.ListenToText(
                textSource = source,
                text = text,
                language = mainStore.state.value.targetLanguage,
            )
        )
    }

    private fun selectedOrAll(area: JTextArea): String =
        area.selectedText?.takeIf { it.isNotBlank() } ?: area.text

    private fun errorText(error: OcrWorkspaceError): String = localizer.getString(ocrErrorKey(error))

    /** The image size, shown with the zoom level it relates to instead of in a status bar. */
    private fun updateInfo() {
        val actual = withShortcut(localizer.getString("ocr_workspace.actual_size"), shortcutStroke(KeyEvent.VK_1))
        val dims = imagePanel.currentImage()?.let { "${it.width} \u00D7 ${it.height}" }
        zoomLabel.toolTipText = if (dims == null) {
            actual
        } else {
            "<html>${escapeHtml(actual)}<br>${escapeHtml(localizer.getString("ocr_workspace.image_size", dims))}</html>"
        }
    }

    private fun escapeHtml(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** Shows [message] in the banner for a few seconds, then returns to what the state says. */
    private fun showNotice(message: String, isError: Boolean) {
        notice = message to isError
        noticeTimer.restart()
        lastOcrState?.let(::renderBanner) ?: run {
            bannerLabel.text = message
            bannerLabel.foreground = if (isError) errorColor() else UIManager.getColor("Label.foreground")
            bannerFixes.removeAll()
            bannerFixes.putClientProperty(FIXES_KEY, null)
            bannerPanel.isVisible = true
        }
    }

    private fun errorColor(): Color = UIManager.getColor("Label.errorForeground") ?: Color.RED

    /** Replaces combo items only when they actually changed, so an open popup never flickers. */
    private fun <T> JComboBox<T>.syncItems(items: List<T>, selected: T?) {
        @Suppress("UNCHECKED_CAST")
        val m = model as DefaultComboBoxModel<T>
        val current = (0 until m.size).map(m::getElementAt)
        if (current != items) {
            m.removeAllElements()
            items.forEach(m::addElement)
        }
        if (selectedItem != selected) selectedItem = selected
    }

    /** Mirrors the text direction to the first strongly directional character, like bidi does. */
    private fun JTextArea.autoOrient() {
        val rtl = text.codePoints().toArray().asSequence().firstNotNullOfOrNull { cp ->
            when (Character.getDirectionality(cp)) {
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> false
                Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> true
                else -> null
            }
        } ?: return
        val target = if (rtl) ComponentOrientation.RIGHT_TO_LEFT else ComponentOrientation.LEFT_TO_RIGHT
        if (componentOrientation != target) applyComponentOrientation(target)
    }

    private fun actionButton(key: String, onClick: () -> Unit): JButton =
        JButton(localizer.getString(key)).apply { addActionListener { onClick() } }

    private fun languageRenderer(): DefaultListCellRenderer = object : DefaultListCellRenderer() {
        override fun getListCellRendererComponent(
            list: JList<*>?, value: Any?, index: Int, selected: Boolean, focused: Boolean,
        ): Component = super.getListCellRendererComponent(
            list,
            (value as? LanguageCode)?.getDisplayName(autoDetectLabel = localizer.getString("common.auto_detect")) ?: "",
            index, selected, focused,
        )
    }

    private fun buildRegionRanges(text: String, regions: List<OCRTextRegion>): List<IntRange> {
        var cursor = 0
        return regions.map { region ->
            val needle = region.text.takeIf { it.isNotBlank() } ?: return@map IntRange.EMPTY
            val found = text.indexOf(needle, cursor).takeIf { it >= 0 } ?: text.indexOf(needle)
            if (found < 0) {
                IntRange.EMPTY
            } else {
                cursor = found + needle.length
                found until (found + needle.length)
            }
        }
    }

    private fun restoreBounds() {
        val config = settingsStore.state.value.workingConfiguration
        val savedSize = config.ocrWorkspaceSize
        val savedPosition = config.ocrWorkspacePosition
        if (savedSize != null && savedSize.width > 0 && savedSize.height > 0) {
            size = Dimension(savedSize.width, savedSize.height)
        }
        if (savedPosition != null &&
            isPositionReachable(Rectangle(savedPosition.x, savedPosition.y, width, height), connectedScreenBounds())
        ) {
            setLocation(savedPosition.x, savedPosition.y)
        } else {
            setLocationRelativeTo(owner)
        }
    }

    private fun persistBounds() {
        settingsStore.dispatch(
            SettingsIntent.ToggleSetting {
                it.copy(
                    ocrWorkspaceSize = Size(width, height),
                    ocrWorkspacePosition = Position(x, y),
                )
            }
        )
    }
}

private const val NOTICE_MILLIS = 5_000
private const val FIXES_KEY = "qtranslate.ocr.bannerFixes"

/**
 * A section title at the leading edge and its status at the trailing edge. When the row is short
 * of room the status shortens first, so the title stays readable.
 */
private class HeadingRow(private val title: JComponent, private val status: JComponent?) : JPanel(null) {
    init {
        add(title)
        status?.let(::add)
    }

    // Antialiased bold text can paint a few pixels wider than its measured width, which cut
    // off the title's last letter; the allowance keeps it whole.
    private fun titleWidth(): Int = title.preferredSize.width + UIScale.scale(4)

    override fun getPreferredSize(): Dimension {
        val t = title.preferredSize
        val s = status?.preferredSize ?: Dimension(0, 0)
        return Dimension(titleWidth() + s.width, maxOf(t.height, s.height))
    }

    override fun getMinimumSize(): Dimension = Dimension(0, preferredSize.height)

    override fun doLayout() {
        // The status gives up width first; the title takes everything the status does not use.
        val statusWidth = minOf(status?.preferredSize?.width ?: 0, (width - titleWidth()).coerceAtLeast(0))
        val titleWidth = width - statusWidth
        val ltr = componentOrientation.isLeftToRight
        title.setBounds(if (ltr) 0 else width - titleWidth, 0, titleWidth, height)
        status?.setBounds(if (ltr) width - statusWidth else 0, 0, statusWidth, height)
    }
}

/**
 * A layered pane whose children overlap: controls float over the image below them.
 *
 * JLayeredPane decides whether its children may overlap only when one is added, from the layer
 * it has by then, and setLayer() never asks again. Children added first and layered afterwards
 * leave it believing nothing overlaps, so a repaint of the image paints straight over the floating
 * controls, which then reappear only where the pointer makes them repaint. Saying so here keeps
 * every repaint going through this pane, in layer order, however the children were added. It
 * also stops the viewport underneath from blitting pixels that include the controls.
 */
internal open class FloatingControlsPane : JLayeredPane() {
    init { isOpaque = false }

    override fun isOptimizedDrawingEnabled(): Boolean = false

    /**
     * Adds [child] on [layer]. Not `add(child, layer)`: from Kotlin a layer constant is an `Int`, so
     * that call picks `add(Component, index)`, which leaves the child on the default layer under the
     * opaque image, and the zoom controls never showed.
     */
    fun addOnLayer(child: Component, layer: Int) {
        setLayer(child, layer)
        add(child)
    }
}

/** How the workspace starts when it is opened on its own, without a capture. */
enum class OcrWorkspaceStart { EMPTY, OPEN_IMAGE, PASTE_IMAGE }
