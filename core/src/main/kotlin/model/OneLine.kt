package ch.nokillswit.anubis.model

private val WHITESPACE = Regex("\\s+")

/** The message of this error as one line, whatever it holds; the class name when it has none. */
fun Throwable.oneLine(): String = message.orEmpty().replace(WHITESPACE, " ").trim().ifEmpty { javaClass.simpleName }
