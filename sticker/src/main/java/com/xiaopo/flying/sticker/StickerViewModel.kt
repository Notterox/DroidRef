package com.xiaopo.flying.sticker

import android.annotation.SuppressLint
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.annotation.IntDef
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.xiaopo.flying.sticker.StickerView.Flip
import com.xiaopo.flying.sticker.StickerView.OnStickerAreaTouchListener
import com.xiaopo.flying.sticker.ink.Brush
import com.xiaopo.flying.sticker.ink.InkTarget
import com.xiaopo.flying.sticker.ink.Stroke
import com.xiaopo.flying.sticker.ink.StrokeBuilder
import timber.log.Timber
import kotlin.math.*

open class StickerViewModel :
    ViewModel() {
    var isLocked: MutableLiveData<Boolean> = MutableLiveData(false)
    var mustLockToPan: MutableLiveData<Boolean> = MutableLiveData(false)
    var isCropActive: MutableLiveData<Boolean> = MutableLiveData(false)
    var rotationEnabled: MutableLiveData<Boolean> = MutableLiveData(false)
    var constrained: MutableLiveData<Boolean> = MutableLiveData(false)
    var bringToFrontCurrentSticker = MutableLiveData(true)

    var canvasMatrix: CustomMutableLiveData<ObservableMatrix> = CustomMutableLiveData(ObservableMatrix())

    var stickers: MutableLiveData<ArrayList<Sticker>> = MutableLiveData(ArrayList())
    var icons: MutableLiveData<ArrayList<BitmapStickerIcon>> = MutableLiveData(ArrayList())
    var activeIcons: MutableLiveData<List<BitmapStickerIcon>> = MutableLiveData(ArrayList(4))
    var handlingSticker: MutableLiveData<Sticker?> = MutableLiveData(null)

    var gestureListener: MutableLiveData<GestureListener> = MutableLiveData()

    init {
        gestureListener.value = GestureListener(this)
    }

    var currentFileName: String? = null

    /** The open board in the app's board library (the Boards screen); null while none is open. */
    var boardId: String? = null

    /** Shown in the top bar and saved with the board. */
    var boardName: String? = null

    private val onStickerAreaTouchListener: OnStickerAreaTouchListener? = null

    lateinit var stickerOperationListener: StickerView.OnStickerOperationListener

    private val stickerWorldMatrix = Matrix()
    private val stickerScreenMatrix = Matrix()
    private val moveMatrix = Matrix()
    private val point = FloatArray(2)
    private val currentCenterPoint = PointF()
    private val tmp = FloatArray(2)
    private var pointerId = -1
    private var midPoint = PointF()

    private val DEFAULT_MIN_CLICK_DELAY_TIME = 200
    private var minClickDelayTime = DEFAULT_MIN_CLICK_DELAY_TIME

    //the first point down position
    private var downX = 0f
    private var downY = 0f
    private var downXScaled = 0f
    private var downYScaled = 0f

    private var oldDistance = 0f
    private var oldRotation = 0f
    private var previousRotation = 0f

    private var lastClickTime: Long = 0

    @IntDef(
        ActionMode.NONE,
        ActionMode.DRAG,
        ActionMode.ZOOM_WITH_TWO_FINGER,
        ActionMode.ICON,
        ActionMode.CLICK,
        ActionMode.CANVAS_DRAG,
        ActionMode.CANVAS_ZOOM_WITH_TWO_FINGER
    )
    @kotlin.annotation.Retention(AnnotationRetention.SOURCE)
    annotation class ActionMode {
        companion object {
            const val NONE = 0
            const val DRAG = 1
            const val ZOOM_WITH_TWO_FINGER = 2
            const val ICON = 3
            const val CLICK = 4
            const val CANVAS_DRAG = 5
            const val CANVAS_ZOOM_WITH_TWO_FINGER = 6
        }
    }

    var currentMode = MutableLiveData(ActionMode.NONE)

    var currentIcon: MutableLiveData<BitmapStickerIcon?> = MutableLiveData(null)

    @SuppressLint("ClickableViewAccessibility")
    val onTouchListener = View.OnTouchListener { v, event -> onTouchEvent(v as StickerView, event) }

    fun addSticker(sticker: Sticker) {
        addSticker(sticker, Sticker.Position.CENTER)
    }

    fun addSticker(sticker: Sticker, position: Int) {
        sticker.setCanvasMatrix(canvasMatrix.value!!.getMatrix())
        sticker.recalcFinalMatrix()
        stickers.value!!.add(sticker)
        handlingSticker.value = sticker
        stickerOperationListener.onStickerAdded(sticker, position)
        undo.push(AddStickerCommand(sticker))
    }

    fun resetView() {
        canvasMatrix.value!!.setMatrix(Matrix())
        updateCanvasMatrix()
    }

    fun updateCanvasMatrix() {
        for (i in stickers.value!!.indices) {
            val sticker: Sticker = stickers.value!![i]
            sticker.setCanvasMatrix(canvasMatrix.value!!.getMatrix())
        }
        stickerOperationListener.onInvalidateView()
    }

    fun removeCurrentSticker(): Boolean {
        if (handlingSticker.value != null) {
            return removeSticker(handlingSticker.value!!)
        } else {
            return false
        }
    }

    fun removeSticker(sticker: Sticker): Boolean {
        if (stickers.value!!.contains(sticker)) {
            stickers.value!!.remove(sticker)
            stickerOperationListener.onStickerDeleted(sticker)
            if (handlingSticker.value == sticker) {
                handlingSticker.value = null
            }
            stickerOperationListener.onInvalidateView()
            return true
        } else {
            Timber.d("remove: the sticker is not in this StickerView")
            return false
        }
    }

    fun removeAllStickers() {
        stickers.value?.clear()
        if (handlingSticker.value != null) {
            handlingSticker.value!!.release()
            handlingSticker.value = null
        }
        currentIcon.value = null
        stickerOperationListener.onInvalidateView()
    }

    fun resetCurrentStickerCropping() {
        handlingSticker.value?.let(this::resetStickerCropping)
    }

    private fun resetStickerCropping(sticker: Sticker) {
        if (isLocked.value != true) {
            sticker.setCroppedBounds(RectF(sticker.getRealBounds()))
            stickerOperationListener.onInvalidateView()
        }
    }

    fun resetCurrentStickerZoom() {
        handlingSticker.value?.let(this::resetStickerZoom)
    }

    private fun resetStickerZoom(sticker: Sticker) {
        if (isLocked.value != true) {
            val temp2 = floatArrayOf(sticker.centerPoint.x, sticker.centerPoint.y)
            sticker.matrix.mapPoints(temp2)
            sticker.matrix.reset()
            sticker.matrix.postTranslate(
                temp2[0] - sticker.width / 2f,
                temp2[1] - sticker.height / 2f
            )
            sticker.recalcFinalMatrix()
            stickerOperationListener.onInvalidateView()
        }
    }

    fun resetCurrentStickerRotation() {
        handlingSticker.value?.let(this::resetStickerRotation)
    }

    private fun resetStickerRotation(sticker: Sticker) {
        val rotation = if (sticker.isFlippedVertically) sticker.currentAngle;
            else -sticker.currentAngle
        sticker.matrix.postRotate(rotation, sticker.mappedCenterPoint.x,
            sticker.mappedCenterPoint.y)
        stickerOperationListener.onInvalidateView()
    }


    /**
     * Pans/zooms the board. With [keepSelection] false (locked images) the selection is
     * dropped; otherwise it stays, and a tap selects what's under the finger (see [panBoard]).
     */
    private fun handleCanvasMotion(view: StickerView, event: MotionEvent, keepSelection: Boolean = false): Boolean {
        if (!keepSelection) {
            handlingSticker.value = null
            currentIcon.value = null
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!onTouchDownCanvas(event)) {
                    return false
                }
                pointerId = event.getPointerId(0)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                for (i in 0 until event.pointerCount) {
                    if (event.getPointerId(i) != pointerId) {
                        calculateDown(event)
                        pointerId = event.getPointerId(i)
                        break
                    }
                }
                oldDistance = StickerMath.calculateDistance(event)
                oldRotation = StickerMath.calculateRotation(event)
                midPoint = calculateMidPoint(event)
                stickerWorldMatrix.set(canvasMatrix.value!!.getMatrix())
                currentMode.value = ActionMode.CANVAS_ZOOM_WITH_TWO_FINGER
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    if (event.getPointerId(i) != pointerId) {
                        calculateDown(event)
                        pointerId = event.getPointerId(i)
                        break
                    }
                }
                handleMoveActionCanvas(event)
            }
            MotionEvent.ACTION_UP -> {
                onTouchUpCanvas(event)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (currentMode.value == ActionMode.CANVAS_ZOOM_WITH_TWO_FINGER) {
                    pointerId = -1
                    if (!onTouchDownCanvas(event)) {
                        return false
                    }
                } else {
                    onTouchUpCanvas(event)
                }
            }
        }
        stickerOperationListener.onInvalidateView()
        return true
    }

    /**
     * @param event MotionEvent received from [)][.onTouchEvent]
     */
    protected fun onTouchDownCanvas(event: MotionEvent): Boolean {
        currentMode.value = ActionMode.CANVAS_DRAG
        calculateDown(event)
        if (event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.actionIndex == 0 && event.pointerCount > 1) {
            // The first finger lifted: carry on panning with the one that stays.
            downX = event.getX(1)
            downY = event.getY(1)
        }
        midPoint = calculateMidPoint()
        oldDistance = StickerMath.calculateDistance(midPoint.x, midPoint.y, downX, downY)
        oldRotation = StickerMath.calculateRotation(midPoint.x, midPoint.y, downX, downY)
        stickerWorldMatrix.set(canvasMatrix.value!!.getMatrix())
        return true
    }

    protected fun onTouchUpCanvas(event: MotionEvent) {
        val currentTime = SystemClock.uptimeMillis()
        pointerId = -1
        currentMode.value = ActionMode.NONE
        lastClickTime = currentTime
    }

    protected fun handleMoveActionCanvas(event: MotionEvent) {
        when (currentMode.value) {
            ActionMode.CANVAS_DRAG -> {
                moveMatrix.set(stickerWorldMatrix)
                moveMatrix.postTranslate(event.x - downX, event.y - downY)
                canvasMatrix.value!!.setMatrix(moveMatrix)
                updateCanvasMatrix()
            }
            ActionMode.CANVAS_ZOOM_WITH_TWO_FINGER -> {
                if (event.pointerCount < 2) return
                val newDistance = StickerMath.calculateDistance(event)
                moveMatrix.set(stickerWorldMatrix)
                if (oldDistance > 0f && newDistance > 0f) {
                    moveMatrix.postScale(
                        newDistance / oldDistance, newDistance / oldDistance, midPoint.x,
                        midPoint.y
                    )
                }
                // Two fingers also drag the board: follow their midpoint.
                val mx = (event.getX(0) + event.getX(1)) / 2
                val my = (event.getY(0) + event.getY(1)) / 2
                moveMatrix.postTranslate(mx - midPoint.x, my - midPoint.y)
                canvasMatrix.value!!.setMatrix(moveMatrix)
                updateCanvasMatrix()
            }
        }
    }

    private fun isMovingCanvas(): Boolean {
        return currentMode.value == ActionMode.CANVAS_DRAG || currentMode.value == ActionMode.CANVAS_ZOOM_WITH_TWO_FINGER
    }

    /** What a board-panning gesture started on; a tap (no drag, one finger) selects it. */
    private var panTapTarget: Sticker? = null
    private var panIsTap = false

    /**
     * Called with the view coordinates of a finger held still on empty board (Arrange mode).
     * The press stops counting as a tap, so lifting the finger afterwards changes nothing.
     */
    var onEmptyBoardLongPress: ((Float, Float) -> Unit)? = null
    private val longPressHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val emptyBoardLongPress = Runnable {
        if (panIsTap && panTapTarget == null) {
            panIsTap = false
            onEmptyBoardLongPress?.invoke(downX, downY)
        }
    }

    /**
     * Arrange mode: only the selected image moves. A finger anywhere else pans the board (two
     * zoom it), so a board full of images can't be nudged by accident; a tap selects the image
     * under it, or clears the selection on empty board.
     */
    private fun panBoard(view: StickerView, event: MotionEvent): Boolean {
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> panIsTap = false
            MotionEvent.ACTION_MOVE ->
                if (abs(event.x - downX) > slop || abs(event.y - downY) > slop) panIsTap = false
        }
        val tapped = event.actionMasked == MotionEvent.ACTION_UP && panIsTap
        val handled = handleCanvasMotion(view, event, keepSelection = true)
        if (tapped && isCropActive.value != true) select(panTapTarget)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            panTapTarget = null
            panIsTap = false
        }
        if (!panIsTap) longPressHandler.removeCallbacks(emptyBoardLongPress)
        return handled
    }

    private fun select(sticker: Sticker?) {
        handlingSticker.value = sticker
        currentIcon.value = null
        if (sticker != null) {
            if (bringToFrontCurrentSticker.value == true) {
                stickers.value!!.remove(sticker)
                stickers.value!!.add(sticker)
            }
            stickerOperationListener.onStickerClicked(sticker)
        }
        stickerOperationListener.onInvalidateView()
    }

    /** Called when two fingers tap the board together (undo). */
    var onTwoFingerTap: (() -> Unit)? = null
    private val tapStarts = HashMap<Int, PointF>()
    private var tapPointers = 0
    private var tapValid = false

    /**
     * Watches for a two-finger tap: two fingers down and up again quickly, neither moving
     * much. Returns true on the last finger's lift when that's what happened.
     */
    private fun isTwoFingerTap(view: StickerView, event: MotionEvent): Boolean {
        val i = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tapStarts.clear()
                tapStarts[event.getPointerId(0)] = PointF(event.x, event.y)
                tapPointers = 1
                tapValid = event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                tapPointers = max(tapPointers, event.pointerCount)
                tapStarts[event.getPointerId(i)] = PointF(event.getX(i), event.getY(i))
                if (event.getToolType(i) != MotionEvent.TOOL_TYPE_FINGER) tapValid = false
            }
            MotionEvent.ACTION_MOVE -> if (tapValid) {
                val slop = ViewConfiguration.get(view.context).scaledTouchSlop * 1.5f
                for (p in 0 until event.pointerCount) {
                    val start = tapStarts[event.getPointerId(p)] ?: continue
                    if (hypot(event.getX(p) - start.x, event.getY(p) - start.y) > slop) tapValid = false
                }
            }
            MotionEvent.ACTION_UP -> return tapValid && tapPointers == 2 &&
                event.eventTime - event.downTime < TWO_FINGER_TAP_MS && isCropActive.value != true
            MotionEvent.ACTION_CANCEL -> tapValid = false
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    fun onTouchEvent(view: StickerView, event: MotionEvent): Boolean {
        val tapped = isTwoFingerTap(view, event)
        val handled = dispatchTouch(view, event)
        if (tapped) onTwoFingerTap?.invoke()
        return handled
    }

    private fun dispatchTouch(view: StickerView, event: MotionEvent): Boolean {
        if (tool.value != Tool.ARRANGE && isCropActive.value != true) {
            return handleInkTouch(view, event)
        }
        if (isLocked.value == true) {
            return handleCanvasMotion(view, event)
        }
        if (isMovingCanvas()) {
            return panBoard(view, event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                //                Timber.d("MotionEvent.ACTION_DOWN event__: %s", event.toString());
                if (onStickerAreaTouchListener != null) {
                    onStickerAreaTouchListener.onStickerAreaTouch()
                }
                if (!onTouchDown(view, event)) {
                    if (mustLockToPan.value == true) return false
                    panTapTarget = findHandlingSticker()
                    panIsTap = true
                    longPressHandler.removeCallbacks(emptyBoardLongPress)
                    if (panTapTarget == null && onEmptyBoardLongPress != null && isCropActive.value != true) {
                        longPressHandler.postDelayed(emptyBoardLongPress, ViewConfiguration.getLongPressTimeout().toLong())
                    }
                    return panBoard(view, event)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (currentMode.value == ActionMode.DRAG && mustLockToPan.value != true) {
                // Two fingers move the board, even when the first one landed on the selected
                // image: put the image back where it was and pan/zoom instead.
                gestureSticker?.let {
                    it.setMatrix(Matrix(gestureStart))
                    it.recalcFinalMatrix()
                }
                gestureSticker = null
                panTapTarget = null
                panIsTap = false
                return handleCanvasMotion(view, event, keepSelection = true)
            }
            MotionEvent.ACTION_MOVE -> {
                handleMoveAction(view, event)
            }
            MotionEvent.ACTION_UP -> onTouchUp(view, event)
            MotionEvent.ACTION_POINTER_UP -> if (currentMode.value == ActionMode.ZOOM_WITH_TWO_FINGER && handlingSticker.value != null) {
                stickerOperationListener.onStickerZoomFinished(handlingSticker.value!!)
                if (!onTouchDown(view, event)) {
                    return if (mustLockToPan.value != true) {
                        handleCanvasMotion(view, event, keepSelection = true)
                    } else false
                }
                currentMode.value = ActionMode.DRAG
            } else {
                currentMode.value = ActionMode.NONE
            }
        }
        stickerOperationListener.onInvalidateView()
        return true
    }

    /**
     * @param event MotionEvent received from [)][.onTouchEvent]
     */
    protected fun onTouchDown(view: StickerView, event: MotionEvent): Boolean {
        currentMode.value = ActionMode.DRAG
        calculateDown(event)
        midPoint = StickerMath.calculateMidPoint(handlingSticker.value)
        oldDistance = StickerMath.calculateDistance(midPoint.x, midPoint.y, downX, downY)
        oldRotation = StickerMath.calculateRotation(midPoint.x, midPoint.y, downX, downY)
        currentIcon.value = findCurrentIconTouched()

        // HACK if application logic is really meant to be handled in the ViewModel, how do you
        // communicate from the View to the ViewModel? There can't be a GestureDetector in the
        // ViewModel because it retains the activity's context.
        view.detectIconGesture(event)

        if (currentIcon.value != null) {
            currentMode.value = ActionMode.ICON
            currentIcon.value!!.onActionDown(view, this, event)
            // Timber.d("current_icon: %s", currentIcon.getDrawableName());
        } else {
            // Only the selected image can be dragged; elsewhere the finger pans the board.
            val selected = handlingSticker.value
            if (selected == null || !isInStickerAreaCropped(selected, downX, downY)) {
                currentMode.value = ActionMode.NONE
                return false
            }
        }

       handlingSticker.value?.let {
            stickerWorldMatrix.set(it.getMatrix())
            if (gestureSticker == null) {
                gestureSticker = it
                gestureStart.set(it.getMatrix())
            }
            stickerScreenMatrix.set(it.getFinalMatrix())
            if (bringToFrontCurrentSticker.value == true) {
                stickers.value!!.remove(it)
                stickers.value!!.add(it)
            }
            stickerOperationListener.onStickerTouchedDown(it)
        }
        return currentIcon.value != null || handlingSticker.value != null
    }

    protected fun onTouchUp(view: StickerView, event: MotionEvent) {
        val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop

        val currentTime = SystemClock.uptimeMillis()
        if (currentMode.value == ActionMode.ICON && currentIcon.value != null && handlingSticker.value != null) {
            currentIcon.value!!.onActionUp(view, this, event)
            // Timber.d("current_icon: %s", currentIcon.getDrawableName());
        }
        if (currentMode.value == ActionMode.DRAG && Math.abs(event.x - downX) < touchSlop && Math.abs(
                event.y - downY
            ) < touchSlop && handlingSticker.value != null
        ) {
            currentMode.value = ActionMode.CLICK
                stickerOperationListener.onStickerClicked(handlingSticker.value!!)
            if (currentTime - lastClickTime < minClickDelayTime) {
                stickerOperationListener.onStickerDoubleTapped(handlingSticker.value!!)
            }
        }
        if (currentMode.value == ActionMode.DRAG && handlingSticker.value != null) {
              stickerOperationListener.onStickerDragFinished(handlingSticker.value!!)
        }
        currentMode.value = ActionMode.NONE
        lastClickTime = currentTime
        // One undo step per gesture; crop mode records its own.
        gestureSticker?.let { s ->
            if (isCropActive.value != true && s.matrix != gestureStart && stickers.value!!.contains(s)) {
                val flips = flipsOf(s)
                undo.push(TransformCommand(s, Matrix(gestureStart), Matrix(s.matrix), flips, flips))
            }
        }
        gestureSticker = null
    }

    private var gestureSticker: Sticker? = null
    private val gestureStart = Matrix()

    private fun screenToWorld(vx: Float, vy: Float): PointF {
        val vec = floatArrayOf(vx, vy)
        val a = Matrix()
        canvasMatrix.value!!.invert(a)
        a.mapVectors(vec)
        return PointF(vec[0], vec[1])
    }

    protected fun handleMoveAction(view: StickerView, event: MotionEvent) {
        when (currentMode.value) {
            ActionMode.NONE, ActionMode.CLICK -> {
            }
            ActionMode.DRAG -> if (handlingSticker.value != null) {
                moveMatrix.set(stickerWorldMatrix)
                val vec = screenToWorld(event.x - downX, event.y - downY)
                moveMatrix.postTranslate(vec.x, vec.y)
                handlingSticker.value!!.setMatrix(moveMatrix)
                if (constrained.value == true) {
                    constrainSticker(view, handlingSticker.value!!)
                }
                stickerOperationListener.onStickerMoved(handlingSticker.value!!)
            }
            ActionMode.ZOOM_WITH_TWO_FINGER -> if (handlingSticker.value != null) {
                val newDistance = StickerMath.calculateDistanceScaled(event, canvasMatrix.value!!.getMatrix())
                val newRotation = StickerMath.calculateRotation(event)
                moveMatrix.set(stickerWorldMatrix)
                moveMatrix.postScale(
                    newDistance / oldDistance, newDistance / oldDistance, midPoint.x,
                    midPoint.y
                )
                if (rotationEnabled.value == true) {
                    moveMatrix.postRotate(newRotation - oldRotation, midPoint.x, midPoint.y)
                }
                handlingSticker.value!!.setMatrix(moveMatrix)
            }
            ActionMode.ICON -> if (handlingSticker.value != null && currentIcon.value != null) {
                currentIcon.value!!.onActionMove(view, this, event)
            }
        }
    }

    fun zoomAndRotateCurrentSticker(event: MotionEvent) {
        zoomAndRotateSticker(handlingSticker.value, event)
    }

    fun zoomAndRotateSticker(sticker: Sticker?, event: MotionEvent) {
        if (sticker != null) {
            val temp = floatArrayOf(event.x, event.y)
            val a = Matrix()
            canvasMatrix.value!!.invert(a)
            a.mapPoints(temp)
            val temp2 = floatArrayOf(sticker.centerPointCropped.x, sticker.centerPointCropped.y)
            stickerWorldMatrix.mapPoints(temp2)
            //canvasMatrix.mapPoints(temp2);
            midPoint.x = temp2[0]
            midPoint.y = temp2[1]
            val oldDistance = StickerMath.calculateDistance(
                midPoint.x,
                midPoint.y,
                downXScaled,
                downYScaled
            )
            val newDistance = StickerMath.calculateDistance(
                midPoint.x,
                midPoint.y,
                temp[0],
                temp[1]
            )
            val newRotation = StickerMath.calculateRotation(
                midPoint.x,
                midPoint.y,
                temp[0],
                temp[1]
            )
            moveMatrix.set(stickerWorldMatrix)
            moveMatrix.postScale(
                newDistance / oldDistance,
                newDistance / oldDistance,
                midPoint.x,
                midPoint.y
            )
            if (rotationEnabled.value == true) {
                moveMatrix.postRotate(newRotation - oldRotation, midPoint.x, midPoint.y)
            }
            handlingSticker.value!!.setMatrix(moveMatrix)
        }
    }

    protected fun constrainSticker(view: StickerView, sticker: Sticker) {
        var moveX = 0f
        var moveY = 0f
        val width: Int = view.getWidth()
        val height: Int = view.getHeight()
        sticker.getMappedCenterPoint(currentCenterPoint, point, tmp)
        if (currentCenterPoint.x < 0) {
            moveX = -currentCenterPoint.x
        }
        if (currentCenterPoint.x > width) {
            moveX = width - currentCenterPoint.x
        }
        if (currentCenterPoint.y < 0) {
            moveY = -currentCenterPoint.y
        }
        if (currentCenterPoint.y > height) {
            moveY = height - currentCenterPoint.y
        }
        sticker.matrix.postTranslate(moveX, moveY)
    }

    fun cropCurrentSticker(event: MotionEvent, gravity: Int) {
        cropSticker(handlingSticker.value, event, gravity)
    }

    private fun convertFlippedGravity(sticker: Sticker, gravity: Int): Int {
        var g = convertFlippedCorner(sticker, gravity)
        if (sticker.isFlippedHorizontally) g = when (g) {
            BitmapStickerIcon.LEFT_EDGE -> BitmapStickerIcon.RIGHT_EDGE
            BitmapStickerIcon.RIGHT_EDGE -> BitmapStickerIcon.LEFT_EDGE
            else -> g
        }
        if (sticker.isFlippedVertically) g = when (g) {
            BitmapStickerIcon.TOP_EDGE -> BitmapStickerIcon.BOTTOM_EDGE
            BitmapStickerIcon.BOTTOM_EDGE -> BitmapStickerIcon.TOP_EDGE
            else -> g
        }
        return g
    }

    private fun convertFlippedCorner(sticker: Sticker, gravity: Int): Int =
        if (sticker.isFlippedHorizontally) {
            if (sticker.isFlippedVertically) {
                when (gravity) {
                    BitmapStickerIcon.LEFT_TOP -> BitmapStickerIcon.RIGHT_BOTTOM
                    BitmapStickerIcon.LEFT_BOTTOM -> BitmapStickerIcon.RIGHT_TOP
                    BitmapStickerIcon.RIGHT_TOP -> BitmapStickerIcon.LEFT_BOTTOM
                    BitmapStickerIcon.RIGHT_BOTTOM -> BitmapStickerIcon.LEFT_TOP
                    else -> gravity
                }
            } else {
                when (gravity) {
                    BitmapStickerIcon.LEFT_TOP -> BitmapStickerIcon.RIGHT_TOP
                    BitmapStickerIcon.LEFT_BOTTOM -> BitmapStickerIcon.RIGHT_BOTTOM
                    BitmapStickerIcon.RIGHT_TOP -> BitmapStickerIcon.LEFT_TOP
                    BitmapStickerIcon.RIGHT_BOTTOM -> BitmapStickerIcon.LEFT_BOTTOM
                    else -> gravity
                }
            }
        } else {
            if (sticker.isFlippedVertically) {
                when (gravity) {
                    BitmapStickerIcon.LEFT_TOP -> BitmapStickerIcon.LEFT_BOTTOM
                    BitmapStickerIcon.LEFT_BOTTOM -> BitmapStickerIcon.LEFT_TOP
                    BitmapStickerIcon.RIGHT_TOP -> BitmapStickerIcon.RIGHT_BOTTOM
                    BitmapStickerIcon.RIGHT_BOTTOM -> BitmapStickerIcon.RIGHT_TOP
                    else -> gravity
                }
            } else {
                gravity
            }
        }


    protected fun cropSticker(sticker: Sticker?, event: MotionEvent, gravity: Int) {
        if (sticker == null) {
            return
        }
        val dx = event.x
        val dy = event.y
        val inv = Matrix()
        sticker.canvasMatrix.invert(inv)
        val inv2 = Matrix()
        sticker.matrix.invert(inv2)
        val temp = floatArrayOf(dx, dy)
        inv.mapPoints(temp)
        inv2.mapPoints(temp)
        val cropped = RectF(sticker.getCroppedBounds())
        val px = temp[0].toInt()
        val py = temp[1].toInt()

        val flippedGravity = convertFlippedGravity(sticker, gravity)
        when (flippedGravity) {
            BitmapStickerIcon.LEFT_TOP -> {
                cropped.left = Math.min(px.toFloat(), cropped.right)
                cropped.top = Math.min(py.toFloat(), cropped.bottom)
            }
            BitmapStickerIcon.RIGHT_TOP -> {
                cropped.right = Math.max(px.toFloat(), cropped.left)
                cropped.top = Math.min(py.toFloat(), cropped.bottom)
            }
            BitmapStickerIcon.LEFT_BOTTOM -> {
                cropped.left = Math.min(px.toFloat(), cropped.right)
                cropped.bottom = Math.max(py.toFloat(), cropped.top)
            }
            BitmapStickerIcon.RIGHT_BOTTOM -> {
                cropped.right = Math.max(px.toFloat(), cropped.left)
                cropped.bottom = Math.max(py.toFloat(), cropped.top)
            }
            BitmapStickerIcon.TOP_EDGE -> cropped.top = Math.min(py.toFloat(), cropped.bottom)
            BitmapStickerIcon.BOTTOM_EDGE -> cropped.bottom = Math.max(py.toFloat(), cropped.top)
            BitmapStickerIcon.LEFT_EDGE -> cropped.left = Math.min(px.toFloat(), cropped.right)
            BitmapStickerIcon.RIGHT_EDGE -> cropped.right = Math.max(px.toFloat(), cropped.left)
        }
        cropAspect?.let { constrainToAspect(cropped, it, flippedGravity) }
        sticker.setCroppedBounds(cropped)
    }

    fun duplicateCurrentSticker() {
        handlingSticker.value?.let { duplicateSticker(it) }
    }

    fun duplicateSticker(sticker: Sticker) {
        val newSticker = DrawableSticker(sticker as DrawableSticker)
        addSticker(newSticker)
    }

    protected fun findCurrentIconTouched(): BitmapStickerIcon? {
        // Nearest handle within its touch radius.
        return activeIcons.value!!.filter { handlingSticker.value != null }
            .map { icon -> icon to hypot(icon.x - downXScaled, icon.y - downYScaled) }
            .filter { (icon, distance) -> distance <= icon.iconRadius }
            .minByOrNull { it.second }?.first
    }

    /**
     * find the touched Sticker
     */
    protected fun findHandlingSticker(): Sticker? {
        stickers.value?.let {
            for (i in it.indices.reversed()) {
                if (isInStickerAreaCropped(it[i], downX, downY)) {
                    return it[i]
                }
            }
        }
        return null
    }

    protected fun isInStickerArea(sticker: Sticker, downX: Float, downY: Float): Boolean {
        tmp[0] = downX
        tmp[1] = downY
        return sticker.contains(tmp)
    }

    protected fun isInStickerAreaCropped(sticker: Sticker, downX: Float, downY: Float): Boolean {
        tmp[0] = downX
        tmp[1] = downY
        return sticker.containsCropped(tmp)
    }

    protected fun calculateMidPoint(event: MotionEvent?): PointF {
        if (event == null || event.pointerCount < 2) {
            midPoint.set(0f, 0f)
            return midPoint
        }
        val pts = floatArrayOf(event.getX(0), event.getY(0), event.getX(1), event.getY(1))
        //canvasMatrix.mapPoints(pts);
        val x = (pts[0] + pts[2]) / 2
        val y = (pts[1] + pts[3]) / 2
        midPoint.set(x, y)
        return midPoint
    }

    protected fun calculateDown(event: MotionEvent?) {
        if (event == null || event.pointerCount < 1) {
            downX = 0f
            downY = 0f
            downXScaled = 0f
            downYScaled = 0f
            return
        }
        val pts = floatArrayOf(event.getX(0), event.getY(0))
        downX = pts[0]
        downY = pts[1]
        val a = Matrix()
        canvasMatrix.value!!.invert(a)
        a.mapPoints(pts)
        downXScaled = pts[0]
        downYScaled = pts[1]
    }

    protected fun calculateMidPoint(): PointF {
        if (handlingSticker.value == null) {
            midPoint.set(0f, 0f)
            return midPoint
        }
        handlingSticker.value!!.getMappedCenterPoint(midPoint, point, tmp)
        return midPoint
    }


    fun flipCurrentSticker(direction: Int) {
        handlingSticker.value?.let { flip(it, direction) }
    }

    private fun flip(sticker: Sticker, @Flip direction: Int) {
        sticker.getCenterPoint(midPoint)
        if (direction and StickerView.FLIP_HORIZONTALLY > 0) {
            sticker.matrix.preScale(-1f, 1f, midPoint.x, midPoint.y)
            sticker.isFlippedHorizontally = !sticker.isFlippedHorizontally
        }
        if (direction and StickerView.FLIP_VERTICALLY > 0) {
            sticker.matrix.preScale(1f, -1f, midPoint.x, midPoint.y)
            sticker.isFlippedVertically = !sticker.isFlippedVertically
        }
        sticker.recalcFinalMatrix()
        stickerOperationListener.onStickerFlipped(sticker)
    }

    fun showCurrentSticker() {
        handlingSticker.value?.setVisible(true)
    }

    fun hideCurrentSticker() {
        handlingSticker.value?.setVisible(false)
    }
    // ---- Tools, ink and undo (redesign) ------------------------------------------------------

    enum class Tool { ARRANGE, DRAW, ERASE }
    enum class DrawOn { BOARD, SELECTED_IMAGE }

    val tool = MutableLiveData(Tool.ARRANGE)
    val brush = MutableLiveData(Brush.GRAPHITE)
    val inkColor = MutableLiveData(0xFFC0392B.toInt())
    /** Brush size in screen pixels, at the zoom a stroke is drawn at. */
    val brushSize = MutableLiveData(12f)
    val brushOpacity = MutableLiveData(1f)
    val streamline = MutableLiveData(0.35f)
    val drawOn = MutableLiveData(DrawOn.BOARD)
    /** Fingers draw in Draw/Erase. Turned off automatically once a stylus is seen; then fingers pan. */
    val fingersDraw = MutableLiveData(true)
    val showInk = MutableLiveData(true)

    /** Ink on the board itself, in world coordinates. */
    val boardInk = ArrayList<Stroke>()
    val undo = UndoStack()

    /** Called the first time a stylus touches the board. */
    var onStylusSeen: (() -> Unit)? = null
    var stylusSeen = false
        private set

    private var inkBuilder: StrokeBuilder? = null
    private var inkTarget: InkTarget = InkTarget.Board
    private val screenToLayer = Matrix()
    private var inkPanning = false
    private var erasing = false
    private val erased = ArrayList<Triple<MutableList<Stroke>, Stroke, Int>>()

    /** The stroke being drawn, if any, and where it goes. */
    val liveStroke: Stroke? get() = inkBuilder?.current()
    val liveStrokeTarget: InkTarget get() = inkTarget

    fun layerToScreen(target: InkTarget): Matrix = when (target) {
        is InkTarget.Board -> Matrix(canvasMatrix.value!!.getMatrix())
        is InkTarget.OnSticker -> Matrix(target.sticker.finalMatrix)
    }

    private fun inkList(target: InkTarget): MutableList<Stroke> = when (target) {
        is InkTarget.Board -> boardInk
        is InkTarget.OnSticker -> target.sticker.ink
    }

    private fun handleInkTouch(view: StickerView, event: MotionEvent): Boolean {
        val type = event.getToolType(event.actionIndex)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (type == MotionEvent.TOOL_TYPE_STYLUS || type == MotionEvent.TOOL_TYPE_ERASER) noteStylus()
                val draws = type != MotionEvent.TOOL_TYPE_FINGER || fingersDraw.value == true
                if (!draws) {
                    inkPanning = true
                    return panCanvas(view, event)
                }
                inkPanning = false
                if (tool.value == Tool.ERASE || type == MotionEvent.TOOL_TYPE_ERASER) {
                    erasing = true
                    erased.clear()
                    eraseAt(event.x, event.y)
                } else {
                    startStroke(event)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!inkPanning) {
                    // A second finger means pan/zoom (or a two-finger tap), not a stroke: drop
                    // the stroke, and give back anything the first finger already erased.
                    if (erasing) {
                        for ((list, stroke, index) in erased.asReversed()) list.add(index.coerceAtMost(list.size), stroke)
                        erased.clear()
                    }
                    cancelInk()
                    inkPanning = true
                    onTouchDownCanvas(event)
                    pointerId = event.getPointerId(0)
                }
                return panCanvas(view, event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (inkPanning) return panCanvas(view, event)
                for (h in 0 until event.historySize) {
                    inkPoint(event.getHistoricalX(0, h), event.getHistoricalY(0, h), pressureOf(event, h))
                }
                inkPoint(event.x, event.y, pressureOf(event, -1))
            }
            MotionEvent.ACTION_POINTER_UP -> if (inkPanning) return panCanvas(view, event)
            MotionEvent.ACTION_UP -> {
                if (inkPanning) {
                    panCanvas(view, event)
                    inkPanning = false
                } else if (event.flags and FLAG_CANCELED != 0) {
                    cancelInk() // the system decided this was a palm, not a stroke
                } else {
                    if (!erasing) {
                        val pt = floatArrayOf(event.x, event.y)
                        screenToLayer.mapPoints(pt)
                        inkBuilder?.finish(pt[0], pt[1], pressureOf(event, -1))
                    }
                    finishInk()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelInk()
                inkPanning = false
                currentMode.value = ActionMode.NONE
            }
        }
        stickerOperationListener.onInvalidateView()
        return true
    }

    private fun noteStylus() {
        if (stylusSeen) return
        stylusSeen = true
        fingersDraw.value = false
        onStylusSeen?.invoke()
    }

    /** Pan/zoom the board without dropping the selection (it may be the ink target). */
    private fun panCanvas(view: StickerView, event: MotionEvent): Boolean {
        val keep = handlingSticker.value
        val handled = handleCanvasMotion(view, event)
        handlingSticker.value = keep
        return handled
    }

    private fun pressureOf(event: MotionEvent, historyIndex: Int): Float {
        val type = event.getToolType(0)
        if (type == MotionEvent.TOOL_TYPE_FINGER || type == MotionEvent.TOOL_TYPE_MOUSE) return 0.6f
        return if (historyIndex < 0) event.pressure else event.getHistoricalPressure(historyIndex)
    }

    private fun startStroke(event: MotionEvent) {
        val selected = handlingSticker.value
        inkTarget = if (drawOn.value == DrawOn.SELECTED_IMAGE && selected != null) InkTarget.OnSticker(selected) else InkTarget.Board
        layerToScreen(inkTarget).invert(screenToLayer)
        val size = screenToLayer.mapRadius(brushSize.value!!)
        inkBuilder = StrokeBuilder(inkColor.value!!, size, brushOpacity.value!!, brush.value!!, streamline.value!!)
        inkPoint(event.x, event.y, pressureOf(event, -1))
    }

    private fun inkPoint(x: Float, y: Float, pressure: Float) {
        if (erasing) {
            eraseAt(x, y)
            return
        }
        val builder = inkBuilder ?: return
        val pt = floatArrayOf(x, y)
        screenToLayer.mapPoints(pt)
        builder.add(pt[0], pt[1], pressure)
    }

    private fun finishInk() {
        if (erasing) {
            erasing = false
            if (erased.isNotEmpty()) undo.push(EraseCommand(ArrayList(erased)))
            erased.clear()
            return
        }
        val stroke = inkBuilder?.build()
        val list = inkList(inkTarget)
        inkBuilder = null
        if (stroke == null) return
        list.add(stroke)
        undo.push(AddStrokeCommand(list, stroke))
    }

    private fun cancelInk() {
        inkBuilder = null
        if (erasing) {
            erasing = false
            if (erased.isNotEmpty()) undo.push(EraseCommand(ArrayList(erased)))
            erased.clear()
        }
    }

    /** Removes every visible stroke within the eraser (brush size) of screen point (x, y). */
    private fun eraseAt(x: Float, y: Float) {
        if (showInk.value != true) return
        val radius = brushSize.value!! / 2 + 6f
        fun sweep(list: MutableList<Stroke>, toScreen: Matrix, clip: RectF?) {
            if (list.isEmpty()) return
            val inv = Matrix()
            if (!toScreen.invert(inv)) return
            val pt = floatArrayOf(x, y)
            inv.mapPoints(pt)
            val r = inv.mapRadius(radius)
            if (clip != null && !RectF(clip).apply { inset(-r, -r) }.contains(pt[0], pt[1])) return
            for (i in list.indices.reversed()) {
                val s = list[i]
                if (s.bounds.contains(pt[0], pt[1]) || RectF(s.bounds).apply { inset(-r, -r) }.contains(pt[0], pt[1])) {
                    if (s.distanceTo(pt[0], pt[1]) <= r) {
                        list.removeAt(i)
                        erased += Triple(list, s, i)
                    }
                }
            }
        }
        sweep(boardInk, layerToScreen(InkTarget.Board), null)
        for (s in stickers.value!!.reversed()) sweep(s.ink, Matrix(s.finalMatrix), s.croppedBounds)
    }

    fun clearAllInk() {
        val board = ArrayList(boardInk)
        val perSticker = stickers.value!!.filter { it.ink.isNotEmpty() }.map { it to ArrayList(it.ink) }
        if (board.isEmpty() && perSticker.isEmpty()) return
        boardInk.clear()
        perSticker.forEach { (s, _) -> s.ink.clear() }
        undo.push(object : BoardCommand {
            override fun undo() {
                boardInk.addAll(board)
                perSticker.forEach { (s, ink) -> s.ink.addAll(ink) }
                invalidate()
            }

            override fun redo() {
                boardInk.clear()
                perSticker.forEach { (s, _) -> s.ink.clear() }
                invalidate()
            }
        })
        invalidate()
    }

    fun hasInk() = boardInk.isNotEmpty() || stickers.value!!.any { it.ink.isNotEmpty() }

    fun undoLast() { if (undo.undo()) invalidate() }
    fun redoLast() { if (undo.redo()) invalidate() }

    private fun invalidate() = stickerOperationListener.onInvalidateView()

    // ---- Undo commands ---------------------------------------------------------------------

    private inner class AddStrokeCommand(val list: MutableList<Stroke>, val stroke: Stroke) : BoardCommand {
        override fun undo() { list.remove(stroke) }
        override fun redo() { list.add(stroke) }
    }

    private inner class EraseCommand(val removed: List<Triple<MutableList<Stroke>, Stroke, Int>>) : BoardCommand {
        override fun undo() {
            for ((list, stroke, index) in removed.reversed()) list.add(index.coerceAtMost(list.size), stroke)
        }

        override fun redo() {
            for ((list, stroke, _) in removed) list.remove(stroke)
        }
    }

    /** A sticker's matrix (and flip flags) before and after a change. */
    private inner class TransformCommand(val sticker: Sticker, val before: Matrix, val after: Matrix,
                                         val flipsBefore: Pair<Boolean, Boolean>, val flipsAfter: Pair<Boolean, Boolean>) : BoardCommand {
        override fun undo() = apply(before, flipsBefore)
        override fun redo() = apply(after, flipsAfter)
        private fun apply(m: Matrix, flips: Pair<Boolean, Boolean>) {
            sticker.setMatrix(m)
            sticker.isFlippedHorizontally = flips.first
            sticker.isFlippedVertically = flips.second
            sticker.recalcFinalMatrix()
        }
    }

    private fun flipsOf(s: Sticker) = Pair(s.isFlippedHorizontally, s.isFlippedVertically)

    /** Runs [change] on [sticker] and records it for undo if it moved, scaled, rotated or flipped it. */
    private fun recordTransform(sticker: Sticker, change: () -> Unit) {
        val before = Matrix(sticker.matrix)
        val flips = flipsOf(sticker)
        change()
        if (before != sticker.matrix || flips != flipsOf(sticker)) {
            undo.push(TransformCommand(sticker, before, Matrix(sticker.matrix), flips, flipsOf(sticker)))
        }
    }

    private inner class CropCommand(val sticker: Sticker, val cropBefore: RectF, val cropAfter: RectF,
                                    val matrixBefore: Matrix, val matrixAfter: Matrix) : BoardCommand {
        override fun undo() { sticker.setCroppedBounds(cropBefore); sticker.setMatrix(matrixBefore); sticker.recalcFinalMatrix() }
        override fun redo() { sticker.setCroppedBounds(cropAfter); sticker.setMatrix(matrixAfter); sticker.recalcFinalMatrix() }
    }

    private inner class AddStickerCommand(val sticker: Sticker) : BoardCommand {
        override fun undo() {
            stickers.value!!.remove(sticker)
            if (handlingSticker.value === sticker) handlingSticker.value = null
        }

        override fun redo() {
            sticker.setCanvasMatrix(canvasMatrix.value!!.getMatrix())
            stickers.value!!.add(sticker)
        }
    }

    private inner class RemoveStickerCommand(val sticker: Sticker, val index: Int) : BoardCommand {
        override fun undo() {
            sticker.setCanvasMatrix(canvasMatrix.value!!.getMatrix())
            stickers.value!!.add(index.coerceIn(0, stickers.value!!.size), sticker)
        }

        override fun redo() {
            stickers.value!!.remove(sticker)
            if (handlingSticker.value === sticker) handlingSticker.value = null
        }
    }

    // ---- Selection commands ----------------------------------------------------------------

    fun deleteCurrentSticker() {
        val s = handlingSticker.value ?: return
        val index = stickers.value!!.indexOf(s)
        if (removeSticker(s)) undo.push(RemoveStickerCommand(s, index))
    }

    fun straightenCurrentSticker() {
        val s = handlingSticker.value ?: return
        recordTransform(s) { resetStickerRotation(s) }
        invalidate()
    }

    fun resetCurrentStickerSize() {
        val s = handlingSticker.value ?: return
        recordTransform(s) { resetStickerZoom(s) }
        invalidate()
    }

    fun flipCurrentStickerRecorded(direction: Int) {
        val s = handlingSticker.value ?: return
        recordTransform(s) { flip(s, direction) }
        invalidate()
    }

    /** Shows all images: fits them in a [viewWidth] x [viewHeight] view. */
    fun fitAll(viewWidth: Int, viewHeight: Int) {
        val list = stickers.value!!
        val m = if (list.isEmpty()) Matrix() else StickerFit.matrixFor(list, viewWidth, viewHeight)
        canvasMatrix.value!!.setMatrix(m)
        canvasMatrix.value!!.notifyChange()
        updateCanvasMatrix()
    }

    // ---- Rotate handle ---------------------------------------------------------------------

    private val rotateStartMatrix = Matrix()
    private val rotateCenter = PointF()
    private var rotateStartAngle = 0f

    private fun worldPoint(event: MotionEvent): PointF {
        val pt = floatArrayOf(event.x, event.y)
        val inv = Matrix()
        canvasMatrix.value!!.invert(inv)
        inv.mapPoints(pt)
        return PointF(pt[0], pt[1])
    }

    fun beginHandleRotation(event: MotionEvent) {
        val s = handlingSticker.value ?: return
        val c = floatArrayOf(s.centerPointCropped.x, s.centerPointCropped.y)
        s.matrix.mapPoints(c)
        rotateCenter.set(c[0], c[1])
        rotateStartMatrix.set(s.matrix)
        val p = worldPoint(event)
        rotateStartAngle = Math.toDegrees(atan2((p.y - rotateCenter.y).toDouble(), (p.x - rotateCenter.x).toDouble())).toFloat()
    }

    fun rotateWithHandle(event: MotionEvent) {
        val s = handlingSticker.value ?: return
        val p = worldPoint(event)
        val angle = Math.toDegrees(atan2((p.y - rotateCenter.y).toDouble(), (p.x - rotateCenter.x).toDouble())).toFloat()
        moveMatrix.set(rotateStartMatrix)
        moveMatrix.postRotate(angle - rotateStartAngle, rotateCenter.x, rotateCenter.y)
        // Snap to upright and quarter turns within 3 degrees: measure where the image's x-axis
        // points (reversed if the image is mirrored) and rotate the rest of the way.
        val v = FloatArray(9).also(moveMatrix::getValues)
        var axis = Math.toDegrees(atan2(v[Matrix.MSKEW_Y].toDouble(), v[Matrix.MSCALE_X].toDouble())).toFloat()
        val mirrored = v[Matrix.MSCALE_X] * v[Matrix.MSCALE_Y] - v[Matrix.MSKEW_X] * v[Matrix.MSKEW_Y] < 0
        if (mirrored) axis += 180f
        val off = axis - (axis / 90f).roundToInt() * 90f
        if (abs(off) < 3f) moveMatrix.postRotate(-off, rotateCenter.x, rotateCenter.y)
        s.setMatrix(moveMatrix)
    }

    // ---- Crop mode -------------------------------------------------------------------------

    /** Crop width / height while an aspect preset is chosen; null for free cropping. */
    var cropAspect: Float? = null
        private set
    private var cropSession: Triple<Sticker, RectF, Matrix>? = null

    /** Enters crop mode for the selected image. */
    fun beginCrop(): Boolean {
        val s = handlingSticker.value ?: return false
        cropSession = Triple(s, RectF(s.croppedBounds), Matrix(s.matrix))
        cropAspect = null
        isCropActive.value = true
        invalidate()
        return true
    }

    /** Leaves crop mode, restoring the crop (and rotation) the session started with. */
    fun cancelCrop() {
        cropSession?.let { (s, crop, m) ->
            s.setCroppedBounds(crop)
            s.setMatrix(m)
            s.recalcFinalMatrix()
        }
        endCrop()
    }

    /** Leaves crop mode, keeping the new crop. */
    fun finishCrop() {
        cropSession?.let { (s, crop, m) ->
            if (crop != s.croppedBounds || m != s.matrix) {
                undo.push(CropCommand(s, crop, RectF(s.croppedBounds), m, Matrix(s.matrix)))
            }
        }
        endCrop()
    }

    private fun endCrop() {
        cropSession = null
        cropAspect = null
        isCropActive.value = false
        invalidate()
    }

    /**
     * Sets the crop to [aspect] (width / height; null for free): the largest such rectangle in
     * the image, centered where the crop is now.
     */
    fun setCropAspect(aspect: Float?) {
        cropAspect = aspect
        val s = handlingSticker.value ?: return
        if (aspect == null || aspect <= 0f) return
        val real = RectF(s.realBounds)
        var w = real.width()
        var h = w / aspect
        if (h > real.height()) { h = real.height(); w = h * aspect }
        val c = s.croppedBounds
        val left = (c.centerX() - w / 2).coerceIn(real.left, real.right - w)
        val top = (c.centerY() - h / 2).coerceIn(real.top, real.bottom - h)
        s.setCroppedBounds(RectF(left, top, left + w, top + h))
        invalidate()
    }

    /** Aspect of the whole selected image, for the "Original" preset. */
    fun originalAspect(): Float? = handlingSticker.value?.let { it.realBounds.width().toFloat() / it.realBounds.height() }

    /** Turns the selected image a quarter turn clockwise about the middle of its crop. */
    fun rotateCurrentSticker90() {
        val s = handlingSticker.value ?: return
        val c = floatArrayOf(s.centerPointCropped.x, s.centerPointCropped.y)
        s.matrix.mapPoints(c)
        val change = { s.matrix.postRotate(90f, c[0], c[1]); s.recalcFinalMatrix() }
        if (cropSession != null) change() else recordTransform(s, change)
        invalidate()
    }

    private fun constrainToAspect(r: RectF, aspect: Float, gravity: Int) {
        when (gravity) {
            BitmapStickerIcon.LEFT_EDGE, BitmapStickerIcon.RIGHT_EDGE -> {
                val h = r.width() / aspect
                val cy = r.centerY()
                r.top = cy - h / 2; r.bottom = cy + h / 2
            }
            BitmapStickerIcon.TOP_EDGE, BitmapStickerIcon.BOTTOM_EDGE -> {
                val w = r.height() * aspect
                val cx = r.centerX()
                r.left = cx - w / 2; r.right = cx + w / 2
            }
            BitmapStickerIcon.LEFT_TOP, BitmapStickerIcon.RIGHT_TOP -> r.top = r.bottom - r.width() / aspect
            BitmapStickerIcon.LEFT_BOTTOM, BitmapStickerIcon.RIGHT_BOTTOM -> r.bottom = r.top + r.width() / aspect
        }
    }

    /** Called when a board is opened: its history and ink start fresh. */
    fun onBoardReplaced(ink: List<Stroke>) {
        boardInk.clear()
        boardInk.addAll(ink)
        undo.clear()
        if (isCropActive.value == true) endCrop()
    }

    companion object {
        private const val FLAG_CANCELED = 0x20 // MotionEvent.FLAG_CANCELED, API 33
        /** Longest a two-finger tap may take, first finger down to last finger up. */
        private const val TWO_FINGER_TAP_MS = 450L
    }
}
