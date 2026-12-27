package libri.app.ink

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer

/** Where an ink's numbers go: a RuntimeShader (Android 13 and up) or an OpenGL program ([InkGl]). */
internal interface InkNumbers {
    fun setFloatUniform(name: String, vararg v: Float)
    /** An opaque color as the screen's own values, or 0 for none. */
    fun setColorUniform(name: String, color: Int)
}

/**
 * The inks before Android 13: the same programs run by OpenGL into a page-sized picture that is read back. Everything here
 * is on the ink thread. The context is current only while a page is drawn, so nothing of it is left on the thread.
 */
internal object InkGl {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE

    private val programs = HashMap<String, Program>()
    private val textures = HashMap<String, Texture>()

    /** The picture drawn into, and the memory it is read back to, kept per page size. */
    private var target = 0
    private var frame = 0
    private var width = 0
    private var height = 0
    private var pixels: ByteBuffer? = null

    /** A picture for the program to read; [key] tells one kept from the last page from a new one (null: always new). */
    class Input(val bitmap: Bitmap, val linear: Boolean = true, val key: String? = null)

    private class Texture(val id: Int, var width: Int = 0, var height: Int = 0, var key: String? = null)

    /** A compiled program and the numbers it takes. */
    private class Program(val id: Int) : InkNumbers {
        private val places = HashMap<String, Pair<Int, Int>>()

        init {
            val n = IntArray(1)
            GLES30.glGetProgramiv(id, GLES30.GL_ACTIVE_UNIFORMS, n, 0)
            val size = IntArray(1)
            val type = IntArray(1)
            for (i in 0 until n[0]) {
                val name = GLES30.glGetActiveUniform(id, i, size, 0, type, 0)
                places[name.substringBefore('[')] = GLES30.glGetUniformLocation(id, name) to type[0]
            }
        }

        /** A number the compiler found no use for has no place, and is left out. */
        override fun setFloatUniform(name: String, vararg v: Float) {
            val (at, type) = places[name] ?: return
            when (type) {
                GLES30.GL_FLOAT -> GLES30.glUniform1fv(at, v.size, v, 0)
                GLES30.GL_FLOAT_VEC2 -> GLES30.glUniform2fv(at, v.size / 2, v, 0)
                GLES30.GL_FLOAT_VEC3 -> GLES30.glUniform3fv(at, v.size / 3, v, 0)
                GLES30.GL_FLOAT_VEC4 -> GLES30.glUniform4fv(at, v.size / 4, v, 0)
            }
        }

        override fun setColorUniform(name: String, color: Int) =
            setFloatUniform(name, (color shr 16 and 255) / 255f, (color shr 8 and 255) / 255f, (color and 255) / 255f, (color ushr 24) / 255f)

        fun read(name: String, unit: Int) { places[name]?.let { GLES30.glUniform1i(it.first, unit) } }
    }

    /**
     * A page inked by `agsl` with the numbers `set` gives it and the pictures it reads by name. Throws when the phone will
     * not take the program or runs out of memory.
     */
    fun draw(agsl: String, w: Int, h: Int, inputs: Map<String, Input>, set: (InkNumbers) -> Unit): Bitmap {
        begin()
        try {
            sized(w, h)
            val program = programs.getOrPut(agsl) { Program(link(ShaderGl.VERTEX, ShaderGl.of(agsl))) }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frame)
            GLES30.glViewport(0, 0, w, h)
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glDisable(GLES30.GL_DITHER)
            GLES30.glUseProgram(program.id)
            set(program)
            inputs.entries.forEachIndexed { unit, (name, input) ->
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
                val t = upload(name, input)
                program.read(name, unit)
                program.setFloatUniform("${name}Size", t.width.toFloat(), t.height.toFloat())
            }
            // In bands, so the screen's own drawing gets its turn on a slow chip.
            GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
            var y = 0
            while (y < h) {
                GLES30.glScissor(0, y, w, minOf(BAND, h - y))
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
                GLES30.glFlush()
                y += BAND
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            val out = pixels!!
            out.rewind()
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, out)
            check("the page")
            out.rewind()
            val picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(out) }
            val hardware = picture.copy(Bitmap.Config.HARDWARE, false) ?: return picture
            picture.recycle()
            return hardware
        } catch (e: RuntimeException) {
            // What was half made is made again by the next page, if there is one.
            drop()
            throw e
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        }
    }

    /** Whether the picture kept for `name` is `key`'s, so it need not be made again. */
    fun has(name: String, key: String): Boolean = textures[name]?.key == key

    /** Lets go of the page-sized pictures; the programs stay, as compiling them is the slow part of an ink's first page. */
    fun dropPictures() {
        if (context == EGL14.EGL_NO_CONTEXT) return
        try { begin() } catch (e: RuntimeException) { return }
        val ids = textures.values.map { it.id } + target
        GLES30.glDeleteTextures(ids.size, ids.toIntArray(), 0)
        GLES30.glDeleteFramebuffers(1, intArrayOf(frame), 0)
        textures.clear()
        target = 0
        frame = 0
        pixels = null
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
    }

    /** Lets go of everything; the next page makes it again. */
    private fun drop() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            // The programs and pictures go with their context. The display is the app's own drawing's too: never ended here.
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        }
        display = EGL14.EGL_NO_DISPLAY
        context = EGL14.EGL_NO_CONTEXT
        surface = EGL14.EGL_NO_SURFACE
        programs.clear()
        textures.clear()
        target = 0
        frame = 0
        width = 0
        height = 0
        pixels = null
    }

    private fun begin() {
        if (context == EGL14.EGL_NO_CONTEXT) {
            val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            if (d == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(d, version, 0, version, 1)) throw IllegalStateException("no OpenGL display")
            display = d
            val configs = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            val wanted = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE,
            )
            if (!EGL14.eglChooseConfig(d, wanted, 0, configs, 0, 1, n, 0) || n[0] == 0) throw IllegalStateException("no OpenGL ES 3")
            context = EGL14.eglCreateContext(d, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            surface = EGL14.eglCreatePbufferSurface(d, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        }
        if (context == EGL14.EGL_NO_CONTEXT || !EGL14.eglMakeCurrent(display, surface, surface, context)) {
            val error = EGL14.eglGetError()
            drop()
            throw IllegalStateException("no OpenGL context: $error")
        }
    }

    private fun sized(w: Int, h: Int) {
        if (frame != 0 && w == width && h == height) return
        val id = IntArray(1)
        if (frame != 0) {
            id[0] = frame; GLES30.glDeleteFramebuffers(1, id, 0)
            id[0] = target; GLES30.glDeleteTextures(1, id, 0)
        }
        GLES30.glGenTextures(1, id, 0)
        target = id[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, w, h)
        GLES30.glGenFramebuffers(1, id, 0)
        frame = id[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frame)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, target, 0)
        if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) throw IllegalStateException("no picture to draw in")
        width = w
        height = h
        pixels = ByteBuffer.allocateDirect(w * h * 4)
    }

    /** The picture as this name's texture, on the unit now active. */
    private fun upload(name: String, input: Input): Texture {
        val t = textures.getOrPut(name) { IntArray(1).let { GLES30.glGenTextures(1, it, 0); Texture(it[0]) } }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t.id)
        if (input.key != null && input.key == t.key) return t
        val filter = if (input.linear) GLES30.GL_LINEAR else GLES30.GL_NEAREST
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val b = input.bitmap
        if (t.width == b.width && t.height == b.height) GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, b)
        else GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, b, 0)
        t.width = b.width
        t.height = b.height
        t.key = input.key
        return t
    }

    private fun link(vertex: String, fragment: String): Int {
        val program = GLES30.glCreateProgram()
        for ((kind, source) in listOf(GLES30.GL_VERTEX_SHADER to vertex, GLES30.GL_FRAGMENT_SHADER to fragment)) {
            val s = GLES30.glCreateShader(kind)
            GLES30.glShaderSource(s, source)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw IllegalStateException("not compiled: ${GLES30.glGetShaderInfoLog(s)}")
            GLES30.glAttachShader(program, s)
            GLES30.glDeleteShader(s)
        }
        GLES30.glLinkProgram(program)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("not linked: ${GLES30.glGetProgramInfoLog(program)}")
        return program
    }

    private fun check(what: String) {
        val e = GLES30.glGetError()
        if (e != GLES30.GL_NO_ERROR) throw IllegalStateException("OpenGL error $e in $what")
    }

    /** Rows drawn at a time. */
    private const val BAND = 128
}
