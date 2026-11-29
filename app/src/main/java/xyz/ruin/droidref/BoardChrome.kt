package xyz.ruin.droidref

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.xiaopo.flying.sticker.StickerView
import com.xiaopo.flying.sticker.StickerViewModel
import com.xiaopo.flying.sticker.StickerViewModel.DrawOn
import com.xiaopo.flying.sticker.StickerViewModel.Tool
import com.xiaopo.flying.sticker.ink.Brush
import xyz.ruin.droidref.ui.BarSlider
import xyz.ruin.droidref.ui.BrushPreviewView
import xyz.ruin.droidref.ui.ColorPanel
import xyz.ruin.droidref.ui.LoupeView
import xyz.ruin.droidref.ui.SwatchView
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The redesign's chrome around the board (droid#30/#33): top bar, tools, side bar or dock,
 * selection and crop bars, and the Actions, Brush and Colour panels. File work goes through [Host].
 */
class BoardChrome(
    private val activity: MainActivity,
    private val root: View,
    private val vm: StickerViewModel,
    private val stickerView: StickerView,
    private val host: Host
) {
    interface Host {
        fun newBoard()
        fun openBoard()
        fun save()
        fun saveAs()
        fun exportPureRef()
        fun exportPng()
        fun pickImages()
        /** Pastes the clipboard's images, centred on [at] (board view coordinates) if given. */
        fun pasteImages(at: PointF? = null)
        fun addFromLink()
        fun takePhoto()
        fun applyAllCrops()
    }

    private val dp = activity.resources.displayMetrics.density
    private val owner: LifecycleOwner = activity
    private fun <T : View> v(id: Int): T = root.findViewById(id)
    private fun <T : View> vOrNull(id: Int): T? = root.findViewById(id)

    val isTablet = vOrNull<View>(R.id.sideBar) != null

    private val topBar = v<View>(R.id.topBar)
    private val cropHeader = v<View>(R.id.cropHeader)
    private val selectionBar = v<View>(R.id.selectionBar)
    private val cropBar = v<View>(R.id.cropBar)
    private val panelActions = v<View>(R.id.panelActions)
    private val panelBrushes = v<View>(R.id.panelBrushes)
    private val panelColor = v<View>(R.id.panelColor)
    private val toolDock = vOrNull<View>(R.id.toolDock)
    private val sideBar = vOrNull<View>(R.id.sideBar)
    private val sideBarBrush = vOrNull<View>(R.id.sideBarBrush)
    private val sliderReadout = vOrNull<TextView>(R.id.sliderReadout)
    private val buttonShowUi = v<View>(R.id.buttonShowUi)
    private val swatch = v<SwatchView>(R.id.toolColorSwatch)
    private val colorPanel = ColorPanel(activity, panelColor, vm) { setColor(it) }

    private var uiHidden = false
    private var savedRevision = 0
    private var actionsTab = R.id.tabBoard
    private var eyedropping = false
    private var loupe: LoupeView? = null
    private var eyedropperBitmap: Bitmap? = null

    private val panels get() = listOf(panelActions, panelBrushes, panelColor)

    fun setup() {
        v<View>(R.id.buttonBoards).setOnClickListener { showBoardsMenu(it) }
        v<View>(R.id.buttonActions).setOnClickListener { togglePanel(panelActions) }
        v<View>(R.id.buttonAddImage).setOnClickListener { host.pickImages() }
        vOrNull<View>(R.id.buttonFit)?.setOnClickListener { fitAll() }
        v<View>(R.id.buttonUndo).setOnClickListener { vm.undoLast() }
        v<View>(R.id.buttonRedo).setOnClickListener { vm.redoLast() }
        v<View>(R.id.buttonHideUi).setOnClickListener { setUiHidden(true) }
        buttonShowUi.setOnClickListener { setUiHidden(false) }

        v<View>(R.id.buttonToolArrange).setOnClickListener { selectTool(Tool.ARRANGE) }
        v<View>(R.id.buttonToolDraw).setOnClickListener {
            if (vm.tool.value == Tool.DRAW) togglePanel(panelBrushes) else selectTool(Tool.DRAW)
        }
        v<View>(R.id.buttonToolErase).setOnClickListener {
            if (vm.tool.value == Tool.ERASE) togglePanel(panelBrushes) else selectTool(Tool.ERASE)
        }
        v<View>(R.id.buttonToolColor).setOnClickListener { togglePanel(panelColor) }

        setupSelectionBar()
        setupCrop()
        setupBrushes()
        setupSliders()
        setupActionsTabs()
        vOrNull<View>(R.id.buttonEyedropper)?.setOnClickListener { startEyedropper() }
        v<View>(R.id.colorEyedropper).setOnClickListener { closePanels(); startEyedropper() }

        vm.handlingSticker.observe(owner) { refresh() }
        vm.tool.observe(owner) { refresh() }
        vm.isCropActive.observe(owner) { refresh() }
        vm.inkColor.observe(owner) { swatch.color = it }
        vm.undo.canUndo.observe(owner) { v<View>(R.id.buttonUndo).isEnabled = it }
        vm.undo.canRedo.observe(owner) { v<View>(R.id.buttonRedo).isEnabled = it }
        vm.undo.revision.observe(owner) { refreshTitle() }
        vm.onEmptyBoardLongPress = { x, y -> showBoardPressMenu(x, y) }
        vm.onStylusSeen = {
            Toast.makeText(activity, "Stylus found: it draws, fingers pan and zoom. Change in Actions › Prefs.", Toast.LENGTH_LONG).show()
            refreshBrushOptions()
        }
        refresh()
    }

    // ---- State ---------------------------------------------------------------------------------

    /** Re-reads everything that depends on the tool, selection and crop state. */
    fun refresh() {
        val tool = vm.tool.value ?: Tool.ARRANGE
        val cropping = vm.isCropActive.value == true
        val selected = vm.handlingSticker.value != null
        v<View>(R.id.buttonToolArrange).isActivated = tool == Tool.ARRANGE
        v<View>(R.id.buttonToolDraw).isActivated = tool == Tool.DRAW
        v<View>(R.id.buttonToolErase).isActivated = tool == Tool.ERASE

        val chrome = !uiHidden
        topBar.visibility = if (chrome && !cropping) View.VISIBLE else View.GONE
        cropHeader.visibility = if (chrome && cropping) View.VISIBLE else View.GONE
        cropBar.visibility = if (chrome && cropping) View.VISIBLE else View.GONE
        toolDock?.visibility = if (chrome && !cropping) View.VISIBLE else View.GONE
        sideBar?.visibility = if (chrome && !cropping) View.VISIBLE else View.GONE
        sideBarBrush?.visibility = if (tool != Tool.ARRANGE) View.VISIBLE else View.GONE
        val sheetOpen = !isTablet && panels.any { it.visibility == View.VISIBLE }
        selectionBar.visibility =
            if (chrome && !cropping && selected && tool == Tool.ARRANGE && !sheetOpen) View.VISIBLE else View.GONE
        buttonShowUi.visibility = if (uiHidden) View.VISIBLE else View.GONE
        if (uiHidden || cropping) closePanels()
        // The selection's handles only make sense while arranging (or cropping).
        stickerView.setShowHandles(tool == Tool.ARRANGE)
        refreshCropChips()
        refreshTitle()
        stickerView.invalidate()
    }

    private fun refreshTitle() {
        val name = vOrNull<TextView>(R.id.textBoardName) ?: return
        name.text = boardTitle()
        val state = vOrNull<TextView>(R.id.textSaveState) ?: return
        val edited = (vm.undo.revision.value ?: 0) != savedRevision
        state.text = when {
            vm.currentFileName == null && vm.stickers.value!!.isEmpty() && !vm.hasInk() -> ""
            vm.currentFileName == null -> "·  Not saved"
            edited -> "·  Edited"
            else -> "·  Saved"
        }
    }

    fun boardTitle(): String = vm.boardName ?: vm.currentFileName?.substringBeforeLast('.') ?: "Untitled board"

    /** True if the board changed since it was last saved or opened. */
    fun isEdited() = (vm.undo.revision.value ?: 0) != savedRevision

    /** Call after a board is saved or opened: it now has no unsaved changes. */
    fun markSaved() {
        savedRevision = vm.undo.revision.value ?: 0
        refresh()
    }

    private fun selectTool(tool: Tool) {
        vm.tool.value = tool
        closePanels()
        if (tool != Tool.ARRANGE && vm.drawOn.value == DrawOn.SELECTED_IMAGE && vm.handlingSticker.value == null) {
            vm.drawOn.value = DrawOn.BOARD
            refreshBrushOptions()
        }
    }

    private fun fitAll() = vm.fitAll(stickerView.width, stickerView.height)

    // ---- Panels --------------------------------------------------------------------------------

    private fun togglePanel(panel: View) {
        val open = panel.visibility != View.VISIBLE
        closePanels()
        if (open) {
            if (panel === panelActions) showActionsTab(actionsTab)
            if (panel === panelColor) colorPanel.onOpen()
            if (panel === panelBrushes) refreshBrushOptions()
            panel.visibility = View.VISIBLE
        }
        v<View>(R.id.buttonActions).isActivated = panelActions.visibility == View.VISIBLE
        refresh()
    }

    fun closePanels(): Boolean {
        val wasOpen = panels.any { it.visibility == View.VISIBLE }
        panels.forEach { it.visibility = View.GONE }
        v<View>(R.id.buttonActions).isActivated = false
        if (wasOpen) colorPanel.onClose()
        return wasOpen
    }

    /** Handles Back: closes a panel or leaves crop mode first. Returns true if it did something. */
    fun onBack(): Boolean {
        if (eyedropping) { stopEyedropper(); return true }
        if (closePanels()) { refresh(); return true }
        if (vm.isCropActive.value == true) { vm.cancelCrop(); return true }
        if (uiHidden) { setUiHidden(false); return true }
        return false
    }

    /**
     * Sees every touch first: a tap outside an open panel closes it (and is swallowed), four
     * fingers bring a hidden interface back, and the eyedropper takes over while active.
     */
    fun dispatchTouch(event: MotionEvent): Boolean {
        if (eyedropping) return handleEyedropper(event)
        if (uiHidden && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount >= 4) {
            setUiHidden(false)
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val open = panels.firstOrNull { it.visibility == View.VISIBLE } ?: return false
            if (!hit(open, event) && !hit(topBar, event) && toolDock?.let { hit(it, event) } != true) {
                closePanels()
                refresh()
                return true
            }
        }
        return false
    }

    private fun hit(view: View, event: MotionEvent): Boolean {
        if (view.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        return event.rawX >= loc[0] && event.rawX < loc[0] + view.width && event.rawY >= loc[1] && event.rawY < loc[1] + view.height
    }

    private fun setUiHidden(hidden: Boolean) {
        uiHidden = hidden
        if (hidden) {
            Toast.makeText(activity, "Tap with four fingers, or the eye, to bring the interface back", Toast.LENGTH_SHORT).show()
        }
        refresh()
    }

    private var boardPressMenu: PopupWindow? = null

    /** Holding a finger on empty board offers Paste there; the images land under the finger. */
    private fun showBoardPressMenu(x: Float, y: Float) {
        boardPressMenu?.dismiss()
        stickerView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val at = PointF(x, y)
        val content = LinearLayout(activity).apply {
            setBackgroundResource(R.drawable.bg_popover)
            val pad = (4 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            elevation = 6 * dp
        }
        val popup = PopupWindow(content, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false).apply {
            isOutsideTouchable = true
            elevation = 6 * dp
            setBackgroundDrawable(null)
        }
        content.addView(TextView(activity, null, 0, R.style.BarTextButton).apply {
            text = "Paste"
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_paste, 0, 0, 0)
            compoundDrawablePadding = (8 * dp).toInt()
            setOnClickListener {
                popup.dismiss()
                host.pasteImages(at)
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (44 * dp).toInt()))
        content.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val loc = IntArray(2).also { stickerView.getLocationOnScreen(it) }
        val gap = (24 * dp).toInt()
        val left = (loc[0] + x - content.measuredWidth / 2f).toInt().coerceAtLeast(loc[0])
        // Above the finger so it stays visible; below it when there's no room at the top.
        var top = (loc[1] + y).toInt() - content.measuredHeight - gap
        if (top < loc[1]) top = (loc[1] + y).toInt() + gap
        popup.showAtLocation(stickerView, Gravity.NO_GRAVITY, left, top)
        boardPressMenu = popup
    }

    private fun showBoardsMenu(anchor: View) {
        val menu = PopupMenu(activity, anchor)
        menu.menu.add(0, 1, 0, "New board")
        menu.menu.add(0, 2, 1, "Open board… (.ref or PureRef .pur)")
        menu.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> host.newBoard()
                2 -> host.openBoard()
            }
            true
        }
        menu.show()
    }

    // ---- Selection bar -------------------------------------------------------------------------

    private fun setupSelectionBar() {
        v<View>(R.id.selFlipH).setOnClickListener { vm.flipCurrentStickerRecorded(StickerView.FLIP_HORIZONTALLY) }
        v<View>(R.id.selFlipV).setOnClickListener { vm.flipCurrentStickerRecorded(StickerView.FLIP_VERTICALLY) }
        v<View>(R.id.selCrop).setOnClickListener { vm.beginCrop() }
        v<View>(R.id.selStraighten).setOnClickListener { vm.straightenCurrentSticker() }
        v<View>(R.id.selResetSize).setOnClickListener { vm.resetCurrentStickerSize() }
        v<View>(R.id.selDuplicate).setOnClickListener { vm.duplicateCurrentSticker() }
        v<View>(R.id.selDrawOn).setOnClickListener {
            vm.drawOn.value = DrawOn.SELECTED_IMAGE
            selectTool(Tool.DRAW)
            refreshBrushOptions()
            Toast.makeText(activity, "Drawing on the selected image", Toast.LENGTH_SHORT).show()
        }
        v<View>(R.id.selDelete).setOnClickListener { vm.deleteCurrentSticker() }
    }

    // ---- Crop ----------------------------------------------------------------------------------

    private val aspectChips get() = mapOf(
        R.id.aspectFree to null as Float?,
        R.id.aspectOriginal to -1f, // resolved per image
        R.id.aspect1x1 to 1f,
        R.id.aspect4x3 to 4f / 3f,
        R.id.aspect16x9 to 16f / 9f,
        R.id.aspect3x4 to 3f / 4f
    )
    private var chosenAspect = R.id.aspectFree

    private fun setupCrop() {
        v<View>(R.id.cropCancel).setOnClickListener { vm.cancelCrop() }
        v<View>(R.id.cropDone).setOnClickListener { vm.finishCrop() }
        v<View>(R.id.cropRotate90).setOnClickListener { vm.rotateCurrentSticker90() }
        v<View>(R.id.cropReset).setOnClickListener {
            vm.resetCurrentStickerCropping()
            chosenAspect = R.id.aspectFree
            vm.setCropAspect(null)
            refreshCropChips()
        }
        for ((id, aspect) in aspectChips) {
            v<View>(id).setOnClickListener {
                chosenAspect = id
                vm.setCropAspect(if (aspect == -1f) vm.originalAspect() else aspect)
                refreshCropChips()
            }
        }
    }

    private fun refreshCropChips() {
        if (vm.isCropActive.value != true) chosenAspect = R.id.aspectFree
        for (id in aspectChips.keys) v<View>(id).isActivated = id == chosenAspect
    }

    // ---- Brushes and sliders -------------------------------------------------------------------

    private fun setupBrushes() {
        val list = v<LinearLayout>(R.id.brushList)
        list.removeAllViews()
        for (brush in Brush.entries) {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_brush_card)
                setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
                tag = brush
                setOnClickListener {
                    vm.brush.value = brush
                    refreshBrushOptions()
                }
            }
            card.addView(TextView(activity).apply {
                text = brush.label
                setTextColor(ContextCompat.getColor(activity, R.color.text))
                textSize = if (isTablet) 13f else 12f
            })
            card.addView(BrushPreviewView(activity, brush), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (26 * dp).toInt()))
            val lp = if (isTablet) {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (2 * dp).toInt() }
            } else {
                LinearLayout.LayoutParams((96 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = (8 * dp).toInt() }
            }
            list.addView(card, lp)
        }
        v<View>(R.id.segDrawOnBoard).setOnClickListener { vm.drawOn.value = DrawOn.BOARD; refreshBrushOptions() }
        v<View>(R.id.segDrawOnImage).setOnClickListener {
            if (vm.handlingSticker.value == null) {
                Toast.makeText(activity, "Select an image first (Arrange, then tap it)", Toast.LENGTH_SHORT).show()
            } else {
                vm.drawOn.value = DrawOn.SELECTED_IMAGE
            }
            refreshBrushOptions()
        }
        v<BarSlider>(R.id.sliderStreamline).apply {
            setAccentFill(true)
            value = vm.streamline.value!! / 0.9f
            onChange = { value, _ -> vm.streamline.value = value * 0.9f }
        }
        v<SwitchCompat>(R.id.switchFingersDraw).setOnCheckedChangeListener { _, checked ->
            vm.fingersDraw.value = checked
            refreshBrushOptions()
        }
        refreshBrushOptions()
    }

    fun refreshBrushOptions() {
        val list = v<LinearLayout>(R.id.brushList)
        for (i in 0 until list.childCount) list.getChildAt(i).isActivated = list.getChildAt(i).tag == vm.brush.value
        v<View>(R.id.segDrawOnBoard).isActivated = vm.drawOn.value == DrawOn.BOARD
        v<View>(R.id.segDrawOnImage).isActivated = vm.drawOn.value == DrawOn.SELECTED_IMAGE
        val fingers = vm.fingersDraw.value == true
        v<SwitchCompat>(R.id.switchFingersDraw).let { if (it.isChecked != fingers) it.isChecked = fingers }
        vOrNull<TextView>(R.id.brushHint)?.text = if (fingers) "Fingers draw · two fingers pan" else "Stylus draws · fingers pan"
    }

    /** Brush sizes 1..80 px, finer at the small end. */
    private fun sizeFor(value: Float) = 1f + 79f * value * value
    private fun valueForSize(size: Float) = sqrt(((size - 1f) / 79f).coerceIn(0f, 1f))

    private fun setupSliders() {
        val size = v<BarSlider>(R.id.sliderSize)
        val opacity = v<BarSlider>(R.id.sliderOpacity)
        size.value = valueForSize(vm.brushSize.value!!)
        opacity.value = vm.brushOpacity.value!!
        size.onChange = { value, done ->
            vm.brushSize.value = sizeFor(value)
            showSliderReadout("${vm.brushSize.value!!.roundToInt()} px", done)
        }
        opacity.onChange = { value, done ->
            vm.brushOpacity.value = value.coerceAtLeast(0.05f)
            showSliderReadout("${(vm.brushOpacity.value!! * 100).roundToInt()}%", done)
        }
        refreshSliderValues()
    }

    private fun showSliderReadout(text: String, done: Boolean) {
        refreshSliderValues()
        val readout = sliderReadout ?: return
        readout.text = text
        val dot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(vm.inkColor.value!!)
            alpha = (vm.brushOpacity.value!! * 255).toInt()
            val d = vm.brushSize.value!!.coerceIn(4f, 24f * dp)
            setSize(d.toInt(), d.toInt())
        }
        readout.setCompoundDrawablesWithIntrinsicBounds(dot, null, null, null)
        readout.visibility = if (done) View.GONE else View.VISIBLE
    }

    private fun refreshSliderValues() {
        vOrNull<TextView>(R.id.sizeValue)?.text = "${vm.brushSize.value!!.roundToInt()} px"
        vOrNull<TextView>(R.id.opacityValue)?.text = "${(vm.brushOpacity.value!! * 100).roundToInt()}%"
    }

    private fun setColor(color: Int) {
        vm.inkColor.value = color
        if (vm.tool.value == Tool.ARRANGE) vm.tool.value = Tool.DRAW
    }

    // ---- Actions panel -------------------------------------------------------------------------

    private val tabs = listOf(R.id.tabAdd, R.id.tabBoard, R.id.tabInk, R.id.tabShare, R.id.tabPrefs)

    private fun setupActionsTabs() {
        for (id in tabs) v<View>(id).setOnClickListener { showActionsTab(id) }
    }

    private fun showActionsTab(id: Int) {
        actionsTab = id
        for (t in tabs) v<View>(t).isActivated = t == id
        val content = v<LinearLayout>(R.id.actionsContent)
        content.removeAllViews()
        val done = { closePanels(); refresh() }
        when (id) {
            R.id.tabAdd -> {
                row(content, R.drawable.ic_photo, "Photos", "Pick one or more images") { done(); host.pickImages() }
                row(content, R.drawable.ic_paste, "Paste", "Images or image links from the clipboard") { done(); host.pasteImages() }
                row(content, R.drawable.ic_link, "From link", "Download an image from a web address") { done(); host.addFromLink() }
                row(content, R.drawable.ic_camera, "Camera", "Take a photo") { done(); host.takePhoto() }
            }
            R.id.tabBoard -> {
                row(content, R.drawable.ic_reset_view, "Reset view", "Back to 100% at the origin") { vm.resetView(); done() }
                row(content, R.drawable.ic_fit, "Fit all images", "Show every image on screen") { fitAll(); done() }
                switchRow(content, R.drawable.ic_lock_images, "Lock images", "Gestures only pan and zoom the board", vm.isLocked.value == true) { vm.isLocked.value = it }
                switchRow(content, R.drawable.ic_rotate_with_two_fingers, "Rotate with two fingers", "Off keeps images upright while scaling", vm.rotationEnabled.value == true) { vm.rotationEnabled.value = it }
                switchRow(content, R.drawable.ic_show_ink, "Show ink", "Hide drawings to see the references clean", vm.showInk.value == true) {
                    vm.showInk.value = it
                    stickerView.invalidate()
                }
                divider(content)
                row(content, R.drawable.ic_apply_all_crops, "Apply all crops", "Trims every image to its crop for good. Saves space.") { done(); host.applyAllCrops() }
                row(content, R.drawable.ic_clear_all_ink, "Clear all ink", "Images stay. Undo can bring it back.", danger = true) {
                    vm.clearAllInk()
                    stickerView.invalidate()
                    done()
                }
            }
            R.id.tabInk -> {
                switchRow(content, R.drawable.ic_draw, "Fingers draw", "Off: only a stylus draws; fingers pan and zoom", vm.fingersDraw.value == true) {
                    vm.fingersDraw.value = it
                    refreshBrushOptions()
                }
                sliderRow(content, "Streamline", "Smooths shaky lines", vm.streamline.value!! / 0.9f) { vm.streamline.value = it * 0.9f }
                row(content, R.drawable.ic_draw, "Brushes", "Choose the brush, size and opacity") {
                    closePanels()
                    selectTool(Tool.DRAW)
                    togglePanel(panelBrushes)
                }
            }
            R.id.tabShare -> {
                row(content, R.drawable.ic_save, "Save", "Save this board") { done(); host.save() }
                row(content, R.drawable.ic_save, "Save as…", "Save under a new name") { done(); host.saveAs() }
                row(content, R.drawable.ic_export, "Export PureRef (.pur)", "Opens in PureRef 1.x and 2.x. Ink isn't included.") { done(); host.exportPureRef() }
                row(content, R.drawable.ic_export, "Export PNG", "The whole board, with ink, as one image") { done(); host.exportPng() }
            }
            R.id.tabPrefs -> {
                switchRow(content, R.drawable.ic_draw, "Fingers draw", "Off: fingers only pan and zoom, a stylus draws", vm.fingersDraw.value == true) {
                    vm.fingersDraw.value = it
                    refreshBrushOptions()
                }
                switchRow(content, R.drawable.ic_reset_size, "Size readout", "Show size and angle under the selected image", readoutOn) {
                    readoutOn = it
                    stickerView.setShowReadout(it)
                }
            }
        }
    }

    private var readoutOn = true

    private fun row(parent: LinearLayout, icon: Int, title: String, subtitle: String?, danger: Boolean = false, onClick: () -> Unit) {
        parent.addView(rowView(icon, title, subtitle, danger, null).apply { setOnClickListener { onClick() } })
    }

    private fun switchRow(parent: LinearLayout, icon: Int, title: String, subtitle: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
        val sw = SwitchCompat(activity).apply {
            isChecked = checked
            isClickable = false
            isFocusable = false
        }
        parent.addView(rowView(icon, title, subtitle, false, sw).apply {
            setOnClickListener {
                sw.isChecked = !sw.isChecked
                onToggle(sw.isChecked)
            }
        })
    }

    private fun sliderRow(parent: LinearLayout, title: String, subtitle: String, value: Float, onChange: (Float) -> Unit) {
        val slider = BarSlider(activity, null).apply {
            this.value = value
            setAccentFill(true)
            this.onChange = { v, _ -> onChange(v) }
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((48 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
        }
        box.addView(TextView(activity).apply { text = title; setTextAppearance(R.style.MenuTitle) })
        box.addView(TextView(activity).apply { text = subtitle; setTextAppearance(R.style.MenuSubtitle) })
        box.addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (36 * dp).toInt()))
        parent.addView(box)
    }

    private fun divider(parent: LinearLayout) {
        parent.addView(View(activity).apply { setBackgroundColor(ContextCompat.getColor(activity, R.color.hairline)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * dp).toInt()).apply {
                topMargin = (6 * dp).toInt(); bottomMargin = (6 * dp).toInt()
            })
    }

    private fun rowView(icon: Int, title: String, subtitle: String?, danger: Boolean, end: View?): View {
        val row = LinearLayout(activity, null, 0, R.style.MenuRow).apply {
            minimumHeight = (52 * dp).toInt()
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            setBackgroundResource(R.drawable.bg_icon_button)
            isClickable = true
        }
        val tint = ContextCompat.getColor(activity, if (danger) R.color.danger else R.color.icon)
        row.addView(ImageView(activity).apply {
            setImageResource(icon)
            setColorFilter(tint)
        }, LinearLayout.LayoutParams((24 * dp).toInt(), (24 * dp).toInt()).apply { marginEnd = (14 * dp).toInt() })
        val texts = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(activity).apply {
            text = title
            setTextAppearance(R.style.MenuTitle)
            if (danger) setTextColor(tint)
        })
        if (subtitle != null) texts.addView(TextView(activity).apply {
            text = subtitle
            setTextAppearance(R.style.MenuSubtitle)
            if (danger) setTextColor(ContextCompat.getColor(activity, R.color.danger_secondary))
        })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (end != null) row.addView(end)
        return row
    }

    // ---- Eyedropper ----------------------------------------------------------------------------

    /** Next touch on the board picks a colour from what's drawn there. */
    private fun startEyedropper() {
        val w = stickerView.width
        val h = stickerView.height
        if (w <= 0 || h <= 0) return
        // Snapshot the board without the selection so its outline can't be picked.
        val selected = vm.handlingSticker.value
        vm.handlingSticker.value = null
        stickerView.handlingSticker = null
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        stickerView.draw(Canvas(bmp))
        vm.handlingSticker.value = selected
        eyedropperBitmap = bmp
        eyedropping = true
        vOrNull<View>(R.id.buttonEyedropper)?.isActivated = true
        Toast.makeText(activity, "Touch the board to pick a colour", Toast.LENGTH_SHORT).show()
    }

    private fun stopEyedropper() {
        eyedropping = false
        eyedropperBitmap?.recycle()
        eyedropperBitmap = null
        loupe?.let { (root as ViewGroup).removeView(it) }
        loupe = null
        vOrNull<View>(R.id.buttonEyedropper)?.isActivated = false
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun handleEyedropper(event: MotionEvent): Boolean {
        val bmp = eyedropperBitmap ?: return false
        val loc = IntArray(2)
        stickerView.getLocationOnScreen(loc)
        val x = (event.rawX - loc[0]).toInt().coerceIn(0, bmp.width - 1)
        val y = (event.rawY - loc[1]).toInt().coerceIn(0, bmp.height - 1)
        val picked = bmp.getPixel(x, y) or 0xFF000000.toInt()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val l = loupe ?: LoupeView(activity).also {
                    loupe = it
                    (root as ViewGroup).addView(it, ViewGroup.LayoutParams((104 * dp).toInt(), (104 * dp).toInt()))
                }
                l.previous = vm.inkColor.value!!
                l.current = picked
                l.x = event.rawX - loc[0] - l.width / 2f
                l.y = event.rawY - loc[1] - l.height - 40 * dp
            }
            MotionEvent.ACTION_UP -> {
                vm.inkColor.value = picked
                colorPanel.addRecent(picked)
                stopEyedropper()
            }
            MotionEvent.ACTION_CANCEL -> stopEyedropper()
        }
        return true
    }

    companion object {
        fun colorName(color: Int) = String.format("#%06X", 0xFFFFFF and color)
    }
}
