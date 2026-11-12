package dev.mattervis.android

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.*

class AtomView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class Atom(
        val x: Float,
        val y: Float,
        val z: Float,
        val radius: Float,
        val color: Int,
        val occupancy: Float,  // 0.0 to 1.0
        val group: String
    )
    
    data class Bond(
        val fromAtom: Atom,
        val toAtom: Atom
    )

    private var atoms: List<Atom> = emptyList()
    private var bonds: List<Bond> = emptyList()
    private var visibleGroup: String? = null  // null means show all
    
    private var rotationX = 0f
    private var rotationY = 0f
    private var lastX = 0f
    private var lastY = 0f
    
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        strokeWidth = 4f
    }
    
    private val bondPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.DKGRAY
    }
    
    private val projectionMatrix = Matrix3D()
    
    fun setStructure(atoms: List<Atom>, bonds: List<Bond>) {
        this.atoms = atoms
        this.bonds = bonds
        invalidate()
    }
    
    fun showGroup(group: String?) {
        visibleGroup = group
        invalidate()
    }
    
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        
        if (atoms.isEmpty()) {
            // Draw placeholder when no atoms
            paint.color = Color.LTGRAY
            paint.textSize = 48f
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("No CIF loaded", width / 2f, height / 2f, paint)
            return
        }
        
        // Setup projection
        projectionMatrix.setIdentity()
        projectionMatrix.rotateX(rotationX)
        projectionMatrix.rotateY(rotationY)
        
        // Scale to fit view
        val scale = min(width, height) / 4f
        projectionMatrix.translate(0f, 0f, 3f)  // Move away from camera
        projectionMatrix.scale(scale, scale, scale)
        
        // Draw bonds first (behind atoms)
        for (bond in bonds) {
            if (isAtomVisible(bond.fromAtom) && isAtomVisible(bond.toAtom)) {
                val p1 = projectAtom(bond.fromAtom)
                val p2 = projectAtom(bond.toAtom)
                canvas.drawLine(p1.x, p1.y, p2.x, p2.y, bondPaint)
            }
        }
        
        // Draw atoms
        for (atom in atoms) {
            if (!isAtomVisible(atom)) continue
            
            val projected = projectAtom(atom)
            paint.color = atom.color
            
            // Set alpha from occupancy. A fully occupied site is opaque.
            val alpha = (atom.occupancy * 255f).toInt().coerceIn(0, 255)
            paint.alpha = alpha
            
            canvas.drawCircle(projected.x, projected.y, atom.radius, paint)
        }
    }
    
    private fun isAtomVisible(atom: Atom): Boolean {
        return visibleGroup == null || atom.group == visibleGroup
    }
    
    private fun projectAtom(atom: Atom): PointF {
        val point = projectionMatrix.transform(atom.x, atom.y, atom.z)
        // Perspective projection
        val z = point.z + 5f  // Add some depth
        val scale = 1f / z
        val screenX = width / 2f + point.x * scale * width / 2f
        val screenY = height / 2f + point.y * scale * height / 2f
        return PointF(screenX, screenY)
    }
    
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX
                val dy = event.y - lastY
                
                rotationY += dx * 0.01f
                rotationX += dy * 0.01f
                
                // Keep rotation within reasonable bounds
                rotationX = rotationX.coerceIn(-PI.toFloat() / 2f, PI.toFloat() / 2f)
                
                lastX = event.x
                lastY = event.y
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
    
    inner class Matrix3D {
        private val m = FloatArray(16)
        
        init {
            setIdentity()
        }
        
        fun setIdentity() {
            m.fill(0f)
            m[0] = 1f; m[5] = 1f; m[10] = 1f; m[15] = 1f
        }
        
        fun rotateX(angle: Float) {
            val c = cos(angle)
            val s = sin(angle)
            val temp = Matrix3D()
            temp.setIdentity()
            temp.m[5] = c; temp.m[6] = -s
            temp.m[9] = s; temp.m[10] = c
            multiply(temp)
        }
        
        fun rotateY(angle: Float) {
            val c = cos(angle)
            val s = sin(angle)
            val temp = Matrix3D()
            temp.setIdentity()
            temp.m[0] = c; temp.m[2] = s
            temp.m[8] = -s; temp.m[10] = c
            multiply(temp)
        }
        
        fun translate(x: Float, y: Float, z: Float) {
            val temp = Matrix3D()
            temp.setIdentity()
            temp.m[12] = x
            temp.m[13] = y
            temp.m[14] = z
            multiply(temp)
        }
        
        fun scale(sx: Float, sy: Float, sz: Float) {
            val temp = Matrix3D()
            temp.setIdentity()
            temp.m[0] = sx
            temp.m[5] = sy
            temp.m[10] = sz
            multiply(temp)
        }
        
        private fun multiply(other: Matrix3D) {
            val result = FloatArray(16)
            for (i in 0 until 4) {
                for (j in 0 until 4) {
                    var sum = 0f
                    for (k in 0 until 4) {
                        sum += m[i * 4 + k] * other.m[k * 4 + j]
                    }
                    result[i * 4 + j] = sum
                }
            }
            System.arraycopy(result, 0, m, 0, 16)
        }
        
        fun transform(x: Float, y: Float, z: Float): Point3D {
            val px = m[0] * x + m[4] * y + m[8] * z + m[12]
            val py = m[1] * x + m[5] * y + m[9] * z + m[13]
            val pz = m[2] * x + m[6] * y + m[10] * z + m[14]
            val w = m[3] * x + m[7] * y + m[11] * z + m[15]
            return Point3D(px / w, py / w, pz / w)
        }
    }
    
    data class Point3D(val x: Float, val y: Float, val z: Float)
}