package dev.mattervis.android

import android.content.Context
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import androidx.core.view.ViewCompat
import kotlin.math.abs

/**
 * GPU ball-and-stick viewer (OpenGL ES 3.0, white MatterVis canvas). Geometry preparation lives in
 * [SceneModel] / [FrameBatcher] and orientation / zoom rules in [ViewTransform]; this class only owns the
 * GL surface, touch handling and accessibility actions. Dragging never triggers analysis.
 *
 * Gestures: one finger rotates, pinch zooms, double tap resets the view. A pinch never also rotates, and
 * lifting one finger of a pinch re-baselines the remaining finger so the structure does not jump.
 */
class AtomView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : GLSurfaceView(context, attrs) {

    private val view = ViewTransform()
    private var scene: SceneModel? = null
    private var structure: Structure? = null
    private var selection: GroupSelection = GroupSelection.ALL
    private var reserveGizmo = false

    @Volatile
    private var renderState: RenderState? = null

    /** Called on the UI thread whenever orientation, zoom or the structure changes (used by the axis key). */
    var onViewChanged: (() -> Unit)? = null

    /** Called on the UI thread if the GPU path fails (e.g. shader compilation). */
    var onRenderFailure: ((String) -> Unit)? = null

    private var activePointer = MotionEvent.INVALID_POINTER_ID
    private var lastX = 0f
    private var lastY = 0f
    private var travel = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (view.scaleBy(detector.scaleFactor)) publish()
            return true
        }
    })

    private val doubleTapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            resetView()
            return true
        }
    })

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(MatterVisConfigChooser())
        setPreserveEGLContextOnPause(true)
        setRenderer(
            MatterVisRenderer(
                { renderState },
                { message -> post { onRenderFailure?.invoke(message) } },
                GizmoInset.sizePx(resources.displayMetrics.density),
                GizmoInset.marginPx(resources.displayMetrics.density),
            ),
        )
        renderMode = RENDERMODE_WHEN_DIRTY
        publish()
        installAccessibilityActions()
    }

    /**
     * Replaces the displayed structure and/or display mode; a change of either rebuilds the scene and resets the
     * view. Display geometry only: [newStructure] is never modified, so switching modes cannot alter the source,
     * the committed result or an export. Unit cell falls back to As loaded when the cell is missing or invalid.
     */
    fun setContent(newStructure: Structure?, requestedMode: DisplayMode) {
        // A pending camera is consumed by the first render only, whether or not it applies.
        val pending = pendingCamera
        pendingCamera = null
        val mode = DisplayMode.effective(newStructure, requestedMode)
        if (newStructure === structure && mode == (scene?.mode ?: mode)) return
        structure = newStructure
        val model = newStructure?.let { SceneModel(it, mode) }
        scene = model
        val tilt = model?.homeTilt() ?: (0f to 0f)
        view.setHome(model?.homeRotation(), tilt.first, tilt.second)
        view.reset()
        if (pending != null && pending.matches(newStructure, mode)) view.restoreSnapshot(pending.view)
        publish()
    }

    /** One-shot camera to apply on the next [setContent] if it is for the same structure and effective mode. */
    internal var pendingCamera: CameraSnapshot? = null

    /** Rotation and zoom of the loaded structure, or null when nothing is shown. */
    internal fun captureCamera(): CameraSnapshot? {
        val s = structure ?: return null
        val m = scene?.mode ?: return null
        return CameraSnapshot(s, m, view.takeSnapshot())
    }

    /** Local visibility only: independent group choice per assembly; ordered sites are always kept. */
    fun showGroups(newSelection: GroupSelection) {
        if (newSelection == selection) return
        selection = newSelection
        publish()
    }

    fun resetView() {
        view.reset()
        publish()
    }

    fun fitView() {
        view.fit()
        publish()
    }

    fun zoomBy(factor: Float) {
        if (view.scaleBy(factor)) publish()
    }

    fun rotateBy(yaw: Float, pitch: Float) {
        if (view.rotateScreen(yaw, pitch)) publish()
    }

    /** Current row-major 3x3 orientation (for the axis key). */
    fun copyRotation(out: FloatArray) = view.copyRotation(out)

    /** Unit lattice directions a, b, c in structure space, or null when the file reports no cell. */
    val cellAxes: Array<FloatArray>? get() = scene?.cellAxes

    private fun publish() {
        val rotation = FloatArray(9)
        view.copyRotation(rotation)
        val current = scene
        val extents = if (current != null && current.mode == DisplayMode.UNIT_CELL) {
            FloatArray(2).also { current.fitExtents(rotation, it) }
        } else {
            null
        }
        renderState = RenderState(current, selection, rotation, view.zoom, extents, reserveGizmo)
        requestRender()
        onViewChanged?.invoke()
    }

    /**
     * Reserve the lower-left (portrait: bottom strip, landscape: left strip) inset for the axis key, so the structure
     * and cell outline are fitted into the remaining scene viewport. Display only; never touches the structure.
     */
    fun setReserveGizmo(reserve: Boolean) {
        if (reserve == reserveGizmo) return
        reserveGizmo = reserve
        publish()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        doubleTapDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointer = event.getPointerId(0)
                lastX = event.x
                lastY = event.y
                travel = 0f
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> activePointer = MotionEvent.INVALID_POINTER_ID
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 1 && !scaleDetector.isInProgress) {
                    val i = event.findPointerIndex(activePointer)
                    if (i >= 0) {
                        val dx = event.getX(i) - lastX
                        val dy = event.getY(i) - lastY
                        lastX = event.getX(i)
                        lastY = event.getY(i)
                        travel += abs(dx) + abs(dy)
                        if (view.dragBy(dx, dy, minOf(width, height).toFloat())) publish()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Hand the drag to the finger that stays down, starting from where it is now.
                if (event.pointerCount == 2) {
                    val remaining = if (event.actionIndex == 0) 1 else 0
                    activePointer = event.getPointerId(remaining)
                    lastX = event.getX(remaining)
                    lastY = event.getY(remaining)
                } else {
                    activePointer = MotionEvent.INVALID_POINTER_ID
                }
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (travel < touchSlop) performClick()
                activePointer = MotionEvent.INVALID_POINTER_ID
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                activePointer = MotionEvent.INVALID_POINTER_ID
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /** TalkBack / switch access can do everything a gesture can. */
    private fun installAccessibilityActions() {
        val step = 0.35f
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.action_rotate_left)) { _, _ -> rotateBy(-step, 0f); true }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.action_rotate_right)) { _, _ -> rotateBy(step, 0f); true }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.action_rotate_up)) { _, _ -> rotateBy(0f, -step); true }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.action_rotate_down)) { _, _ -> rotateBy(0f, step); true }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.action_zoom_in)) { _, _ -> zoomBy(1.25f); true }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.action_zoom_out)) { _, _ -> zoomBy(0.8f); true }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.reset_view_description)) { _, _ -> resetView(); true }
    }
}
