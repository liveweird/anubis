-- V6: two facts an attempt needs that its exit code cannot say (0.26.0, "runner health", review of V5). V5 is applied and never edited.
--
-- trouble: the run had trouble (a Toadie report that failed or was refused, a store that failed, a row or known pair that could not be
-- assessed, a crash) even when its exit code is 1: a run with a FAIL result and a failed report exits 1 (a FAIL wins over an ERROR in the
-- exit code), and so it must not count as a good hour. The runner health reads "an error" as `exit_code NOT IN (0, 1) OR trouble`.
-- Older rows are false: what their exit codes said stands.
--
-- sweep_hours: the sweep setting the attempt ran under. A SWEEP attempt records its `--since-last` hours; a DUE attempt records the loop's
-- `ANUBIS_SWEEP_HOURS` (the loop passes it as `--sweep-hours`): 0 means the sweep is switched off, N >= 1 the hours between sweeps, and
-- NULL (every V5 row, and a run that was told nothing) that it is not known. The health judges a sweep by the newest due attempt's
-- setting, so a sweep that is switched off, or set to every 48 hours, is not called late.
--
-- interval_seconds: the loop's interval between due runs (`ANUBIS_DUE_INTERVAL`, passed as `--interval-seconds`; NULL for V5 rows and runs
-- that were not told). The health calls the runner late after twice the newest due attempt's interval (at least two hours), so a runner
-- set to every three hours is not late for ever.
ALTER TABLE run_attempts ADD COLUMN trouble BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE run_attempts ADD COLUMN sweep_hours INT;
ALTER TABLE run_attempts ADD COLUMN interval_seconds INT;
