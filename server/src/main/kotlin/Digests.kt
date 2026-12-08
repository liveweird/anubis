package ch.nokillswit.anubis.server

import java.security.MessageDigest
import java.util.HexFormat

/** SHA-256 of [text]'s UTF-8 bytes: what is compared, indexed and kept of a secret instead of the secret itself. */
internal fun sha256(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

/** [sha256] as lowercase hex: the key of an in-memory index. */
internal fun sha256Hex(text: String): String = HexFormat.of().formatHex(sha256(text))

/** How a secret shows in a `toString`: whether there is one, never its length or any of it. */
internal fun maskedSecret(value: String?): String = if (value == null) "null" else "***"
