package com.auralis

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The Orrery's space, in three dimensions: a shader traces planets, clouds, the black hole and the wormhole live on
 * the graphics chip, on its own thread, into a picture the game lays behind its tiles. The thread ends by itself a few
 * seconds after the last frame is asked for.
 */
internal class SpaceRenderer {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var latest: Bitmap? = null
    @Volatile private var busy = false
    private var asked = 0L
    /** True once this phone has turned out unable to draw it. */
    @Volatile var failed = false
        private set

    // Touched only on the drawing thread.
    private var display: EGLDisplay? = null
    private var context: EGLContext? = null
    private var surface: EGLSurface? = null
    private var config: EGLConfig? = null
    private var program = 0
    private var wide = 0
    private var tall = 0
    private var across = 360
    private var cost = 20f
    private var pixels: ByteBuffer? = null
    private val pictures = arrayOfNulls<Bitmap>(3)
    private var next = 0
    private val places = IntArray(NAMES.size)

    private val stop = Runnable {
        synchronized(this) {
            // A frame may have been asked for while this waited its turn.
            if (SystemClock.elapsedRealtime() - asked < IDLE_MS) return@Runnable
            release()
            thread?.quitSafely()
            thread = null
            handler = null
            busy = false
        }
    }

    /**
     * Asks for a frame shaped [width] by [height] and returns the newest one finished. [values] follow [NAMES].
     * Away from the main thread (a still picture) it waits for this very frame.
     */
    fun frame(width: Float, height: Float, values: FloatArray): Bitmap? {
        if (failed) return null
        val wait = Looper.myLooper() != Looper.getMainLooper()
        val done = CountDownLatch(1)
        synchronized(this) {
            val on = handler ?: HandlerThread("orrery-space").let { t ->
                t.start()
                thread = t
                Handler(t.looper).also { handler = it }
            }
            on.removeCallbacks(stop)
            asked = SystemClock.elapsedRealtime()
            if (wait || !busy) {
                busy = true
                val shape = height / width
                on.post {
                    try {
                        render(shape, values)
                    } catch (e: RuntimeException) {
                        failed = true
                    } finally {
                        busy = false
                        done.countDown()
                    }
                }
            }
            on.postDelayed(stop, IDLE_MS)
        }
        if (wait) done.await(2, TimeUnit.SECONDS)
        return latest
    }

    private fun render(shape: Float, values: FloatArray) {
        val began = SystemClock.elapsedRealtime()
        val w = across
        val h = (w * shape).toInt().coerceIn(2, 1400)
        if (context == null) start()
        if (w != wide || h != tall) resize(w, h)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "uRes"), w.toFloat(), h.toFloat())
        for (i in values.indices) GLES20.glUniform1f(places[i], values[i])
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
        val buffer = pixels!!
        buffer.rewind()
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR)
        var picture = pictures[next]
        if (picture == null || picture.width != w || picture.height != h) {
            picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            pictures[next] = picture
        }
        buffer.rewind()
        picture.copyPixelsFromBuffer(buffer)
        latest = picture
        next = (next + 1) % pictures.size

        // Sharper on a fast phone, softer on a slow one, so it keeps moving smoothly.
        cost = cost * 0.9f + (SystemClock.elapsedRealtime() - began).coerceAtMost(200) * 0.1f
        if (cost > 30f && across > 200) { across -= 40; cost = 22f }
        else if (cost < 12f && across < 440) { across += 40; cost = 20f }
    }

    private fun start() {
        val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(d, version, 0, version, 1))
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val wanted = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE)
        check(EGL14.eglChooseConfig(d, wanted, 0, configs, 0, 1, count, 0) && count[0] > 0)
        display = d
        config = configs[0]
        context = EGL14.eglCreateContext(d, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT)
        wide = 0
    }

    private fun resize(w: Int, h: Int) {
        surface?.let { EGL14.eglDestroySurface(display, it) }
        surface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, surface, surface, context))
        if (program == 0) build()
        GLES20.glViewport(0, 0, w, h)
        pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        wide = w
        tall = h
    }

    private fun shader(type: Int, source: String): Int {
        val id = GLES20.glCreateShader(type)
        GLES20.glShaderSource(id, source)
        GLES20.glCompileShader(id)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { GLES20.glGetShaderInfoLog(id) }
        return id
    }

    private fun build() {
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, shader(GLES20.GL_VERTEX_SHADER, "attribute vec2 a;void main(){gl_Position=vec4(a,0.0,1.0);}"))
        GLES20.glAttachShader(id, shader(GLES20.GL_FRAGMENT_SHADER, SPACE_SHADER))
        GLES20.glLinkProgram(id)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { GLES20.glGetProgramInfoLog(id) }
        GLES20.glUseProgram(id)
        program = id
        for (i in NAMES.indices) places[i] = GLES20.glGetUniformLocation(id, NAMES[i])

        val corners = ByteBuffer.allocateDirect(24).order(ByteOrder.nativeOrder()).asFloatBuffer()
        corners.put(floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)).rewind()
        val a = GLES20.glGetAttribLocation(id, "a")
        GLES20.glEnableVertexAttribArray(a)
        GLES20.glVertexAttribPointer(a, 2, GLES20.GL_FLOAT, false, 0, corners)
        corner = corners

        // The grain that every cloud, rock and continent is shaped from.
        val random = Random(7)
        val red = ByteArray(256 * 256).also { random.nextBytes(it) }
        val grain = ByteBuffer.allocateDirect(256 * 256 * 4)
        for (y in 0 until 256) for (x in 0 until 256) {
            grain.put(red[y * 256 + x])
            grain.put(red[((y - 17) and 255) * 256 + ((x - 37) and 255)])
            grain.put(0)
            grain.put(-1)
        }
        grain.rewind()
        val texture = IntArray(1)
        GLES20.glGenTextures(1, texture, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[0])
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 256, 256, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, grain)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(id, "uTex"), 0)
    }

    /** Held so the corners stay in memory for as long as they are drawn from. */
    private var corner: java.nio.FloatBuffer? = null

    private fun release() {
        val d = display ?: return
        EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        surface?.let { EGL14.eglDestroySurface(d, it) }
        context?.let { EGL14.eglDestroyContext(d, it) }
        display = null
        context = null
        surface = null
        corner = null
        program = 0
        wide = 0
    }

    companion object {
        private const val IDLE_MS = 4000L
        val NAMES = arrayOf("uTime", "uGone", "uSpeed", "uLift", "uLand", "uBeat", "uThrust", "uT1", "uQ1", "uT2", "uQ2")
    }
}
