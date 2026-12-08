-- The report app's database role (M3-2b, `.claude/docs/persistence.md`): it may read every table of the store and change nothing.
-- Plain SQL, run with psql as the store's owner, a superuser (`scripts/app.sh` does it), against the store's database, in one
-- transaction that stops at the first error: psql -v ON_ERROR_STOP=1 -1 -f report-role.sql. It names no database (the current one
-- is read from the session) and holds no password. Idempotent, and it brings an EXISTING role back to the intended state: no
-- superuser, no database or role creation, no replication, no row-security bypass, no memberships in other roles, no privilege
-- but SELECT on the tables of `public` (a stray INSERT, a sequence or a function grant is withdrawn), no temporary tables or large
-- objects, no connection to any database but the store's, no advisory locks, at most 8 connections, no settings of its own but a
-- read-only default. The role is created NOLOGIN; the caller gives it a password and LOGIN separately (ALTER ROLE anubis_report
-- LOGIN PASSWORD ...), so no secret is ever in this file, and applying the file again keeps the login and password.
-- Not closed, because Postgres lets every role do it: the role can change ITS OWN password (ALTER ROLE ... PASSWORD). That takes
-- nothing from the store (the next apply, or `scripts/app.sh up`, sets the password back); it can only lock the app out.
DO $$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'anubis_report') THEN
        CREATE ROLE anubis_report NOLOGIN;
    END IF;
END
$$;

ALTER ROLE anubis_report NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
-- The app opens at most four calls at once and every call a pool of two connections: 8 is exactly that, and a leaked or abused login
-- cannot use up the server's connections (it counts across every database of the cluster).
ALTER ROLE anubis_report CONNECTION LIMIT 8;

-- Settings the role carries, set by whoever, cluster-wide or for one database (a `search_path`, a `statement_timeout`, a
-- `session_preload_libraries`...): all gone, so that the one default below is the whole of it.
ALTER ROLE anubis_report RESET ALL;
DO $$
DECLARE
    db record;
BEGIN
    FOR db IN SELECT datname FROM pg_database LOOP
        EXECUTE format('ALTER ROLE anubis_report IN DATABASE %I RESET ALL', db.datname);
    END LOOP;
END
$$;
-- A session default, not a wall (the role can switch it off for a transaction); the walls are the privileges below, and the app
-- opens its transactions read-only as well.
ALTER ROLE anubis_report SET default_transaction_read_only = on;

-- One database only: the store's. PUBLIC may connect to every database by default (`postgres`, `template1`, the rest of the
-- cluster); the role connects to the current one and nowhere else, and its own grants on the others are withdrawn too.
DO $$
DECLARE
    db record;
BEGIN
    FOR db IN SELECT datname FROM pg_database WHERE datallowconn AND datname <> current_database() LOOP
        EXECUTE format('REVOKE CONNECT ON DATABASE %I FROM PUBLIC', db.datname);
        EXECUTE format('REVOKE CONNECT ON DATABASE %I FROM anubis_report', db.datname);
    END LOOP;
    EXECUTE format('GRANT CONNECT ON DATABASE %I TO anubis_report', current_database());
END
$$;

-- The memberships of the role in other roles (pg_read_all_data, a writer role, ...), whoever granted them.
DO $$
DECLARE
    membership record;
BEGIN
    FOR membership IN
        SELECT granted.rolname AS role_name, grantor.rolname AS grantor_name
        FROM pg_auth_members AS m
        JOIN pg_roles AS granted ON granted.oid = m.roleid
        JOIN pg_roles AS member ON member.oid = m.member
        JOIN pg_roles AS grantor ON grantor.oid = m.grantor
        WHERE member.rolname = 'anubis_report'
    LOOP
        EXECUTE format('REVOKE %I FROM anubis_report GRANTED BY %I', membership.role_name, membership.grantor_name);
    END LOOP;
END
$$;

-- No temporary tables: they are DDL in a session of their own, outside the grants below. PUBLIC holds TEMPORARY by default.
DO $$
BEGIN
    EXECUTE format('REVOKE TEMPORARY ON DATABASE %I FROM PUBLIC', current_database());
    EXECUTE format('REVOKE CREATE, TEMPORARY ON DATABASE %I FROM anubis_report', current_database());
END
$$;

REVOKE CREATE ON SCHEMA public FROM anubis_report;
REVOKE ALL ON ALL TABLES IN SCHEMA public FROM anubis_report;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM anubis_report;
REVOKE ALL ON ALL FUNCTIONS IN SCHEMA public FROM anubis_report;

GRANT USAGE ON SCHEMA public TO anubis_report;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO anubis_report;
-- Large objects: PUBLIC may create them (stock Postgres); a role that only reads must not. The functions the client's lo_creat
-- and lo_create call, and lo_from_bytea, go to the owner and the superusers only.
REVOKE EXECUTE ON FUNCTION pg_catalog.lo_creat(integer), pg_catalog.lo_create(oid), pg_catalog.lo_from_bytea(oid, bytea) FROM PUBLIC;
-- Advisory locks: PUBLIC may take them in the store's database, and the keep (`anubis run`) serialises on one. A role that only reads
-- must not be able to hold that lock and stall every run. The owner, a superuser, keeps using them (the keep lock, Flyway's lock).
DO $$
DECLARE
    fn record;
BEGIN
    FOR fn IN
        SELECT p.oid::regprocedure AS signature
        FROM pg_proc AS p
        WHERE p.pronamespace = 'pg_catalog'::regnamespace AND p.proname ~ '^pg_(try_)?advisory_(xact_)?lock(_shared)?$'
    LOOP
        EXECUTE format('REVOKE EXECUTE ON FUNCTION %s FROM PUBLIC', fn.signature);
    END LOOP;
END
$$;
-- Tables the owner creates later (a migration of a newer release) are readable the moment they exist; its functions are not
-- executable by everyone (PUBLIC holds EXECUTE on a new function by default).
ALTER DEFAULT PRIVILEGES FOR ROLE anubis IN SCHEMA public GRANT SELECT ON TABLES TO anubis_report;
ALTER DEFAULT PRIVILEGES FOR ROLE anubis REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;
