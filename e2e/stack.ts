import { execFileSync, spawnSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import { chmodSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { join, resolve } from "node:path";
import { request } from "@playwright/test";

/**
 * The stack the suite runs against, started by global-setup.ts and removed again by its teardown: a store project `anubis-e2e` on
 * 25441 and an app project `anubis-app-e2e` on 28091, both made by the repo's own scripts (`scripts/store.sh`, `scripts/app.sh`)
 * through their override variables, so nothing here touches the real store (`anubis`, 5441), the real app (`anubis-app`, 8491),
 * `~/.config/anubis`, Toadie (:8081) or any other container, volume or port. The keystore is a volume of the app's project
 * (`anubis-app-e2e_tls`), removed with the others.
 *
 * The runner (`startRunner`, called by tests/runner.spec.ts AFTER every other spec, since it adds a run, a known pair and an attempt to
 * the seeded store) is a third project, `anubis-runner-e2e`, made by `scripts/schedule.sh` with its own override variables: a stub
 * Toadie (stub-toadie/server.mjs) in a container of its own on a throwaway network, and two throwaway 0600 files (a report key and a
 * dummy GitHub token) in `build/e2e-runner/`, which the teardown removes. It never touches `anubis-schedule`, `toadie_default`,
 * `anubis_default`, the real key or token files or the real store (the script's fuse refuses all of them for any other project).
 */
const ROOT = resolve(import.meta.dirname, "..");
/** Where a run keeps the logs of the two projects' containers before it removes them (CI uploads it; it holds no secret). */
const LOGS_DIR = join(import.meta.dirname, "stack-logs");
const STORE_PROJECT = "anubis-e2e";
const APP_PROJECT = "anubis-app-e2e";
const RUNNER_PROJECT = "anubis-runner-e2e";
const STORE_PORT = 25441;
const APP_PORT = 28091;
/** The stub Toadie's port on the host's loopback (a stand-in for Toadie's :8081; the runner reaches it on its network, as `toadie-stub:8081`). */
const STUB_PORT = 28081;
export const STUB_URL = `http://127.0.0.1:${STUB_PORT}`;
/** What the runner part names: the stub's container and network, the host name the runner calls it by, and the throwaway files' directory. */
const STUB_CONTAINER = "anubis-e2e-toadie-stub";
const TOADIE_NETWORK = "anubis-e2e-toadie";
const STUB_HOST = "toadie-stub";
const RUNNER_FILES = join(ROOT, "build", "e2e-runner");
const KEY_FILE = join(RUNNER_FILES, "toadie-report.key");
const TOKEN_FILE = join(RUNNER_FILES, "github.token");
/** The one account's sign-in: the committed defaults of `ops/app/compose.yaml` (the family's way), which the app's log warns about at start. */
export const APP_EMAIL = "admin@anubis.local";
export const APP_PASSWORD = "changeme";
/** The app, single origin (the SPA and the API), on the host's loopback; the suite browses with `ignoreHTTPSErrors`. */
export const BASE_URL = `https://127.0.0.1:${APP_PORT}`;

/** The images the suite's projects build: compose's `<project>-<service>` for the service `app` of `ops/app/compose.yaml` and `anubis-runner` of `ops/schedule/compose.yaml`. */
const OWN_IMAGES = [`${APP_PROJECT}-app`, `${RUNNER_PROJECT}-anubis-runner`];

/** The volumes this suite may remove: the compose volumes of its own three projects, and nothing else. */
const OWN_VOLUME = new RegExp(`^(${STORE_PROJECT}|${APP_PROJECT}|${RUNNER_PROJECT})_[A-Za-z0-9_.-]+$`);

/** Docker for OrbStack when DOCKER_HOST is unset and its socket is there (what `scripts/gates.sh` does for Testcontainers). */
function dockerHost(): Record<string, string> {
  const orbstack = join(homedir(), ".orbstack", "run", "docker.sock");
  return process.env.DOCKER_HOST === undefined && existsSync(orbstack) ? { DOCKER_HOST: `unix://${orbstack}` } : {};
}

/** The JDK of the Gradle (seed) calls: JAVA_HOME as given, else mise's pin (as `scripts/gates.sh`), else whatever is on the PATH. */
function javaHome(): string | undefined {
  if (process.env.JAVA_HOME) return process.env.JAVA_HOME;
  try {
    return execFileSync("mise", ["where", "java"], { encoding: "utf8", stdio: ["ignore", "pipe", "ignore"] }).trim() || undefined;
  } catch {
    return undefined;
  }
}

/** The environment of every script and tool call: the override variables of `store.sh` and `app.sh`, ALL of them, pointing into the stack or at the defaults. */
function stackEnv(): NodeJS.ProcessEnv {
  const home = javaHome();
  return {
    ...process.env,
    ...dockerHost(),
    ...(home ? { JAVA_HOME: home } : {}),
    ANUBIS_STORE_PROJECT: STORE_PROJECT,
    ANUBIS_STORE_PORT: String(STORE_PORT),
    ANUBIS_APP_PROJECT: APP_PROJECT,
    ANUBIS_APP_PORT: String(APP_PORT),
    ANUBIS_APP_EMAIL: APP_EMAIL,
    ANUBIS_APP_PASSWORD: APP_PASSWORD,
  };
}

/** Runs a program (`docker`, or a script of the repo by its path under the root) with [env] (the stack's by default), its output on ours. */
function run(command: string, args: string[], env: NodeJS.ProcessEnv = stackEnv()): void {
  const program = command.includes("/") ? join(ROOT, command) : command;
  execFileSync(program, args, { cwd: ROOT, env, stdio: "inherit" });
}

/** Removes the compose volumes of the suite's two projects. A name that is not `anubis-e2e_*` or `anubis-app-e2e_*` is never touched. */
function removeOwnVolumes(): void {
  const names = execFileSync("docker", ["volume", "ls", "--quiet"], { env: stackEnv(), encoding: "utf8" }).split("\n");
  for (const name of names.map((line) => line.trim()).filter((line) => OWN_VOLUME.test(line))) {
    run("docker", ["volume", "rm", name]);
  }
}

/** Removes the images the suite built (compose names them `<project>-<service>`): those exact names, and nothing else, if they are there. */
function removeOwnImages(): void {
  for (const image of OWN_IMAGES) {
    const present = execFileSync("docker", ["image", "ls", "--quiet", image], { env: stackEnv(), encoding: "utf8" }).trim() !== "";
    if (present) run("docker", ["image", "rm", image]);
  }
}

/** Waits until the app says it is ready: its store answers and the schema is the one it reads. */
async function waitUntilReady(): Promise<void> {
  const client = await request.newContext({ baseURL: BASE_URL, ignoreHTTPSErrors: true });
  try {
    const deadline = Date.now() + 60_000;
    for (;;) {
      const answered = await client.get("/api/v1/ready", { timeout: 5_000 }).catch(() => null);
      if (answered?.ok()) return;
      if (Date.now() > deadline) throw new Error(`the app at ${BASE_URL} is not ready after 60 s (/api/v1/ready answered ${answered?.status() ?? "nothing"})`);
      await new Promise((done) => setTimeout(done, 1_000));
    }
  } finally {
    await client.dispose();
  }
}

/** The last 300 lines of the log of each container of [ids], headed by its id. */
function logsOf(ids: string[]): string {
  return ids.map((id) => {
    const logs = spawnSync("docker", ["logs", "--tail", "300", id], { env: stackEnv(), encoding: "utf8" });
    return `== ${id}\n${logs.stdout}${logs.stderr}`;
  }).join("\n");
}

/** The ids of the containers (all, stopped ones too) that match a `docker ps` filter. */
function containersWhere(filter: string): string[] {
  return execFileSync("docker", ["ps", "--all", "--quiet", "--filter", filter], { env: stackEnv(), encoding: "utf8" })
    .split("\n").map((line) => line.trim()).filter((line) => line !== "");
}

/** The last lines of every container's log of the suite's three projects and of the stub Toadie, one file each, so a red run can be read after the stack is gone. */
function saveLogs(): void {
  mkdirSync(LOGS_DIR, { recursive: true });
  for (const project of [STORE_PROJECT, APP_PROJECT, RUNNER_PROJECT]) {
    writeFileSync(join(LOGS_DIR, `${project}.log`), logsOf(containersWhere(`label=com.docker.compose.project=${project}`)));
  }
  writeFileSync(join(LOGS_DIR, `${STUB_CONTAINER}.log`), logsOf(containersWhere(`name=^${STUB_CONTAINER}$`)));
}

/**
 * The environment of EVERY `scripts/schedule.sh` call, `down` included: the script's default project is the user's real runner
 * (`anubis-schedule`), so no call may leave the project, the network, the URL or a file to its default. All of the script's override
 * variables are set here, whatever the developer's shell holds (`ANUBIS_SCHEDULE_ALLOW_CUSTOM` is emptied: it lifts a rule of the fuse).
 * The store's are stackEnv's. The first run is at once (a delay of 0) and the next one an hour away (the least the script allows is
 * 60 s: a second run would add a second error to the runner's health), so exactly one due run happens in a suite, and the daily
 * sweep is off (a sweep reads GitHub: the seed's kept sweep is days old, so the loop's would run).
 */
function runnerEnv(): NodeJS.ProcessEnv {
  return {
    ...stackEnv(),
    ANUBIS_SCHEDULE_PROJECT: RUNNER_PROJECT,
    ANUBIS_SCHEDULE_TOADIE_NETWORK: TOADIE_NETWORK,
    ANUBIS_SCHEDULE_TOADIE_URL: `http://${STUB_HOST}:8081`,
    ANUBIS_SCHEDULE_TOADIE_KEY_FILE: KEY_FILE,
    ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE: TOKEN_FILE,
    ANUBIS_SCHEDULE_ALLOW_CUSTOM: "",
    ANUBIS_SCHEDULE_FIRST_DELAY: "0",
    ANUBIS_SCHEDULE_INTERVAL: "3600",
    // A checked setting of scripts/schedule.sh (off, or whole hours; else refused): the loop's daily sweep would fetch the eight repos
    // of targets.yaml from GitHub.
    ANUBIS_SCHEDULE_SWEEP_HOURS: "off",
  };
}

/** `scripts/schedule.sh <args>` in the runner's own project (see [runnerEnv]); its output on ours. */
function schedule(args: string[]): void {
  run("scripts/schedule.sh", args, runnerEnv());
}

/** The stub Toadie's image: the Dockerfile's pinned node image (`FROM node:… AS web`, tag and digest), so Dependabot's bump of it moves the stub too; `docker run` pulls it when it is not local. */
function stubImage(): string {
  const match = /^FROM (node:\S+) AS web$/m.exec(readFileSync(join(ROOT, "Dockerfile"), "utf8"));
  if (match === null) throw new Error("the Dockerfile has no `FROM node:… AS web` line to take the stub's image from");
  return match[1];
}

/** Writes a file only its owner can read: the runner refuses any other (`scripts/schedule.sh` and the CLI's `SecretFile` both). */
function writeSecret(file: string, content: string): void {
  writeFileSync(file, content, { mode: 0o600 });
  // `mode` is only the mode of a NEW file, minus the umask: a file that was there keeps its own.
  chmodSync(file, 0o600);
}

/**
 * Starts the runner the way the user's own is started, on throwaway names (after the store and the app are up): a stub Toadie on a network
 * of its own, a throwaway report key (random, 0600, read by the stub from the same file) and a dummy GitHub token (0600), and
 * `scripts/schedule.sh up` for the project `anubis-runner-e2e` on the suite's store. The loop's first run starts at once. The next
 * `startStack` or the teardown removes all of it (`stopRunner`).
 */
export function startRunner(): void {
  const leftovers: string[] = [];
  stopRunner(leftovers);
  if (leftovers.length > 0) console.error(`[e2e] what an earlier runner left was not removed completely:\n  ${leftovers.join("\n  ")}`);
  mkdirSync(RUNNER_FILES, { recursive: true, mode: 0o700 });
  writeSecret(KEY_FILE, `${randomBytes(24).toString("hex")}\n`);
  writeSecret(TOKEN_FILE, `e2e-dummy-token-${randomBytes(8).toString("hex")}\n`);
  run("docker", ["network", "create", TOADIE_NETWORK]);
  // The stub runs as the host user, like the runner, to read the 0600 key file it is given; the root is read-only and nothing is written.
  const uid = process.getuid?.() ?? 1000;
  const gid = process.getgid?.() ?? 1000;
  run("docker", [
    "run", "--detach", "--name", STUB_CONTAINER, "--network", TOADIE_NETWORK, "--network-alias", STUB_HOST,
    "--publish", `127.0.0.1:${STUB_PORT}:8081`, "--user", `${uid}:${gid}`,
    "--read-only", "--cap-drop", "ALL", "--security-opt", "no-new-privileges:true",
    "--volume", `${join(ROOT, "e2e", "stub-toadie", "server.mjs")}:/stub/server.mjs:ro`,
    "--volume", `${join(ROOT, "core", "src", "test", "resources", "conformance-contract", "v1")}:/stub/contract:ro`,
    "--volume", `${KEY_FILE}:/stub/toadie-report.key:ro`,
    stubImage(), "node", "/stub/server.mjs",
  ]);
  schedule(["up"]);
}

/** The id of the runner's container (the service `anubis-runner` of the project `anubis-runner-e2e`), or an error when there is none. */
function runnerContainer(): string {
  const [id] = containersWhere(`label=com.docker.compose.project=${RUNNER_PROJECT}`);
  if (id === undefined) throw new Error("the runner's container is not there");
  return id;
}

/** What `docker exec` of [command] prints in the runner's container. */
export function runnerExec(command: string[]): string {
  return execFileSync("docker", ["exec", runnerContainer(), ...command], { env: stackEnv(), encoding: "utf8" });
}

/** The runner's own log, as `scripts/schedule.sh status` shows it (its last 40 lines, among a few more lines; no secret is in any of it). */
export function runnerStatus(): string {
  return execFileSync(join(ROOT, "scripts", "schedule.sh"), ["status"], { cwd: ROOT, env: runnerEnv(), encoding: "utf8" });
}

/** Runs [step]; a failure is noted in [failures] under [label] and never stops the steps after it. */
function tryStep(failures: string[], label: string, step: () => void): void {
  try {
    step();
  } catch (error) {
    failures.push(`${label}: ${error instanceof Error ? error.message : String(error)}`);
  }
}

/** Removes the runner part: the runner (container, image, workspace volume), the stub, its network and the throwaway files. Every step is tried. */
function stopRunner(failures: string[] = []): void {
  const attempt = (label: string, step: () => void): void => tryStep(failures, label, step);
  attempt("runner down", () => schedule(["down"]));
  attempt("stub", () => run("docker", ["rm", "--force", STUB_CONTAINER]));
  attempt("network", () => {
    const present = execFileSync("docker", ["network", "ls", "--quiet", "--filter", `name=^${TOADIE_NETWORK}$`], { env: stackEnv(), encoding: "utf8" });
    if (present.trim() !== "") run("docker", ["network", "rm", TOADIE_NETWORK]);
  });
  attempt("files", () => rmSync(RUNNER_FILES, { recursive: true, force: true }));
}

/**
 * Stops the suite's three projects (the runner first: it sits on the store's network), removes their volumes and the images the suite
 * built; every step is tried even when an earlier one fails, so a stack a crashed run left behind is cleaned by the next one. The
 * store's image is Postgres's own, shared with the real store, and the stub runs the Dockerfile's node image, shared with every build:
 * neither is ever removed; the app's and the runner's images are `anubis-app-e2e-app` and `anubis-runner-e2e-anubis-runner`, named by the
 * suite's own compose projects, and nothing else.
 */
export function stopStack(): void {
  const failures: string[] = [];
  const attempt = (label: string, step: () => void): void => tryStep(failures, label, step);
  attempt("logs", saveLogs);
  attempt("runner", () => stopRunner(failures));
  attempt("app down", () => run("scripts/app.sh", ["down"]));
  attempt("store down", () => run("scripts/store.sh", ["down"]));
  attempt("volumes", removeOwnVolumes);
  attempt("images", removeOwnImages);
  if (failures.length > 0) console.error(`[e2e] the stack was not removed completely:\n  ${failures.join("\n  ")}`);
}

/** Starts the store, seeds it and starts the app on it (`app.sh up` makes the keystore volume); the stack is fresh every time. */
export async function startStack(): Promise<void> {
  stopStack();
  run("scripts/store.sh", ["up"]);
  // The seed reaches the store over the host port, as the CLI does, with the store's fixed local password; `--args` is the URL alone.
  // Behind the bounded retry as CI's other Gradle calls are (a transient Maven Central miss is retried, nothing else; it needs --no-daemon).
  run("scripts/gradle-retry.sh", [
    "./gradlew", "--dependency-verification", "strict", "--no-daemon", "--console=plain", "--quiet", ":core:seedStore",
    `--args=jdbc:postgresql://127.0.0.1:${STORE_PORT}/anubis`,
  ]);
  run("scripts/app.sh", ["up"]);
  await waitUntilReady();
}
