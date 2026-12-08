import { execFileSync, spawnSync } from "node:child_process";
import { chmodSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { join, resolve } from "node:path";
import { request } from "@playwright/test";

/**
 * The stack the suite runs against, started by global-setup.ts and removed again by its teardown: a store project `anubis-e2e` on
 * 25441 and an app project `anubis-app-e2e` on 28091, both made by the repo's own scripts (`scripts/store.sh`, `scripts/app.sh`)
 * through their override variables, so nothing here touches the real store (`anubis`, 5441), the real app (`anubis-app`, 8091),
 * `~/.config/anubis`, Toadie (:8081) or any other container, volume or port. Every file the stack needs is under `.stack/`.
 */
const ROOT = resolve(import.meta.dirname, "..");
const STACK_DIR = join(import.meta.dirname, ".stack");
/** Where a run keeps the logs of the two projects' containers before it removes them (CI uploads it; it holds no secret). */
const LOGS_DIR = join(import.meta.dirname, "stack-logs");
const STORE_PROJECT = "anubis-e2e";
const APP_PROJECT = "anubis-app-e2e";
const STORE_PORT = 25441;
const APP_PORT = 28091;
/** The one account's sign-in email; its password is the file `app.password` that `scripts/app.sh up` makes in the stack's directory. */
export const APP_EMAIL = "e2e@anubis.localhost";
/** The app, single origin (the SPA and the API), on the host's loopback; the keystore's SAN holds this address. */
export const BASE_URL = `https://127.0.0.1:${APP_PORT}`;

const STORE_PASSWORD_FILE = join(STACK_DIR, "store.password");
const REPORT_PASSWORD_FILE = join(STACK_DIR, "report.password");
const APP_PASSWORD_FILE = join(STACK_DIR, "app.password");
const TLS_DIR = join(STACK_DIR, "tls");
const KEYSTORE = join(TLS_DIR, "anubis.localhost.p12");
const REPORT_URL_FILE = join(STACK_DIR, "report.url");
/** mkcert's fixed PKCS#12 password, which the compose file hands the app; it guards a throwaway file here. */
const KEYSTORE_PASSWORD = "changeit";
/** The volumes this suite may remove: the compose volumes of its own two projects, and nothing else. */
const OWN_VOLUME = new RegExp(`^(${STORE_PROJECT}|${APP_PROJECT})_[A-Za-z0-9_.-]+$`);

/** Docker for OrbStack when DOCKER_HOST is unset and its socket is there (what `scripts/gates.sh` does for Testcontainers). */
function dockerHost(): Record<string, string> {
  const orbstack = join(homedir(), ".orbstack", "run", "docker.sock");
  return process.env.DOCKER_HOST === undefined && existsSync(orbstack) ? { DOCKER_HOST: `unix://${orbstack}` } : {};
}

/** The JDK of the Gradle and keytool calls: JAVA_HOME as given, else mise's pin (as `scripts/gates.sh`), else whatever is on the PATH. */
function javaHome(): string | undefined {
  if (process.env.JAVA_HOME) return process.env.JAVA_HOME;
  try {
    return execFileSync("mise", ["where", "java"], { encoding: "utf8", stdio: ["ignore", "pipe", "ignore"] }).trim() || undefined;
  } catch {
    return undefined;
  }
}

/** The environment of every script and tool call: the override variables of `store.sh` and `app.sh`, ALL of them, pointing into the stack. */
function stackEnv(): NodeJS.ProcessEnv {
  const home = javaHome();
  return {
    ...process.env,
    ...dockerHost(),
    ...(home ? { JAVA_HOME: home } : {}),
    ANUBIS_STORE_PROJECT: STORE_PROJECT,
    ANUBIS_STORE_PORT: String(STORE_PORT),
    ANUBIS_STORE_PASSWORD_FILE: STORE_PASSWORD_FILE,
    ANUBIS_APP_PROJECT: APP_PROJECT,
    ANUBIS_APP_PORT: String(APP_PORT),
    ANUBIS_APP_EMAIL: APP_EMAIL,
    ANUBIS_APP_REPORT_PASSWORD_FILE: REPORT_PASSWORD_FILE,
    ANUBIS_APP_PASSWORD_FILE: APP_PASSWORD_FILE,
    ANUBIS_APP_TLS_DIR: TLS_DIR,
    ANUBIS_APP_REPORT_URL_FILE: REPORT_URL_FILE,
  };
}

/** Runs a program (`docker`, or a script of the repo by its path under the root) with the stack's environment, its output on ours. */
function run(command: string, args: string[]): void {
  const program = command.includes("/") ? join(ROOT, command) : command;
  execFileSync(program, args, { cwd: ROOT, env: stackEnv(), stdio: "inherit" });
}

/** Removes the compose volumes of the suite's two projects. A name that is not `anubis-e2e_*` or `anubis-app-e2e_*` is never touched. */
function removeOwnVolumes(): void {
  const names = execFileSync("docker", ["volume", "ls", "--quiet"], { env: stackEnv(), encoding: "utf8" }).split("\n");
  for (const name of names.map((line) => line.trim()).filter((line) => OWN_VOLUME.test(line))) {
    run("docker", ["volume", "rm", name]);
  }
}

/**
 * A keystore for the app's https connector, made with the JDK's keytool: CN and SAN `anubis.localhost`, plus the loopback address
 * the suite browses to. The password is mkcert's fixed one, which the compose file passes to the app.
 */
function makeKeystore(): void {
  mkdirSync(TLS_DIR, { recursive: true, mode: 0o700 });
  const home = javaHome();
  const keytool = home ? join(home, "bin", "keytool") : "keytool";
  execFileSync(
    keytool,
    [
      "-genkeypair", "-alias", "anubis", "-keyalg", "RSA", "-keysize", "2048", "-sigalg", "SHA256withRSA", "-validity", "3",
      "-storetype", "PKCS12", "-keystore", KEYSTORE, "-storepass", KEYSTORE_PASSWORD, "-keypass", KEYSTORE_PASSWORD,
      "-dname", "CN=anubis.localhost", "-ext", "SAN=dns:anubis.localhost,ip:127.0.0.1",
    ],
    { env: stackEnv(), stdio: ["ignore", "ignore", "inherit"] },
  );
  chmodSync(KEYSTORE, 0o600);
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

/** The one account's password, read from the stack's own file (it is never printed). */
export function appPassword(): string {
  return readFileSync(APP_PASSWORD_FILE, "utf8").trim();
}

/** The last lines of every container's log of the suite's two projects, one file per project, so a red run can be read after the stack is gone. */
function saveLogs(): void {
  mkdirSync(LOGS_DIR, { recursive: true });
  for (const project of [STORE_PROJECT, APP_PROJECT]) {
    const ids = execFileSync("docker", ["ps", "--all", "--quiet", "--filter", `label=com.docker.compose.project=${project}`], {
      env: stackEnv(),
      encoding: "utf8",
    }).split("\n").map((line) => line.trim()).filter((line) => line !== "");
    const text = ids.map((id) => {
      const logs = spawnSync("docker", ["logs", "--tail", "300", id], { env: stackEnv(), encoding: "utf8" });
      return `== ${id}\n${logs.stdout}${logs.stderr}`;
    }).join("\n");
    writeFileSync(join(LOGS_DIR, `${project}.log`), text);
  }
}

/**
 * Stops the suite's two projects and removes their volumes and files; every step is tried even when an earlier one fails, so a
 * stack a crashed run left behind is cleaned by the next one. The images stay (the next build reuses their layers).
 */
export function stopStack(): void {
  const failures: string[] = [];
  const attempt = (label: string, step: () => void): void => {
    try {
      step();
    } catch (error) {
      failures.push(`${label}: ${error instanceof Error ? error.message : String(error)}`);
    }
  };
  attempt("logs", saveLogs);
  attempt("app down", () => run("scripts/app.sh", ["down"]));
  attempt("store down", () => run("scripts/store.sh", ["down"]));
  attempt("volumes", removeOwnVolumes);
  attempt("files", () => rmSync(STACK_DIR, { recursive: true, force: true }));
  if (failures.length > 0) console.error(`[e2e] the stack was not removed completely:\n  ${failures.join("\n  ")}`);
}

/** Starts the store, seeds it, makes the keystore and starts the app on it; the stack is fresh every time. */
export async function startStack(): Promise<void> {
  stopStack();
  mkdirSync(STACK_DIR, { recursive: true, mode: 0o700 });
  run("scripts/store.sh", ["up"]);
  // The seed reaches the store over the host port, as the CLI does; `--args` is split by Gradle, which honours the quotes.
  run("./gradlew", [
    "--dependency-verification", "strict", "--console=plain", "--quiet", ":core:seedStore",
    `--args=jdbc:postgresql://127.0.0.1:${STORE_PORT}/anubis "${STORE_PASSWORD_FILE}"`,
  ]);
  makeKeystore();
  run("scripts/app.sh", ["up"]);
  await waitUntilReady();
}
