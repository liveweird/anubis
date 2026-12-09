package ch.nokillswit.anubis

import java.io.File
import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins the Flyway checksum of every migration file (Hammurabi's test, ported). An APPLIED migration's bytes may never change,
 * comments included: Flyway validates stored checksums against the files at startup, so any edit to an already-applied migration
 * makes every existing store refuse to open with a checksum mismatch. Editing a listed file fails here, and the fix is to revert
 * the edit (a clarification belongs in `.claude/docs/persistence.md`), never to update the pinned value. A NEW migration adds one
 * line: compute it with the algorithm below, or read it from `flyway_schema_history` after a first local run.
 */
class MigrationChecksumTest {
    private val pinned = mapOf(
        "V1__create_store.sql" to -1186696498,
        "V2__keep_detail.sql" to 1777546050,
        "V3__baseline_acceptances.sql" to 1400145739,
        "V4__known_pairs.sql" to 1555134615,
        "V5__run_attempts.sql" to -1431881234,
        "V6__attempt_trouble_and_sweep_setting.sql" to -1944628242,
    )

    @Test
    fun `every migration file matches its applied Flyway checksum`() {
        val dir = File(System.getProperty("repo.root"), "core/src/main/resources/db/migration")
        val files = dir.listFiles { file -> file.name.endsWith(".sql") }.orEmpty().associate { it.name to flywayChecksum(it) }
        assertEquals(
            pinned.keys.sorted(),
            files.keys.sorted(),
            "Migration files and the pinned manifest must list the same set: add the new file's checksum here",
        )
        for ((name, expected) in pinned) {
            assertEquals(
                expected,
                files.getValue(name),
                "$name changed after being applied: revert the edit; existing stores would fail Flyway validation",
            )
        }
    }

    // Flyway's algorithm: CRC32 over each line's UTF-8 bytes (terminators excluded), BOM stripped.
    private fun flywayChecksum(file: File): Int {
        val crc = CRC32()
        file.readText().removePrefix("﻿").lineSequence().forEach { crc.update(it.toByteArray()) }
        return crc.value.toInt()
    }
}
