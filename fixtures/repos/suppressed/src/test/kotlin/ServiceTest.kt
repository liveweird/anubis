package sample

class ServiceTest {
    @Suppress("UNCHECKED_CAST")
    fun `a suppression in a test counts like any other`() {
        val text = "@Suppress in a string is no suppression"
        check(Service().cast<String>(text) == text)
    }
}
