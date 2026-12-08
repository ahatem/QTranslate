package com.github.ahatem.qtranslate.ui.swing.main.selector

import com.formdev.flatlaf.FlatClientProperties
import com.formdev.flatlaf.util.UIScale
import com.github.ahatem.qtranslate.core.main.domain.model.ServiceInfo
import com.github.ahatem.qtranslate.core.settings.data.Density
import com.github.ahatem.qtranslate.core.settings.data.ServiceSelectorAppearance
import com.github.ahatem.qtranslate.core.settings.data.ServiceSelectorStyle
import com.github.ahatem.qtranslate.api.plugin.ServiceRole
import com.github.ahatem.qtranslate.ui.swing.main.layout.ChromeButtons
import com.github.ahatem.qtranslate.ui.swing.main.layout.DensityAware
import com.github.ahatem.qtranslate.ui.swing.shared.icon.IconManager
import com.github.ahatem.qtranslate.ui.swing.shared.widgets.Renderable
import java.awt.*
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.*
import com.github.ahatem.qtranslate.ui.swing.shared.icon.Icons

class TranslatorSelector(
    private val iconManager: IconManager,
    private val onServiceSelected: (ServiceRole, String) -> Unit,
    private val onConfigureService: (String) -> Unit = {}
) : JPanel(CardLayout()), Renderable<TranslatorSelectorState>, DensityAware {
    private companion object { const val CLASSIC = "classic"; const val ENHANCED = "enhanced" }

    private var state = TranslatorSelectorState(emptyList(), null, false)
    private var activeServiceId: String? = null
    /** True while the strip shows icons only: compact toolbar buttons packed at the start. */
    private var iconsOnly = false

    // Classic keeps the original QTranslate's adjacent bottom tabs, with complete labels and
    // a single adaptive overflow menu for today's larger plugin set.
    private val serviceStrip = object : JPanel(StretchTabsLayout()) {
        override fun paintChildren(g: Graphics) {
            super.paintChildren(g)
            // Icon-only tabs are separate toolbar buttons, so no divider is drawn between them.
            if (iconsOnly) return
            val segments = components.sortedBy { it.x }
            val oldColor = g.color
            g.color = UIManager.getColor("Component.borderColor") ?: Color.GRAY
            val inset = UIScale.scale(4)
            segments.drop(1).forEach { segment ->
                g.drawLine(segment.x, inset, segment.x, height - inset - 1)
            }
            g.color = oldColor
        }
    }.apply { isOpaque = false }
    private var activeButton: JToggleButton? = null
    private var stripButtons: List<JToggleButton> = emptyList()
    private val overflowMenu = JButton().apply {
        putClientProperty(FlatClientProperties.BUTTON_TYPE, "toolBarButton")
        putClientProperty(FlatClientProperties.STYLE, "arc: 0")
        addActionListener { showOverflowMenu(this) }
    }
    private val configureActive = JButton(iconManager.getIcon(Icons.SETTINGS, 16, 16)).apply {
        putClientProperty(FlatClientProperties.BUTTON_TYPE, "toolBarButton")
        putClientProperty(FlatClientProperties.STYLE, "arc: 0")
        addActionListener { activeServiceId?.let(onConfigureService) }
    }
    private val classic = JPanel(BorderLayout(UIScale.scale(6), 0)).apply {
        isOpaque = false
        add(serviceStrip, BorderLayout.CENTER)
        add(configureActive, BorderLayout.LINE_END)
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = fitClassicButtons()
        })
    }
    private val enhanced = JPanel(GridLayout(1, 0, 8, 0)).apply { isOpaque = false }

    /**
     * The density of the strip's buttons. Comfortable leaves their margin to the theme; compact
     * packs them closer. Applied again to every button a rebuild creates.
     */
    override var density: Density = Density.COMFORTABLE
        set(value) {
            if (field == value) return
            field = value
            styleChromeButtons()
            fitClassicButtons()
            revalidate(); repaint()
        }

    init {
        isOpaque = false; add(classic, CLASSIC); add(enhanced, ENHANCED)
    }

    private fun styleChromeButtons() {
        ChromeButtons.apply(overflowMenu, density, ChromeButtons.Role.TAB)
        ChromeButtons.apply(configureActive, density, ChromeButtons.Role.TAB)
        stripButtons.forEach {
            // An icon-only tab is a plain toolbar button; the others are segments of the strip.
            ChromeButtons.apply(it, density, if (iconsOnly) ChromeButtons.Role.ICON else ChromeButtons.Role.TAB)
        }
    }

    override fun render(state: TranslatorSelectorState) {
        this.state = state
        serviceStrip.componentOrientation = componentOrientation
        // The overflow button and the gear are the two controls this widget words itself; the
        // chevron stays here rather than in the translation file, where it would be a decoration
        // translators have to keep copying.
        overflowMenu.text = "${state.strings.moreButton} ▾"
        overflowMenu.toolTipText = state.strings.allServicesTooltip
        configureActive.toolTipText = state.strings.configureActiveTooltip
        if (state.style == ServiceSelectorStyle.CLASSIC) rebuildClassic() else rebuildEnhanced()
        // Rebuilt children start left to right; hand them the window's direction so the gear, the
        // combo arrows and the icons mirror with everything else.
        serviceStrip.applyComponentOrientation(componentOrientation)
        enhanced.applyComponentOrientation(componentOrientation)
        (layout as CardLayout).show(this, if (state.style == ServiceSelectorStyle.CLASSIC) CLASSIC else ENHANCED)
        revalidate(); repaint()
    }

    private fun rebuildClassic() {
        val services = state.availableTranslators
        val selected = services.find { it.id == state.selectedTranslatorId } ?: services.firstOrNull()
        activeServiceId = selected?.id
        val group = ButtonGroup()
        iconsOnly = state.appearance == ServiceSelectorAppearance.ICONS_ONLY
        serviceStrip.layout = if (iconsOnly) PackedTabsLayout() else StretchTabsLayout()
        val buttons = services.associate { service ->
            val serviceIcon = loadIcon(service)
            service.id to JToggleButton().apply {
                icon = if (state.appearance == ServiceSelectorAppearance.TEXT_ONLY) null else serviceIcon
                text = when (state.appearance) {
                    ServiceSelectorAppearance.ICONS_ONLY -> if (serviceIcon == null) service.name else null
                    else -> service.name
                }
                toolTipText = service.name; isSelected = service.id == selected?.id
                isEnabled = !state.isLoading; isOpaque = false
                putClientProperty(FlatClientProperties.BUTTON_TYPE, "toolBarButton")
                // Text tabs keep the squared, adjacent look. An icon-only tab is a plain FlatLaf
                // toolbar button, with the look and feel's own margin and corners.
                if (!iconsOnly) putClientProperty(FlatClientProperties.STYLE, "arc: 0")
                addActionListener { onServiceSelected(ServiceRole.TRANSLATOR, service.id) }
                addMouseListener(object : MouseAdapter() {
                    override fun mousePressed(e: MouseEvent) { if (SwingUtilities.isRightMouseButton(e)) onConfigureService(service.id) }
                })
            }.also(group::add)
        }
        activeButton = selected?.let { buttons[it.id] }
        stripButtons = services.mapNotNull { buttons[it.id] }
        styleChromeButtons()
        configureActive.isEnabled = !state.isLoading && selected != null
        overflowMenu.isEnabled = !state.isLoading
        fitClassicButtons()
    }

    /**
     * Keep only whole buttons in the row, always in the configured service order — selecting a
     * service must never move it (or anything else) to another position. The active provider is
     * reserved room so it stays visible; everything beyond the row lands in the More menu.
     * Every provider remains in More.
     */
    private fun fitClassicButtons() {
        val width = classic.width
        if (width <= 0) return
        val activeWidth = activeButton?.preferredSize?.width ?: 0
        val room = (width - classic.insets.left - classic.insets.right -
            configureActive.preferredSize.width - UIScale.scale(6)).coerceAtLeast(0)
        val overflow = stripButtons.sumOf { it.preferredSize.width } > room
        val serviceRoom = (room - activeWidth - if (overflow) overflowMenu.preferredSize.width else 0)
            .coerceAtLeast(0)
        val visibleButtons = mutableListOf<AbstractButton>()
        var used = 0
        var filling = true
        for (button in stripButtons) {
            if (button === activeButton) {
                // The active provider keeps its configured slot and reserved room.
                visibleButtons.add(button)
                continue
            }
            if (!filling) continue
            if (used + button.preferredSize.width > serviceRoom) {
                filling = false
                continue
            }
            visibleButtons.add(button)
            used += button.preferredSize.width
        }
        if (overflow) visibleButtons.add(overflowMenu)
        if (serviceStrip.components.toList() != visibleButtons) {
            serviceStrip.removeAll()
            visibleButtons.forEach { serviceStrip.add(it) }
            serviceStrip.applyComponentOrientation(componentOrientation)
        }
        classic.revalidate()
        classic.repaint()
    }

    private fun rebuildEnhanced() {
        enhanced.removeAll()
        listOf(
            ServiceRole.TRANSLATOR to state.strings.translatorRole,
            ServiceRole.DICTIONARY to state.strings.dictionaryRole,
            ServiceRole.TTS to state.strings.voiceRole,
        )
            .forEach { (type, label) ->
                val services = state.availableServices.filter { it.type == type }
                if (services.isNotEmpty()) enhanced.add(createServicePicker(type, label, services))
            }
    }

    private fun createServicePicker(type: ServiceRole, label: String, services: List<ServiceInfo>): JComponent {
        val combo = JComboBox(services.toTypedArray()).apply {
            renderer = ServiceListCellRenderer(iconManager); selectedItem = services.find { it.id == state.selectedServices[type] } ?: services.first()
            isEnabled = !state.isLoading; toolTipText = state.strings.selectServiceTooltip.format(label)
            minimumSize = Dimension(0, preferredSize.height)
            addActionListener { (selectedItem as? ServiceInfo)?.let { onServiceSelected(type, it.id) } }
        }
        val gear = JButton(iconManager.getIcon(Icons.SETTINGS, 16, 16)).apply {
            putClientProperty(FlatClientProperties.BUTTON_TYPE, "toolBarButton"); toolTipText = state.strings.configureServiceTooltip.format(label); isFocusable = false
            ChromeButtons.apply(this, density, ChromeButtons.Role.ICON)
            addActionListener { (combo.selectedItem as? ServiceInfo)?.let { onConfigureService(it.id) } }
        }
        return JPanel(BorderLayout(4, 2)).apply {
            isOpaque = false
            add(JLabel(label), BorderLayout.PAGE_START)
            add(combo)
            add(gear, BorderLayout.LINE_END)
            // Read after the children are added: an empty panel's preferred height is zero.
            minimumSize = Dimension(0, preferredSize.height)
        }
    }

    /** Every service, including the active one, is reachable with one menu selection. */
    private fun showOverflowMenu(anchor: JComponent) {
        if (state.availableTranslators.isEmpty()) return
        val menu = buildOverflowMenu()
        menu.show(anchor, 0, anchor.height)
    }

    internal fun overflowMenuForTest(): JPopupMenu = buildOverflowMenu()

    private fun buildOverflowMenu(): JPopupMenu {
        val menu = JPopupMenu()
        val group = ButtonGroup()
        state.availableTranslators.forEach { service ->
            menu.add(JRadioButtonMenuItem(service.name, loadIcon(service), service.id == activeServiceId).apply {
                isEnabled = !state.isLoading
                addActionListener { onServiceSelected(ServiceRole.TRANSLATOR, service.id) }
                group.add(this)
            })
        }
        return menu
    }

    private fun loadIcon(service: ServiceInfo): Icon? = iconManager.serviceIcon(service)

    /**
     * Whole tabs at their own size, packed from the start of the row and so mirrored in a
     * right-to-left window. Each is at least as wide as it is tall, which makes an icon-only tab a
     * square toolbar button.
     */
    private class PackedTabsLayout : LayoutManager {
        override fun addLayoutComponent(name: String?, comp: Component?) = Unit
        override fun removeLayoutComponent(comp: Component?) = Unit

        private fun width(child: Component) = maxOf(child.preferredSize.width, child.preferredSize.height)

        override fun preferredLayoutSize(parent: Container): Dimension {
            val children = parent.components.filter { it.isVisible }
            val insets = parent.insets
            return Dimension(
                children.sumOf(::width) + insets.left + insets.right,
                (children.maxOfOrNull { it.preferredSize.height } ?: 0) + insets.top + insets.bottom
            )
        }

        override fun minimumLayoutSize(parent: Container): Dimension = preferredLayoutSize(parent)

        override fun layoutContainer(parent: Container) {
            val insets = parent.insets
            val ltr = parent.componentOrientation.isLeftToRight
            val rowHeight = parent.height - insets.top - insets.bottom
            var edge = if (ltr) insets.left else parent.width - insets.right
            parent.components.filter { it.isVisible }.forEach { child ->
                val w = width(child)
                val h = child.preferredSize.height.coerceAtMost(rowHeight)
                val y = insets.top + (rowHeight - h) / 2
                if (ltr) {
                    child.setBounds(edge, y, w, h)
                    edge += w
                } else {
                    edge -= w
                    child.setBounds(edge, y, w, h)
                }
            }
        }
    }

    /** Share spare width between whole tabs; never shrink a label to fill an arbitrary cell. */
    private class StretchTabsLayout : LayoutManager {
        override fun addLayoutComponent(name: String?, comp: Component?) = Unit
        override fun removeLayoutComponent(comp: Component?) = Unit

        override fun preferredLayoutSize(parent: Container): Dimension {
            val children = parent.components.filter { it.isVisible }
            val insets = parent.insets
            return Dimension(
                children.sumOf { it.preferredSize.width } + insets.left + insets.right,
                (children.maxOfOrNull { it.preferredSize.height } ?: 0) + insets.top + insets.bottom
            )
        }

        override fun minimumLayoutSize(parent: Container): Dimension = preferredLayoutSize(parent)

        override fun layoutContainer(parent: Container) {
            val children = parent.components.filter { it.isVisible }
            if (children.isEmpty()) return
            val insets = parent.insets
            val widths = children.map { it.preferredSize.width }.toMutableList()
            val spare = (parent.width - insets.left - insets.right - widths.sum()).coerceAtLeast(0)
            widths.indices.forEach { index ->
                widths[index] += spare / widths.size + if (index < spare % widths.size) 1 else 0
            }
            val height = (parent.height - insets.top - insets.bottom).coerceAtLeast(0)
            var edge = if (parent.componentOrientation.isLeftToRight) insets.left else parent.width - insets.right
            children.forEachIndexed { index, child ->
                if (parent.componentOrientation.isLeftToRight) {
                    child.setBounds(edge, insets.top, widths[index], height)
                    edge += widths[index]
                } else {
                    edge -= widths[index]
                    child.setBounds(edge, insets.top, widths[index], height)
                }
            }
        }
    }
}
