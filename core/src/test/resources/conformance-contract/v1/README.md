# `conformance/v1` contract fixtures (the runner's side)

`CONTRACT.md` and the three fixtures Anubis uses, `due.json` (6.8), `results-request.json` and `results-response.json` (6.9),
are copied **verbatim** from Toadie's `server/src/test/resources/conformance-contract/v1/` (byte-identical with Hammurabi's copy,
2026-12-06). Anubis is a runner, so it needs only 6.8 and 6.9; the other fixtures stay with Toadie and Hammurabi.

- **Do not edit a fixture to make a test pass.** A changed fixture is a contract change: a change request to the user, who
  coordinates the repositories, and the files change byte-identical everywhere.
- The Anubis client must produce `results-request.json` and parse `due.json` and `results-response.json`, against Anubis's own
  in-process fake Toadie (`FakeToadie`), which answers from these files.
