-- The report app's database role (M3-2b, `.claude/docs/persistence.md`): it may read every table of the store and change nothing.
-- Plain SQL, run with psql as the store's owner (`scripts/app.sh` does it) against the store's database; it names no database and
-- holds no password. Idempotent: running it again changes nothing. The role is created NOLOGIN; the caller gives it a password and
-- LOGIN separately (ALTER ROLE anubis_report LOGIN PASSWORD ...), so no secret is ever in this file.
DO $$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'anubis_report') THEN
        CREATE ROLE anubis_report NOLOGIN;
    END IF;
END
$$;

GRANT USAGE ON SCHEMA public TO anubis_report;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO anubis_report;
-- Tables the owner creates later (a migration of a newer release) are readable the moment they exist.
ALTER DEFAULT PRIVILEGES FOR ROLE anubis IN SCHEMA public GRANT SELECT ON TABLES TO anubis_report;
