package ch.nokillswit.anubis.store

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable

// Query-only table objects: the schema is Flyway's (`db/migration`), never created from here. An enum column holds the enum's NAME.

internal object RunsTable : Table("runs") {
    val runId = text("run_id")
    val kind = text("kind")
    val anubisVersion = text("anubis_version")
    val startedAt = long("started_at")
    val finishedAt = long("finished_at")
}

internal object ResultsTable : LongIdTable("results") {
    val runId = text("run_id")
    val repo = text("repo")
    val pack = text("pack")
    val verdict = text("verdict")
    val score = integer("score").nullable()
    val commitSha = text("commit_sha").nullable()
}

internal object MeasurementsTable : Table("measurements") {
    val resultId = long("result_id")
    val checkId = text("check_id")
    val name = text("name")
    val value = double("value")
    val unit = text("unit")
    val direction = text("direction")
    val baseline = double("baseline").nullable()
    val provenanceSource = text("provenance_source").nullable()
    val provenanceVersion = text("provenance_version").nullable()
}

internal object BaselinesTable : Table("baselines") {
    val repo = text("repo")
    val pack = text("pack")
    val checkId = text("check_id")
    val measurement = text("measurement")
    val value = double("value")
    val direction = text("direction")
    val runId = text("run_id")
    val setAt = long("set_at")
}

internal object BaselineAcceptancesTable : Table("baseline_acceptances") {
    val id = long("id")
    val repo = text("repo")
    val pack = text("pack")
    val checkId = text("check_id")
    val measurement = text("measurement")
    val oldValue = double("old_value").nullable()
    val newValue = double("new_value")
    val reason = text("reason")
    val acceptedAt = long("accepted_at")
    val resultId = long("result_id")
}

internal object KnownPairsTable : Table("known_pairs") {
    val rule = text("rule")
    val pack = text("pack")
    val entityId = long("entity_id")
    val repo = text("repo")
    val firstSeenAt = long("first_seen_at")
    val lastSeenAt = long("last_seen_at")
    val lastTriedAt = long("last_tried_at").nullable()
    val lastReportedAt = long("last_reported_at").nullable()
}

internal object ChecksTable : Table("checks") {
    val resultId = long("result_id")
    val checkId = text("check_id")
    val durationMs = long("duration_ms").nullable()
    val error = text("error").nullable()
    val notApplicable = text("not_applicable").nullable()
    val provenanceSource = text("provenance_source").nullable()
    val provenanceVersion = text("provenance_version").nullable()
    val findingCount = integer("finding_count")
}

internal object ThresholdsTable : Table("thresholds") {
    val resultId = long("result_id")
    val ordinal = integer("ordinal")
    val checkId = text("check_id")
    val measurement = text("measurement")
    val boundKind = text("bound_kind")
    val boundLimit = double("bound_limit").nullable()
    val value = double("value").nullable()
    val margin = double("margin").nullable()
    val outcome = text("outcome")
    val reason = text("reason").nullable()
}

internal object FindingsTable : Table("findings") {
    val resultId = long("result_id")
    val checkId = text("check_id")
    val ordinal = integer("ordinal")
    val path = text("path")
    val line = integer("line").nullable()
    val severity = text("severity")
    val message = text("message")
}

// What the history read side needs besides the store's own tables: Flyway's record of the applied migrations, and the catalog
// (visible to a role only for the tables it may read), to tell "never migrated" from "migrated".

internal object FlywayHistoryTable : Table("flyway_schema_history") {
    // NULL only for a repeatable migration, which the store has none of; the reader asks for the versioned rows.
    val version = text("version")
    val success = bool("success")
}

internal object InformationSchemaTables : Table("information_schema.tables") {
    val schema = text("table_schema")
    val name = text("table_name")
}

internal object InformationSchemaColumns : Table("information_schema.columns") {
    val schema = text("table_schema")
    val table = text("table_name")
    val name = text("column_name")
}

internal object RunAttemptsTable : Table("run_attempts") {
    val id = long("id")
    val kind = text("kind")
    val startedAt = long("started_at")
    val finishedAt = long("finished_at")
    val exitCode = integer("exit_code")
    val results = integer("results")
    val runId = text("run_id").nullable()
    val note = text("note").nullable()
    val trouble = bool("trouble")
    val sweepHours = integer("sweep_hours").nullable()
    val intervalSeconds = integer("interval_seconds").nullable()
}
