package dev.mattervis.android

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.max
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10

/** Everything the GL thread needs for one frame; published immutably by [AtomView]. */
class RenderState(
    val scene: SceneModel?,
    val selection: GroupSelection,
    /** Row-major 3x3 orientation. */
    val rotation: FloatArray,
    val zoom: Float,
    /** Half extents (x, y) of the fitted content for the orthographic Unit cell camera; null = perspective. */
    val orthoExtents: FloatArray? = null,
    /** True while the a / b / c key is shown: the scene is then drawn only in [GizmoInset]'s scene viewport. */
    val reserveGizmo: Boolean = false,
)

/**
 * GLES 3.0 ball-and-stick renderer in the MatterVis look: white background, shaded spheres at the
 * MatterVis display radii and thin cylinders split into two element-coloured halves. Spheres and bonds are
 * instanced from one shared mesh each, depth-tested; partially occupied sites are alpha blended.
 */
class MatterVisRenderer(
    private val stateSource: () -> RenderState?,
    private val onFailure: (String) -> Unit,
    /** Size and margin (px) of the orientation-key inset; 0 disables the inset. */
    private val gizmoSizePx: Int = 0,
    private val gizmoMarginPx: Int = 0,
) : GLSurfaceView.Renderer {

    private companion object {
        const val TAG = "MatterVisRenderer"
        const val OPAQUE_SPHERES = 0
        const val OPAQUE_CYLINDERS = 1
        const val TRANSLUCENT_SPHERES = 2
        const val TRANSLUCENT_CYLINDERS = 3
        const val CELL_CYLINDERS = 4

        const val SPHERE_VS = """#version 300 es
layout(location = 0) in vec3 aUnit;
layout(location = 1) in vec4 aCenterRadius;
layout(location = 2) in vec4 aColor;
uniform mat4 uMV;
uniform mat4 uP;
out vec3 vNormal;
out float vT;
flat out vec4 vColorA;
flat out vec4 vColorB;
void main() {
    vec3 pos = aCenterRadius.xyz + aUnit * aCenterRadius.w;
    gl_Position = uP * (uMV * vec4(pos, 1.0));
    vNormal = mat3(uMV) * aUnit;
    vT = 0.0;
    vColorA = aColor;
    vColorB = aColor;
}
"""

        const val CYLINDER_VS = """#version 300 es
layout(location = 0) in vec3 aSeg;
layout(location = 1) in vec4 aStartRadius;
layout(location = 2) in vec3 aEnd;
layout(location = 3) in vec4 aColorA;
layout(location = 4) in vec4 aColorB;
uniform mat4 uMV;
uniform mat4 uP;
out vec3 vNormal;
out float vT;
flat out vec4 vColorA;
flat out vec4 vColorB;
void main() {
    vec3 axis = aEnd - aStartRadius.xyz;
    float len = length(axis);
    vec3 d = len > 1e-6 ? axis / len : vec3(0.0, 0.0, 1.0);
    vec3 helper = abs(d.z) < 0.9 ? vec3(0.0, 0.0, 1.0) : vec3(1.0, 0.0, 0.0);
    vec3 u = normalize(cross(d, helper));
    vec3 w = cross(d, u);
    vec3 radial = u * aSeg.x + w * aSeg.y;
    vec3 pos = aStartRadius.xyz + axis * aSeg.z + radial * aStartRadius.w;
    gl_Position = uP * (uMV * vec4(pos, 1.0));
    vNormal = mat3(uMV) * radial;
    vT = aSeg.z;
    vColorA = aColorA;
    vColorB = aColorB;
}
"""

        // Soft key light from the upper left plus a headlight fill: smooth shading, no harsh black side.
        const val FRAGMENT = """#version 300 es
precision mediump float;
in vec3 vNormal;
in float vT;
flat in vec4 vColorA;
flat in vec4 vColorB;
out vec4 outColor;
void main() {
    vec4 base = vT < 0.5 ? vColorA : vColorB;
    vec3 n = normalize(vNormal);
    vec3 key = normalize(vec3(-0.45, 0.60, 0.66));
    float diffuse = max(dot(n, key), 0.0);
    float fill = max(n.z, 0.0);
    vec3 h = normalize(key + vec3(0.0, 0.0, 1.0));
    float spec = pow(max(dot(n, h), 0.0), 32.0);
    vec3 lit = base.rgb * (0.38 + 0.52 * diffuse + 0.18 * fill) + vec3(0.22) * spec;
    outColor = vec4(min(lit, vec3(1.0)), base.a);
}
"""
    }

    private class Program(val id: Int, val uMV: Int, val uP: Int)

    private class InstanceBuffer {
        var id = 0
        private var scratch: FloatBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder()).asFloatBuffer()

        fun upload(data: FloatArray, floats: Int) {
            if (scratch.capacity() < floats) {
                scratch = ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            }
            scratch.clear()
            scratch.put(data, 0, floats)
            scratch.flip()
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, id)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, floats * 4, scratch, GLES30.GL_DYNAMIC_DRAW)
        }
    }

    private class MeshBuffers(val vbo: Int, val ibo: Int, val indexCount: Int)

    private var failed = false
    private var sphereProgram: Program? = null
    private var cylinderProgram: Program? = null
    private val buffers = IntArray(9)
    private val vaos = IntArray(5)
    private val instances = Array(5) { InstanceBuffer() }
    private var sphereMesh: MeshBuffers? = null
    private var cylinderMesh: MeshBuffers? = null
    private var meshDetailKey = -1

    private var width = 1
    private var height = 1

    // GL-thread caches.
    private val batcher = FrameBatcher()
    private var uploadedScene: SceneModel? = null
    private var uploadedSelection: GroupSelection = GroupSelection.ALL
    private var sortedRotation: FloatArray? = null
    private val projection = FloatArray(16)
    private val modelView = FloatArray(16)


    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // A new context has none of the old objects: forget everything and rebuild lazily.
        failed = false
        uploadedScene = null
        sortedRotation = null
        meshDetailKey = -1
        sphereMesh = null
        cylinderMesh = null
        try {
            sphereProgram = link(SPHERE_VS, FRAGMENT)
            cylinderProgram = link(CYLINDER_VS, FRAGMENT)
            GLES30.glGenBuffers(buffers.size, buffers, 0)
            GLES30.glGenVertexArrays(vaos.size, vaos, 0)
            for (k in instances.indices) instances[k].id = buffers[4 + k]
        } catch (e: RuntimeException) {
            fail(e.message ?: "GPU setup failed")
        }
        GLES30.glClearColor(1f, 1f, 1f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glCullFace(GLES30.GL_BACK)
        GLES30.glFrontFace(GLES30.GL_CCW)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = maxOf(w, 1)
        height = maxOf(h, 1)
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        // Full-surface state first: the clear must cover the whole surface (including the gizmo inset).
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDepthMask(true)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (failed) return
        val state = stateSource() ?: return
        val scene = state.scene ?: return
        try {
            drawScene(state, scene)
        } finally {
            // Whatever happened above, leave viewport and blend / depth-write state as the next frame expects.
            GLES30.glBindVertexArray(0)
            GLES30.glDepthMask(true)
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glViewport(0, 0, width, height)
        }
    }

    private fun drawScene(state: RenderState, scene: SceneModel) {
        try {
            // The scene is drawn into its own viewport; the lower-left inset stays clear for the orientation key.
            val inset = GizmoInset.layout(width, height, gizmoSizePx, gizmoMarginPx, state.reserveGizmo)
            val vp = GizmoInset.toGlViewport(inset.scene, height)
            GLES30.glViewport(vp[0], vp[1], max(vp[2], 1), max(vp[3], 1))
            if (scene !== uploadedScene || state.selection != uploadedSelection) prepare(scene, state.selection)
            if (batcher.translucentSphereCount + batcher.translucentCylinderCount > 0 && !state.rotation.contentEquals(sortedRotation)) {
                batcher.sortTranslucent(scene, state.rotation)
                sortedRotation = state.rotation.copyOf()
                instances[TRANSLUCENT_SPHERES].upload(batcher.translucentSpheres, batcher.translucentSphereCount * FrameBatcher.SPHERE_FLOATS)
                instances[TRANSLUCENT_CYLINDERS].upload(batcher.translucentCylinders, batcher.translucentCylinderCount * FrameBatcher.CYLINDER_FLOATS)
            }
            val aspect = max(vp[2], 1).toFloat() / max(vp[3], 1)
            val ortho = state.orthoExtents
            val distance: Float
            if (ortho != null) {
                distance = OrthoCamera.distance(scene.boundRadius)
                OrthoCamera.projection(ortho[0], ortho[1], scene.boundRadius, aspect, state.zoom, projection)
            } else {
                distance = Camera.distance(scene.boundRadius, aspect)
                Camera.projection(scene.boundRadius, aspect, state.zoom, projection)
            }
            Camera.modelView(state.rotation, distance, modelView)

            // Opaque pass: depth buffer gives exact occlusion.
            GLES30.glDisable(GLES30.GL_BLEND)
            draw(cylinderProgram, cylinderMesh, CELL_CYLINDERS, scene.cellEdgeCount)
            draw(cylinderProgram, cylinderMesh, OPAQUE_CYLINDERS, batcher.opaqueCylinderCount)
            draw(sphereProgram, sphereMesh, OPAQUE_SPHERES, batcher.opaqueSphereCount)
            // Occupancy pass: blended back to front, tested against opaque depth, not writing depth.
            if (batcher.translucentSphereCount + batcher.translucentCylinderCount > 0) {
                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glDepthMask(false)
                draw(cylinderProgram, cylinderMesh, TRANSLUCENT_CYLINDERS, batcher.translucentCylinderCount)
                draw(sphereProgram, sphereMesh, TRANSLUCENT_SPHERES, batcher.translucentSphereCount)
                GLES30.glDepthMask(true)
                GLES30.glDisable(GLES30.GL_BLEND)
            }
            GLES30.glBindVertexArray(0)
        } catch (e: RuntimeException) {
            fail(e.message ?: "GPU rendering failed")
        }
    }

    /** Rebuilds instance lists (and meshes if the detail level changed) for a new structure or group. */
    private fun prepare(scene: SceneModel, selection: GroupSelection) {
        batcher.rebuild(scene, selection)
        uploadedScene = scene
        uploadedSelection = selection
        sortedRotation = null
        val (rings, sectors) = MeshFactory.sphereDetail(batcher.opaqueSphereCount + batcher.translucentSphereCount)
        val segments = MeshFactory.cylinderSegments(batcher.opaqueCylinderCount + batcher.translucentCylinderCount)
        val detailKey = rings * 1000 + segments
        if (detailKey != meshDetailKey) {
            meshDetailKey = detailKey
            sphereMesh = uploadMesh(MeshFactory.sphere(rings, sectors), buffers[0], buffers[1])
            cylinderMesh = uploadMesh(MeshFactory.cylinder(segments), buffers[2], buffers[3])
        }
        instances[OPAQUE_SPHERES].upload(batcher.opaqueSpheres, batcher.opaqueSphereCount * FrameBatcher.SPHERE_FLOATS)
        instances[OPAQUE_CYLINDERS].upload(batcher.opaqueCylinders, batcher.opaqueCylinderCount * FrameBatcher.CYLINDER_FLOATS)
        // The cell outline depends only on the scene (mode), not on the group or the view.
        instances[CELL_CYLINDERS].upload(scene.cellEdgeInstances(), scene.cellEdgeCount * FrameBatcher.CYLINDER_FLOATS)
        configureVaos()
    }

    private fun uploadMesh(mesh: MeshFactory.Mesh, vbo: Int, ibo: Int): MeshBuffers {
        val vb: FloatBuffer = ByteBuffer.allocateDirect(mesh.vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        vb.put(mesh.vertices).flip()
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.vertices.size * 4, vb, GLES30.GL_STATIC_DRAW)
        val ib: ShortBuffer = ByteBuffer.allocateDirect(mesh.indices.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        ib.put(mesh.indices).flip()
        // The element array binding belongs to the VAO, so it is bound in configureVaos; keep a plain buffer here.
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 2, ib, GLES30.GL_STATIC_DRAW)
        return MeshBuffers(vbo, ibo, mesh.indices.size)
    }

    private fun configureVaos() {
        val sphere = sphereMesh ?: return
        val cylinder = cylinderMesh ?: return
        val sphereStride = FrameBatcher.SPHERE_FLOATS * 4
        val cylinderStride = FrameBatcher.CYLINDER_FLOATS * 4
        for (slot in intArrayOf(OPAQUE_SPHERES, TRANSLUCENT_SPHERES)) {
            GLES30.glBindVertexArray(vaos[slot])
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, sphere.vbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
            GLES30.glVertexAttribDivisor(0, 0)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, sphere.ibo)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instances[slot].id)
            instanced(1, 4, sphereStride, 0)
            instanced(2, 4, sphereStride, 16)
        }
        for (slot in intArrayOf(OPAQUE_CYLINDERS, TRANSLUCENT_CYLINDERS, CELL_CYLINDERS)) {
            GLES30.glBindVertexArray(vaos[slot])
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cylinder.vbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
            GLES30.glVertexAttribDivisor(0, 0)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, cylinder.ibo)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instances[slot].id)
            instanced(1, 4, cylinderStride, 0)
            instanced(2, 3, cylinderStride, 16)
            instanced(3, 4, cylinderStride, 28)
            instanced(4, 4, cylinderStride, 44)
        }
        GLES30.glBindVertexArray(0)
    }

    private fun instanced(location: Int, size: Int, stride: Int, offsetBytes: Int) {
        GLES30.glEnableVertexAttribArray(location)
        GLES30.glVertexAttribPointer(location, size, GLES30.GL_FLOAT, false, stride, offsetBytes)
        GLES30.glVertexAttribDivisor(location, 1)
    }

    private fun draw(program: Program?, mesh: MeshBuffers?, slot: Int, count: Int) {
        if (program == null || mesh == null || count <= 0) return
        GLES30.glUseProgram(program.id)
        GLES30.glUniformMatrix4fv(program.uMV, 1, false, modelView, 0)
        GLES30.glUniformMatrix4fv(program.uP, 1, false, projection, 0)
        GLES30.glBindVertexArray(vaos[slot])
        GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, mesh.indexCount, GLES30.GL_UNSIGNED_SHORT, 0, count)
    }

    private fun link(vs: String, fs: String): Program {
        val v = compile(GLES30.GL_VERTEX_SHADER, vs)
        val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v)
        GLES30.glAttachShader(p, f)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(p)
            GLES30.glDeleteProgram(p)
            throw IllegalStateException("Shader link failed: $log")
        }
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        return Program(p, GLES30.glGetUniformLocation(p, "uMV"), GLES30.glGetUniformLocation(p, "uP"))
    }

    private fun compile(type: Int, source: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, source)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(s)
            GLES30.glDeleteShader(s)
            throw IllegalStateException("Shader compile failed: $log")
        }
        return s
    }

    private fun fail(message: String) {
        if (failed) return
        failed = true
        Log.e(TAG, message)
        onFailure(message)
    }
}

/**
 * Prefers a 24-bit depth buffer with 4x multisampling (smooth sphere silhouettes), then relaxes in steps
 * so the view still works on drivers that lack either.
 */
class MatterVisConfigChooser : GLSurfaceView.EGLConfigChooser {
    private companion object {
        const val EGL_OPENGL_ES2_BIT = 4
        const val EGL_RENDERABLE_TYPE = 0x3040
        val ATTEMPTS = listOf(24 to 4, 24 to 0, 16 to 4, 16 to 0)
    }

    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        for ((depth, samples) in ATTEMPTS) {
            val spec = mutableListOf(
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, depth, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
            )
            if (samples > 0) spec += listOf(EGL10.EGL_SAMPLE_BUFFERS, 1, EGL10.EGL_SAMPLES, samples)
            spec += EGL10.EGL_NONE
            val count = IntArray(1)
            val configs = arrayOfNulls<EGLConfig>(1)
            if (egl.eglChooseConfig(display, spec.toIntArray(), configs, 1, count) && count[0] > 0) {
                return configs[0]!!
            }
        }
        throw IllegalStateException("No suitable EGL configuration")
    }
}
