@file:Suppress("MagicNumber")

package sample

/** The rule of the house: never add an uncommented @Suppress("Anything"). */
class Service {
    private val rule = "a justified @Suppress(\"X\") needs a comment"
    private val sample = """
        @Suppress("unused")
        fun fixture() = Unit
    """.trimIndent()

    @Suppress("TooGenericExceptionCaught") // the boundary: every failure becomes a result
    fun guarded(block: () -> Unit) = try {
        block()
    } catch (e: Exception) {
        println("$rule ${sample.length} ${e.message ?: "/* no message */"}")
    }

    // The caller's reified type checks the cast.
    @Suppress("UNCHECKED_CAST")
    fun <T> cast(value: Any): T = value as T

    @Suppress("LongParameterList")
    fun wide(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int) = a + b + c + d + e + f + g + 42
}
