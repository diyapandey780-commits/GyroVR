package dev.gyrovr

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Draws each eye into an off-screen texture, then pre-distorts it for the VR Box lenses. */
class StereoRenderer(
    private val fusion: Fusion,
    private val vr: Boolean,
    private val hasVideo: Boolean,
    private val spatialMode: Boolean = false,
    private val gameMode: Boolean = false,
    private val onSurface: (SurfaceTexture) -> Unit,
) : GLSurfaceView.Renderer {
    @Volatile var headLocked = false
    @Volatile var distance = 4f
    @Volatile var aspect = 16f / 9f
    @Volatile var screenScale = 1f
    @Volatile var lensK1 = 0.22f
    @Volatile var lensK2 = 0.10f
    @Volatile var eyeSeparation = 0.064f
    @Volatile var selectedPanel = 0
        private set

    fun moveSelection(delta: Int) { selectedPanel = (selectedPanel + delta + 5) % 5 }
    @Volatile private var newFrame = false

    private var flat = 0
    private var video = 0
    private var lens = 0
    private var image = 0
    private var videoTex = 0
    private var displayTex = 0
    @Volatile private var displayReady = false
    @Volatile private var pendingDisplayFrame: Bitmap? = null
    @Volatile private var displayAspect = 16f / 9f

    @Synchronized fun setDisplayFrame(bitmap: Bitmap) {
        val old = pendingDisplayFrame
        pendingDisplayFrame = bitmap
        if (old != null && old !== bitmap && !old.isRecycled) old.recycle()
    }
    private var surfaceTexture: SurfaceTexture? = null
    private val texMatrix = FloatArray(16)
    private var width = 0
    private var height = 0
    private var eyeW = 1
    private var eyeH = 1
    private val fbo = IntArray(1)
    private val colour = IntArray(1)
    private val depth = IntArray(1)

    private val quad = buffer(floatArrayOf(-1f, -1f, 0f, 1f, -1f, 0f, -1f, 1f, 0f, 1f, 1f, 0f))
    private val cube = buffer(cubeVertices())
    private val grid = buffer(gridVertices())

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        width = 0; fbo[0] = 0
        val vertex = "attribute vec3 p; uniform mat4 mvp; uniform mat4 tm; varying vec2 uv;" +
            "void main(){ gl_Position = mvp*vec4(p,1.0); uv = (tm*vec4(p.xy*0.5+0.5,0.0,1.0)).xy; }"
        flat = program(vertex, "precision mediump float; uniform vec4 c; void main(){ gl_FragColor = c; }")
        video = program(vertex, "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float; uniform samplerExternalOES s; varying vec2 uv;" +
            "void main(){ gl_FragColor = texture2D(s, uv); }")
        image = program(vertex, "precision mediump float; uniform sampler2D s; varying vec2 uv;" +
            "void main(){ gl_FragColor = texture2D(s, vec2(uv.x, 1.0-uv.y)); }")
        lens = program(
            "attribute vec3 p; varying vec2 v; void main(){ gl_Position = vec4(p,1.0); v = p.xy; }",
            "precision mediump float; uniform sampler2D s; uniform float k1; uniform float k2; varying vec2 v;" +
                "void main(){ float r2 = dot(v,v); vec2 d = v*(1.0+k1*r2+k2*r2*r2)*0.5+0.5;" +
                "if(d.x<0.0||d.x>1.0||d.y<0.0||d.y>1.0) gl_FragColor = vec4(0.0,0.0,0.0,1.0);" +
                "else gl_FragColor = texture2D(s,d); }")

        val ids = IntArray(1)
        glGenTextures(1, ids, 0)
        videoTex = ids[0]
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTex)
        clampAndFilter(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        glGenTextures(1, ids, 0)
        displayTex = ids[0]
        glBindTexture(GL_TEXTURE_2D, displayTex)
        clampAndFilter(GL_TEXTURE_2D)
        displayReady = false
        surfaceTexture?.release()
        newFrame = false
        surfaceTexture = SurfaceTexture(videoTex).also {
            it.setOnFrameAvailableListener { newFrame = true }
            if (hasVideo) onSurface(it)
        }
        Matrix.setIdentityM(texMatrix, 0)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h
        eyeW = maxOf(w / 2, 1); eyeH = maxOf(h, 1)
        if (fbo[0] != 0) {
            glDeleteFramebuffers(1, fbo, 0)
            glDeleteTextures(1, colour, 0)
            glDeleteRenderbuffers(1, depth, 0)
        }
        glGenTextures(1, colour, 0)
        glBindTexture(GL_TEXTURE_2D, colour[0])
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, eyeW, eyeH, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        clampAndFilter(GL_TEXTURE_2D)
        glGenRenderbuffers(1, depth, 0)
        glBindRenderbuffer(GL_RENDERBUFFER, depth[0])
        glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT16, eyeW, eyeH)
        glGenFramebuffers(1, fbo, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, fbo[0])
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, colour[0], 0)
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depth[0])
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) { "Framebuffer incomplete" }
    }

    override fun onDrawFrame(gl: GL10?) {
        val frame = synchronized(this) { pendingDisplayFrame.also { pendingDisplayFrame = null } }
        if (frame != null) {
            displayAspect = frame.width.toFloat() / frame.height.coerceAtLeast(1)
            glBindTexture(GL_TEXTURE_2D, displayTex)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, frame, 0)
            frame.recycle()
            displayReady = true
        }
        if (newFrame) {
            newFrame = false
            surfaceTexture?.updateTexImage()
            surfaceTexture?.getTransformMatrix(texMatrix)
        }
        val head = if (headLocked && !vr) Quat.IDENTITY else fusion.orientation()
        for (eye in 0..1) {
            glBindFramebuffer(GL_FRAMEBUFFER, fbo[0])
            glViewport(0, 0, eyeW, eyeH)
            glClearColor(0.02f, 0.02f, 0.04f, 1f)
            glEnable(GL_DEPTH_TEST)
            glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
            drawScene(viewProjection(head, if (eye == 0) -eyeSeparation / 2 else eyeSeparation / 2))

            glBindFramebuffer(GL_FRAMEBUFFER, 0)
            glViewport(eye * width / 2, 0, width / 2, height)
            glDisable(GL_DEPTH_TEST)
            glUseProgram(lens)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, colour[0])
            glUniform1f(glGetUniformLocation(lens, "k1"), lensK1)
            glUniform1f(glGetUniformLocation(lens, "k2"), lensK2)
            draw(lens, quad, GL_TRIANGLE_STRIP, 4)
        }
    }

    private fun viewProjection(head: Quat, eyeX: Float): FloatArray {
        val projection = FloatArray(16)
        Matrix.perspectiveM(projection, 0, 90f, eyeW.toFloat() / eyeH, 0.1f, 100f)
        // The view matrix is the inverse of the head pose.
        val q = head.conjugate()
        val rotation = floatArrayOf(
            1 - 2 * (q.y * q.y + q.z * q.z), 2 * (q.x * q.y + q.w * q.z), 2 * (q.x * q.z - q.w * q.y), 0f,
            2 * (q.x * q.y - q.w * q.z), 1 - 2 * (q.x * q.x + q.z * q.z), 2 * (q.y * q.z + q.w * q.x), 0f,
            2 * (q.x * q.z + q.w * q.y), 2 * (q.y * q.z - q.w * q.x), 1 - 2 * (q.x * q.x + q.y * q.y), 0f,
            0f, 0f, 0f, 1f)
        val eye = FloatArray(16)
        Matrix.setIdentityM(eye, 0)
        Matrix.translateM(eye, 0, -eyeX, 0f, 0f)
        val view = FloatArray(16)
        Matrix.multiplyMM(view, 0, eye, 0, rotation, 0)
        return FloatArray(16).also { Matrix.multiplyMM(it, 0, projection, 0, view, 0) }
    }

    private fun drawDisplayPanel(vp: FloatArray, x: Float, y: Float, z: Float, sx: Float, sy: Float) {
        val model = FloatArray(16)
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, x, y, z)
        Matrix.scaleM(model, 0, sx, sy, 1f)
        val mvp = FloatArray(16)
        Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
        glUseProgram(image)
        glUniformMatrix4fv(glGetUniformLocation(image, "mvp"), 1, false, mvp, 0)
        glUniformMatrix4fv(glGetUniformLocation(image, "tm"), 1, false, texMatrix, 0)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, displayTex)
        draw(image, quad, GL_TRIANGLE_STRIP, 4)
    }

    private fun drawScene(vp: FloatArray) {
        // Floor grid gives a sense of place.
        model(vp, grid, GL_LINES, grid.capacity() / 3, 0f, -1.6f, 0f, 1f, 1f, 1f, floatArrayOf(0.15f, 0.25f, 0.4f, 1f))
        if (gameMode) {
            val halfW = 2.8f * screenScale
            val halfH = if (displayAspect > 0f) halfW / displayAspect else halfW * 9f / 16f
            if (displayReady) drawDisplayPanel(vp, 0f, 0f, -distance, halfW, halfH)
            else model(vp, quad, GL_TRIANGLE_STRIP, 4, 0f, 0f, -distance, halfW, halfH, 1f,
                floatArrayOf(0.025f, 0.035f, 0.055f, 1f))
            return
        }
        if (spatialMode) {
            // V3 spatial desktop shell: a central workspace and five selectable floating panels.
            // Panels are deliberately native OpenGL surfaces for now; V4 will embed app content.
            if (displayReady) {
                val halfW: Float
                val halfH: Float
                if (displayAspect >= 1f) { halfW = 1.75f; halfH = halfW / displayAspect }
                else { halfH = 1.0f; halfW = halfH * displayAspect }
                drawDisplayPanel(vp, 0f, 0.15f, -4.2f, halfW, halfH)
            } else {
                model(vp, quad, GL_TRIANGLE_STRIP, 4, 0f, 0.15f, -4.2f, 2.05f, 1.15f, 1f,
                    floatArrayOf(0.035f, 0.055f, 0.095f, 1f))
            }
            val positions = arrayOf(
                -2.65f to 0.85f, -1.35f to 1.15f, 0f to 1.35f, 1.35f to 1.15f, 2.65f to 0.85f
            )
            val colours = arrayOf(
                floatArrayOf(0.12f, 0.42f, 0.82f, 1f),
                floatArrayOf(0.16f, 0.62f, 0.58f, 1f),
                floatArrayOf(0.48f, 0.30f, 0.78f, 1f),
                floatArrayOf(0.78f, 0.38f, 0.18f, 1f),
                floatArrayOf(0.28f, 0.48f, 0.68f, 1f)
            )
            positions.forEachIndexed { i, pos ->
                val c = if (i == selectedPanel) floatArrayOf(0.95f, 0.78f, 0.24f, 1f) else colours[i]
                model(vp, quad, GL_TRIANGLE_STRIP, 4, pos.first, pos.second, -3.5f,
                    if (i == selectedPanel) 0.62f else 0.52f,
                    if (i == selectedPanel) 0.48f else 0.40f, 1f, c)
            }
            // A low platform and side walls make the space read as a room rather than a flat menu.
            model(vp, cube, GL_TRIANGLES, 36, 0f, -1.25f, -3.8f, 3.5f, 0.08f, 2.2f,
                floatArrayOf(0.045f, 0.065f, 0.10f, 1f))
            return
        }
        if (vr) {
            val spots = arrayOf(0f to -4f, 4f to 0f, 0f to 4f, -4f to 0f)
            val colours = arrayOf(floatArrayOf(1f, 0.3f, 0.3f, 1f), floatArrayOf(0.3f, 1f, 0.3f, 1f),
                floatArrayOf(0.3f, 0.5f, 1f, 1f), floatArrayOf(1f, 0.9f, 0.2f, 1f))
            spots.forEachIndexed { i, (x, z) -> model(vp, cube, GL_TRIANGLES, 36, x, 0f, z, 0.5f, 0.5f, 0.5f, colours[i]) }
            return
        }
        val halfW = 2.8f * screenScale
        val halfH = halfW / aspect
        if (hasVideo) {
            model(vp, quad, GL_TRIANGLE_STRIP, 4, 0f, 0f, -distance, halfW, halfH, 1f, null)
        } else {
            val bars = arrayOf(floatArrayOf(1f, 1f, 1f, 1f), floatArrayOf(1f, 1f, 0f, 1f), floatArrayOf(0f, 1f, 1f, 1f),
                floatArrayOf(0f, 1f, 0f, 1f), floatArrayOf(1f, 0f, 1f, 1f), floatArrayOf(1f, 0f, 0f, 1f), floatArrayOf(0f, 0f, 1f, 1f))
            val barW = halfW / bars.size
            bars.forEachIndexed { i, c ->
                model(vp, quad, GL_TRIANGLE_STRIP, 4, -halfW + barW * (2 * i + 1), 0f, -distance, barW, halfH, 1f, c)
            }
        }
    }

    /** colour == null means "draw the video texture". */
    private fun model(vp: FloatArray, mesh: FloatBuffer, mode: Int, count: Int,
                      x: Float, y: Float, z: Float, sx: Float, sy: Float, sz: Float, colour: FloatArray?) {
        val m = FloatArray(16)
        Matrix.setIdentityM(m, 0)
        Matrix.translateM(m, 0, x, y, z)
        Matrix.scaleM(m, 0, sx, sy, sz)
        val mvp = FloatArray(16)
        Matrix.multiplyMM(mvp, 0, vp, 0, m, 0)
        val p = if (colour == null) video else flat
        glUseProgram(p)
        glUniformMatrix4fv(glGetUniformLocation(p, "mvp"), 1, false, mvp, 0)
        glUniformMatrix4fv(glGetUniformLocation(p, "tm"), 1, false, texMatrix, 0)
        if (colour == null) {
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTex)
        } else {
            glUniform4fv(glGetUniformLocation(p, "c"), 1, colour, 0)
        }
        draw(p, mesh, mode, count)
    }

    private fun draw(program: Int, mesh: FloatBuffer, mode: Int, count: Int) {
        val at = glGetAttribLocation(program, "p")
        mesh.position(0)
        glEnableVertexAttribArray(at)
        glVertexAttribPointer(at, 3, GL_FLOAT, false, 0, mesh)
        glDrawArrays(mode, 0, count)
        glDisableVertexAttribArray(at)
    }

    private fun clampAndFilter(target: Int) {
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    }

    private fun program(vs: String, fs: String): Int {
        val p = glCreateProgram()
        for ((type, source) in listOf(GL_VERTEX_SHADER to vs, GL_FRAGMENT_SHADER to fs)) {
            val s = glCreateShader(type)
            glShaderSource(s, source)
            glCompileShader(s)
            val ok = IntArray(1)
            glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { glGetShaderInfoLog(s) }
            glAttachShader(p, s)
        }
        glLinkProgram(p)
        val ok = IntArray(1)
        glGetProgramiv(p, GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { glGetProgramInfoLog(p) }
        return p
    }

    private fun buffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(data); position(0) }

    private fun cubeVertices(): FloatArray {
        val out = ArrayList<Float>()
        for (axis in 0..2) for (side in listOf(-1f, 1f)) {
            for ((a, b) in listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to -1f, 1f to 1f, -1f to 1f)) {
                val v = FloatArray(3)
                v[axis] = side; v[(axis + 1) % 3] = a; v[(axis + 2) % 3] = b
                out.addAll(v.toList())
            }
        }
        return out.toFloatArray()
    }

    private fun gridVertices(): FloatArray {
        val out = ArrayList<Float>()
        for (i in -10..10) {
            val f = i.toFloat()
            out.addAll(listOf(f, 0f, -10f, f, 0f, 10f, -10f, 0f, f, 10f, 0f, f))
        }
        return out.toFloatArray()
    }
}
