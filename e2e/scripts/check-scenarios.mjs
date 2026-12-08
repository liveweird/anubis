// The scenario-parity gate (Hammurabi's, trimmed: no template-literal titles): every spec has its scenario file and every test() title
// appears as a `## Scenario:` heading VERBATIM, and vice versa (the contract in scenarios/README.md).
import { readdirSync, readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";

const root = dirname(dirname(fileURLToPath(import.meta.url)));
const testsDir = join(root, "tests");
const scenariosDir = join(root, "scenarios");
// A top-level test declaration's double-quoted title (also when it starts on the next line); `test.skip(` and the like do not
// match, they are preceded by a dot. The quoted-string body is the unrolled `[^"\\]*(?:\\.[^"\\]*)*` form: linear, no backtracking.
const TITLE_RE = /(?<![.\w])test\(\s*"([^"\\]*(?:\\.[^"\\]*)*)"/g;
// A backtick title is not supported here: a scenario heading must be literal.
const TEMPLATE_RE = /(?<![.\w])test\(\s*`/;

let failures = 0;
const fail = (message) => {
  failures += 1;
  console.error(`x ${message}`);
};

const specs = readdirSync(testsDir).filter((file) => file.endsWith(".spec.ts"));
const scenarioFiles = new Set(readdirSync(scenariosDir).filter((file) => file.endsWith(".md") && file !== "README.md"));

for (const spec of specs) {
  const scenarioName = spec.replace(/\.spec\.ts$/, ".md");
  if (!scenarioFiles.has(scenarioName)) {
    fail(`${spec}: missing scenarios/${scenarioName}`);
    continue;
  }
  scenarioFiles.delete(scenarioName);

  const source = readFileSync(join(testsDir, spec), "utf8");
  const titles = [...source.matchAll(TITLE_RE)].map((match) => match[1]);
  const scenario = readFileSync(join(scenariosDir, scenarioName), "utf8");
  const headings = [...scenario.matchAll(/^## Scenario: (.+)$/gm)].map((match) => match[1].trimEnd());

  if (TEMPLATE_RE.test(source)) fail(`${spec}: a test() title is a template literal; scenario headings are literal`);
  for (const title of titles) {
    if (!headings.includes(title)) fail(`${spec}: title has no matching heading in ${scenarioName}:\n    "${title}"`);
  }
  for (const heading of headings) {
    if (!titles.includes(heading)) fail(`scenarios/${scenarioName}: heading matches no test() title in ${spec}:\n    "${heading}"`);
  }
  if (titles.length === 0) fail(`${spec}: no test() titles extracted: the checker's regex needs a look`);
}

for (const orphan of scenarioFiles) {
  fail(`scenarios/${orphan}: no matching tests/${orphan.replace(/\.md$/, ".spec.ts")}`);
}

if (failures === 0) {
  console.log(`scenario parity: ${specs.length} specs and their scenarios are in sync`);
} else {
  console.error(`${failures} scenario-parity failure(s)`);
  process.exit(1);
}
