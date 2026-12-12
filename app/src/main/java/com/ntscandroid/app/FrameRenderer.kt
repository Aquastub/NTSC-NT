package com.ntscandroid.app

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import java.nio.ByteBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.min

/** Double-buffer hand-off between the analysis thread (producer) and the GL thread (consumer). */
class FrameStore {
    private val lock = Any()
    private var front: ByteBuffer? = null
    private var w = 0
    private var h = 0
    private var version = 0L

    /** Publish [buf] as the newest frame; returns the previous front buffer for re-use (may be null). */
    fun swap(buf: ByteBuffer, w: Int, h: Int): ByteBuffer? = synchronized(lock) {
        val old = front
        front = buf
        this.w = w
        this.h = h
        version++
        old
    }

    fun read(block: (ByteBuffer?, Int, Int, Long) -> Unit) = synchronized(lock) {
        val readView = front?.duplicate()?.apply { clear() }
        block(readView, w, h, version)
    }
}

/** OpenGL ES 3.0 renderer: uploads the processed RGBA frame and draws it letter-boxed. */
class FrameRenderer(private val store: FrameStore) : GLSurfaceView.Renderer {
    private var program = 0
    private var tex = 0
    private var surfW = 1
    private var surfH = 1
    private var uploadedVersion = -1L
    private var texW = 0
    private var texH = 0
    @Volatile private var nightVision = false
    @Volatile private var fisheye = false
    @Volatile private var fisheyeStrength = 0.10f

    fun setEffects(night: Boolean, fish: Boolean, strength: Float = 0.10f) {
        nightVision = night
        fisheye = fish
        fisheyeStrength = strength.coerceIn(0f, 0.35f)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        program = GlUtil.program()
        tex = GlUtil.createTexture()
        uploadedVersion = -1L
        texW = 0
        texH = 0
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfW = width
        surfH = height
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glViewport(0, 0, surfW, surfH)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        store.read { buf, w, h, ver ->
            if (buf == null || w == 0 || h == 0) return@read
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
            if (ver != uploadedVersion) {
                buf.clear()
                if (w != texW || h != texH) {
                    GLES30.glTexImage2D(
                        GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                        GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf
                    )
                    texW = w; texH = h
                } else {
                    GLES30.glTexSubImage2D(
                        GLES30.GL_TEXTURE_2D, 0, 0, 0, w, h,
                        GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf
                    )
                }
                uploadedVersion = ver
            }
            val s = min(surfW.toFloat() / w, surfH.toFloat() / h)
            val dw = (w * s).toInt()
            val dh = (h * s).toInt()
            GLES30.glViewport((surfW - dw) / 2, (surfH - dh) / 2, dw, dh)
            GLES30.glUseProgram(program)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "u_tex"), 0)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "u_night"), if (nightVision) 1f else 0f)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "u_fisheye"), if (fisheye) fisheyeStrength else 0f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
    }
}
