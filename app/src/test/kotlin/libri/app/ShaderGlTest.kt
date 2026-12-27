package libri.app

import libri.app.ink.ShaderGl
import libri.app.ink.Shaders
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The inks' AGSL as OpenGL's language: nothing of AGSL's own is left in it. */
class ShaderGlTest {
    @Test fun nothingOfAgslIsLeft() {
        for (agsl in listOf(Shaders.INK, Shaders.LAB)) {
            val gl = ShaderGl.of(agsl).replace(Regex("//.*"), "")
            assertFalse(Regex("""\b(half|float)\d\b|\.eval\(|uniform shader|layout\(color\)""").containsMatchIn(gl))
            assertTrue(gl.startsWith("#version 300 es\n"))
            for (name in Regex("""uniform shader (\w+);""").findAll(agsl).map { it.groupValues[1] }) assertTrue(name, "vec4 read_$name(vec2 q)" in gl)
        }
    }
}
