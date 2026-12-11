// A stand-in for Toadie's conformance runner API (conformance/v1, 6.8 due work and 6.9 results), for the e2e suite's real runner container
// (e2e/stack.ts starts it on a throwaway network under the name `toadie-stub`; e2e/README.md "The runner"). Node's own `http` and `fs`,
// nothing to install: it runs in the Dockerfile's pinned node image with this file and the contract fixtures mounted read-only.
//
//   GET  /integration/conformance/v1/due?checkId=…&limit=…   6.8: the due work of one pack
//   POST /integration/conformance/v1/results                 6.9: the rows of a run, judged one by one
//   GET  /received                                           what the stub saw, for the test (no key needed, nothing secret in it)
//
// The answers are the contract's own fixtures (`core/src/test/resources/conformance-contract/v1/`, mounted at STUB_CONTRACT_DIR): the due
// list is `due.json`'s item with its rule, entity and repository replaced, and a row's outcome is `results-response.json`'s with the
// row's index and entity. A request is judged by the contract's bounds (6.9: 1-200 rows, a printable runId, the four verdicts, a numeric
// `checkedAt`) and by the key: every call needs `Authorization: Bearer <the content of STUB_KEY_FILE>`, else it is a 401 problem document.
//
// Three packs are answered 403 (the report key is "not bound" to them), which is also the real Toadie's state for the packs no ADR has
// adopted: the seed of the e2e store remembers known pairs of two of them (docs.v1, deps.v1), whose repos are GitHub's and would be fetched over the
// network, and a runner told 403 for a pack adds none of its known pairs.
import { createServer } from "node:http";
import { readFileSync } from "node:fs";

const PORT = Number(process.env.STUB_PORT ?? 8081);
const KEY = readFileSync(process.env.STUB_KEY_FILE ?? "/stub/toadie-report.key", "utf8").trim();
const CONTRACT = process.env.STUB_CONTRACT_DIR ?? "/stub/contract";
const fixture = (name) => JSON.parse(readFileSync(`${CONTRACT}/${name}`, "utf8"));

/** The one pack with work due, the repo it is due for (an address no resolver answers: the runner can read nothing there, offline), and who is due. */
const DUE_PACK = "conventions.v1";
const UNBOUND = new Set(["docs.v1", "docs.v2", "deps.v1"]);
const REPOSITORY = "https://e2e-fixture.invalid/acme/e2e-fixture";
const DUE_ENTITIES = [
  { rule: "ADR-9001", id: 901 },
  { rule: "ADR-9002", id: 902 },
];

const PREFIX = "/integration/conformance/v1";
const MAX_BODY_BYTES = 1024 * 1024;
const VERDICTS = new Set(["PASS", "FAIL", "ERROR", "NOT_APPLICABLE"]);
const ROW_KEYS = ["rule", "checkId", "entity", "verdict", "checkedAt"];

/** What the stub saw: every call's pack and answer, every report accepted, and the calls it refused. */
const received = { polls: [], reports: [], rejected: [] };

const dueItems = () => {
  const [template] = fixture("due.json").items;
  return DUE_ENTITIES.map(({ rule, id }) => ({
    ...template,
    rule,
    entity: { ...template.entity, id, identifier: `e2e-fixture-${id}`, repository: REPOSITORY },
  }));
};

const send = (response, status, body, type = "application/json") => {
  response.writeHead(status, { "content-type": type });
  response.end(JSON.stringify(body));
};

const problem = (response, status, title, detail) => send(response, status, { type: "about:blank", title, status, detail }, "application/problem+json");

/** The body as text, or null when it is over the bound. */
const readBody = (request) =>
  new Promise((resolve) => {
    const chunks = [];
    let size = 0;
    request.on("data", (chunk) => {
      size += chunk.length;
      if (size <= MAX_BODY_BYTES) chunks.push(chunk);
    });
    request.on("end", () => resolve(size <= MAX_BODY_BYTES ? Buffer.concat(chunks).toString("utf8") : null));
  });

const due = (url, response) => {
  const checkId = url.searchParams.get("checkId");
  if (!checkId) return problem(response, 400, "Bad Request", "checkId is required.");
  if (UNBOUND.has(checkId)) {
    received.polls.push({ checkId, status: 403 });
    return problem(response, 403, "Forbidden", "The key is not bound to this check id.");
  }
  const items = checkId === DUE_PACK ? dueItems() : [];
  received.polls.push({ checkId, status: 200, items: items.length });
  return send(response, 200, { items });
};

/** Why a 6.9 request is malformed, or null: the contract's bounds on the request as a whole and on each row's shape. */
const malformed = (body) => {
  const runId = typeof body?.runId === "string" ? body.runId : "";
  if (!/^[\x21-\x7e]{1,128}$/.test(runId)) return "runId is 1-128 printable characters, no whitespace.";
  if (!Array.isArray(body.results) || body.results.length < 1 || body.results.length > 200) return "a report carries 1-200 rows.";
  const bad = body.results.find((row) => ROW_KEYS.some((key) => row?.[key] === undefined) || !VERDICTS.has(row.verdict) || typeof row.checkedAt !== "number");
  return bad ? "a row needs rule, checkId, entity, a verdict and a numeric checkedAt." : null;
};

const results = async (request, response) => {
  const text = await readBody(request);
  let body;
  try {
    body = text === null ? undefined : JSON.parse(text);
  } catch {
    body = undefined;
  }
  if (body === undefined || body === null || typeof body !== "object") return problem(response, 400, "Bad Request", "The body cannot be read.");
  if (body.results?.some?.((row) => UNBOUND.has(row?.checkId))) return problem(response, 403, "Forbidden", "The key is not bound to a check id of the request.");
  const why = malformed(body);
  if (why) return problem(response, 400, "Bad Request", why);
  const [template] = fixture("results-response.json").results;
  const outcomes = body.results.map((row, index) => {
    const entity = DUE_ENTITIES.find(({ id }) => id === row.entity?.id);
    if (!entity || entity.rule !== row.rule || row.checkId !== DUE_PACK) return { index, status: "UNKNOWN_ENTITY", entity: null, detail: "No active entity matches." };
    return { ...template, index, entity: { ...template.entity, id: entity.id, identifier: `e2e-fixture-${entity.id}` } };
  });
  received.reports.push({ runId: body.runId, results: body.results, outcomes: outcomes.map((outcome) => outcome.status) });
  return send(response, 200, { results: outcomes });
};

createServer(async (request, response) => {
  const url = new URL(request.url ?? "/", "http://stub");
  if (request.method === "GET" && url.pathname === "/received") return send(response, 200, received);
  if (request.headers.authorization !== `Bearer ${KEY}`) {
    received.rejected.push({ method: request.method, path: url.pathname });
    return problem(response, 401, "Unauthorized", "The key is missing or unknown.");
  }
  if (request.method === "GET" && url.pathname === `${PREFIX}/due`) return due(url, response);
  if (request.method === "POST" && url.pathname === `${PREFIX}/results`) return results(request, response);
  return problem(response, 404, "Not Found", "Not found.");
}).listen(PORT, () => console.log(`the stub Toadie listens on ${PORT}`));
