package ch.nokillswit.anubis.secrets

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission

/**
 * A secret kept in a file only its owner may read (DESIGN.md §11 "Secrets": keys travel by file path, never in a message or an
 * argument): the GitHub token, the Toadie `report` key.
 */
object SecretFile {
    private val GROUP_OR_OTHERS = setOf(
        PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE,
        PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE,
    )

    /**
     * The secret in [file], named [what] in messages ("the GitHub token"), or null when there is no such file. A file that others
     * may read, that cannot be read, or that does not hold one printable token is refused with an [IllegalArgumentException]
     * whose message never carries the file's content.
     */
    fun read(file: Path, what: String): String? {
        // notExists, not !exists: a file whose existence cannot be checked (a parent without search permission) is refused below.
        if (Files.notExists(file)) return null
        val content = try {
            require(permissions(file, what).none { it in GROUP_OR_OTHERS }) {
                "the $what file $file may be read by others: chmod 600 it"
            }
            Files.readString(file)
        } catch (e: IOException) {
            throw IllegalArgumentException("the $what file $file cannot be read (${e.javaClass.simpleName})", e)
        }
        val secret = content.trim()
        // Printable ASCII only: a control character would end up in an HTTP library's error message, the secret with it.
        require(secret.isNotEmpty() && secret.all { it in '!'..'~' }) { "the $what file $file does not hold one token" }
        return secret
    }

    private fun permissions(file: Path, what: String): Set<PosixFilePermission> = try {
        Files.getPosixFilePermissions(file)
    } catch (e: UnsupportedOperationException) {
        throw IllegalArgumentException("the $what file $file is on a file system without owner-only permissions", e)
    }
}
