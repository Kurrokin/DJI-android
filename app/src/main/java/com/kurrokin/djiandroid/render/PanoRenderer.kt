package com.kurrokin.djiandroid.render

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.sin

/**
 * Renders an equirectangular 360° source onto a sphere and draws the slice the
 * viewer is looking at, picked by the current head pose, into the encoder's input
 * [Surface]. Used for the "360 video" and "drone sim" modes: a MediaPlayer (or any
 * producer) draws frames into [videoSurface]; this renderer re-projects them by pose.
 *
 * Call [init] on the render thread, feed [setPose] from the head tracker, and call
 * [drawFrame] each time a new source frame is available.
 */
class PanoRenderer(encoderSurface: Surface, private val viewWidth: Int, private val viewHeight: Int) {

    private val egl = EglCore(encoderSurface)
    private var program = 0
    private var oesTexture = 0
    private lateinit var surfaceTexture: SurfaceTexture
    lateinit var videoSurface: Surface
        private set

    private val mvp = FloatArray(16)
    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val stMatrix = FloatArray(16)

    @Volatile private var yaw = 0f
    @Volatile private var pitch = 0f
    @Volatile private var roll = 0f

    private lateinit var sphere: FloatBuffer
    private var vertexCount = 0

    private var aPos = 0
    private var uMvp = 0
    private var uStMatrix = 0
    private var uTex = 0

    fun init() {
        egl.makeCurrent()
        program = buildProgram(VERT, FRAG)
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        uMvp = GLES20.glGetUniformLocation(program, "uMvp")
        uStMatrix = GLES20.glGetUniformLocation(program, "uStMatrix")
        uTex = GLES20.glGetUniformLocation(program, "uTex")

        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        oesTexture = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        surfaceTexture = SurfaceTexture(oesTexture)
        surfaceTexture.setDefaultBufferSize(viewWidth, viewHeight)
        videoSurface = Surface(surfaceTexture)

        buildSphere()
        Matrix.perspectiveM(proj, 0, 90f, viewWidth.toFloat() / viewHeight, 0.1f, 10f)
        GLES20.glViewport(0, 0, viewWidth, viewHeight)
    }

    fun surfaceTextureForSource(): SurfaceTexture = surfaceTexture

    fun setPose(yawDeg: Float, pitchDeg: Float, rollDeg: Float) {
        yaw = yawDeg; pitch = pitchDeg; roll = rollDeg
    }

    /** Draw one frame at the current pose using the latest source image. */
    fun drawFrame(ptsNs: Long) {
        surfaceTexture.updateTexImage()
        surfaceTexture.getTransformMatrix(stMatrix)

        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)

        Matrix.setIdentityM(view, 0)
        Matrix.rotateM(view, 0, roll, 0f, 0f, 1f)
        Matrix.rotateM(view, 0, pitch, 1f, 0f, 0f)
        Matrix.rotateM(view, 0, yaw, 0f, 1f, 0f)
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)

        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(uStMatrix, 1, false, stMatrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture)
        GLES20.glUniform1i(uTex, 0)

        sphere.position(0)
        GLES20.glEnableVertexAttribArray(aPos)
        // 3 position floats per vertex; the 2 UV floats in each stride are unused
        // (UV is derived from the position direction in the vertex shader).
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 5 * 4, sphere)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertexCount)
        GLES20.glDisableVertexAttribArray(aPos)

        egl.setPresentationTime(ptsNs)
        egl.swapBuffers()
    }

    fun release() {
        try { videoSurface.release() } catch (_: Exception) {}
        try { surfaceTexture.release() } catch (_: Exception) {}
        egl.release()
    }

    private fun buildSphere(rings: Int = 48, sectors: Int = 96, radius: Float = 2f) {
        val data = ArrayList<Float>()
        fun vertex(r: Int, s: Int) {
            val phi = Math.PI * r / rings
            val theta = 2.0 * Math.PI * s / sectors
            val x = (radius * sin(phi) * cos(theta)).toFloat()
            val y = (radius * cos(phi)).toFloat()
            val z = (radius * sin(phi) * sin(theta)).toFloat()
            val u = s.toFloat() / sectors
            val v = r.toFloat() / rings
            data.add(x); data.add(y); data.add(z); data.add(u); data.add(v)
        }
        for (r in 0 until rings) for (s in 0 until sectors) {
            vertex(r, s); vertex(r + 1, s); vertex(r, s + 1)
            vertex(r, s + 1); vertex(r + 1, s); vertex(r + 1, s + 1)
        }
        vertexCount = data.size / 5
        sphere = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        sphere.put(data.toFloatArray()).position(0)
    }

    private fun buildProgram(vs: String, fs: String): Int {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        return s
    }

    companion object {
        private const val VERT = """
            attribute vec3 aPos;
            uniform mat4 uMvp;
            varying vec2 vUv;
            void main() {
                // Equirectangular mapping from the sphere direction.
                vUv = vec2(atan(aPos.z, aPos.x) / 6.2831853 + 0.5,
                           acos(clamp(aPos.y / 2.0, -1.0, 1.0)) / 3.1415926);
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """
        private const val FRAG = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTex;
            uniform mat4 uStMatrix;
            varying vec2 vUv;
            void main() {
                vec2 uv = (uStMatrix * vec4(vUv, 0.0, 1.0)).xy;
                gl_FragColor = texture2D(uTex, uv);
            }
        """
    }
}
