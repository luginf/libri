package libri.app.ink

/**
 * An ink's AGSL program (Shaders) as OpenGL ES 3.0's, for Android before 13, which has no RuntimeShader. The two languages
 * are near enough that a change of names does it, so there is one program to keep. A page's pixel is the same place in
 * both: the picture is drawn, and read back, from its top row down.
 */
internal object ShaderGl {
    /** Covers the page with one triangle; needs no vertices of its own. */
    const val VERTEX = """#version 300 es
        void main() { gl_Position = vec4(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0, 0.0, 1.0); }
    """

    fun of(agsl: String): String {
        val body = agsl
            .replace(INPUT) { val n = it.groupValues[1]; "uniform sampler2D $n; uniform vec2 ${n}Size; vec4 read_$n(vec2 q) { return textureLod($n, q / ${n}Size, 0.0); }" }
            .replace(EVAL, "read_$1(")
            .replace("layout(color) ", "")
            .replace(MAIN, "vec4 inked(")
            .replace(VECTOR, "vec$1")
        return "#version 300 es\nprecision highp float;\nprecision highp int;\nprecision highp sampler2D;\nout vec4 pixel;\n$body\nvoid main() { pixel = inked(gl_FragCoord.xy); }\n"
    }

    private val INPUT = Regex("""uniform shader (\w+);""")
    private val EVAL = Regex("""\b(\w+)\.eval\(""")
    private val MAIN = Regex("""\bhalf4 main\(""")
    private val VECTOR = Regex("""\b(?:half|float)([234])\b""")
}
